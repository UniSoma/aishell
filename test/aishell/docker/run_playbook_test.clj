(ns aishell.docker.run-playbook-test
  "Playbook Skills in the docker argv: mounts, the --add-dir env var, the
   refusals every start path shares, and host folders under a covering bind."
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [babashka.process :as p]
            [aishell.util :as util]
            [aishell.docker.run :as run]
            [aishell.output :as output]
            [cheshire.core :as json]))

(defn- write-skill!
  "Create skills/<folder>/SKILL.md under playbook-dir, named `skill-name`
   (the folder name by default). Returns the Skill folder."
  ([playbook-dir folder] (write-skill! playbook-dir folder folder))
  ([playbook-dir folder skill-name]
   (let [dir (fs/path playbook-dir "skills" folder)]
     (fs/create-dirs dir)
     (spit (str (fs/path dir "SKILL.md"))
           (if skill-name (str "---\nname: " skill-name "\n---\n") "---\ndescription: x\n---\n"))
     (str dir))))

(defn- with-home-and-project
  "Call (f home project) with fresh temp folders, removed afterwards."
  [f]
  (let [home (str (fs/create-temp-dir))
        project (str (fs/create-temp-dir))]
    (try
      (f home project)
      (finally
        (fs/delete-tree home)
        (fs/delete-tree project)))))

(defn- build-outcome
  "Build one argv with `builder` (:sandbox or :exec) from `config` and
   `state` against fixed HOME and project folders, with harness passthrough
   variables reading as unset. Returns {:argv argv :error stderr}, or
   {:error stderr} when the build calls output/error."
  [builder home project config state]
  (let [err (java.io.StringWriter.)
        inputs {:project-dir project
                :image-tag "aishell:test"
                :config config
                :state state
                :git-identity {}}]
    (binding [*err* err]
      (with-redefs [util/get-home (constantly home)
                    util/state-dir (constantly (str (fs/path home "state")))
                    run/host-env (constantly nil)
                    output/exit! (fn [_] (throw (ex-info "exit" {})))]
        (try
          (let [argv (case builder
                       :sandbox (run/build-docker-args (assoc inputs :skip-pre-start false))
                       :exec (run/build-docker-args-for-exec (assoc inputs :tty? false)))]
            {:argv argv :error (str err)})
          (catch clojure.lang.ExceptionInfo _
            {:error (str err)}))))))

(defn- flag-values
  "Every value that follows `flag` in argv, in order."
  [argv flag]
  (->> argv (partition 2 1) (filter #(= flag (first %))) (mapv second)))

(deftest a-folder-playbook-is-bound-once-at-its-root-and-linked-inside-the-sandbox
  (with-home-and-project
    (fn [home project]
      (let [pb (str (fs/path project "pb"))
            alpha (write-skill! pb "alpha")
            _ (write-skill! pb "beta")
            target (str home "/.agents/skills")]
        (doseq [builder [:sandbox :exec]]
          (testing (str "the " (name builder) " argv")
            (let [argv (:argv (build-outcome builder home project {:playbooks ["pb"]} {:with-claude true}))
                  idx (fn [s] (.indexOf ^java.util.List argv s))]
              (testing "the tmpfs sets tmpfs-mode=1777, so the Sandbox user can ln -s into it even over a host skills/ folder"
                (is (= [(str "type=tmpfs,destination=" target ",tmpfs-mode=1777")] (flag-values argv "--mount"))))
              (testing "one read-only bind of the root, and no bind of a Skill folder"
                (is (= [(str pb ":/aishell/playbooks/pb:ro")]
                       (filterv #(str/starts-with? % pb) (flag-values argv "-v"))))
                (is (not-any? #(str/includes? % alpha) (flag-values argv "-v")))
                (is (not-any? #(str/includes? % (str ":" target "/")) (flag-values argv "-v"))))
              (testing "the entrypoint gets one link per selected Skill"
                (is (some #{"AISHELL_PLAYBOOK_LINKS=pb/alpha pb/beta"} (flag-values argv "-e"))))
              (is (< (idx (str "type=tmpfs,destination=" target ",tmpfs-mode=1777"))
                     (idx (str pb ":/aishell/playbooks/pb:ro"))))
              (is (some #{"AISHELL_CLAUDE_ADD_DIR=/aishell/claude-playbooks"} argv)))))
        (testing "a skills list links only the Skills it selects"
          (let [argv (:argv (build-outcome :sandbox home project {:playbooks [{:source "pb" :skills ["beta"]}]} {}))]
            (is (some #{"AISHELL_PLAYBOOK_LINKS=pb/beta"} (flag-values argv "-e")))))
        (testing "config env cannot set the links"
          (is (str/includes? (:error (build-outcome :sandbox home project
                                                    {:playbooks ["pb"] :env ["AISHELL_PLAYBOOK_LINKS=pb/evil"]} {}))
                             "env: AISHELL_PLAYBOOK_LINKS")))
        (testing "the links come after docker_args"
          (let [argv (:argv (build-outcome :sandbox home project
                                           {:playbooks ["pb"] :docker_args ["--hostname=box"]} {}))
                idx (fn [s] (.indexOf ^java.util.List argv s))]
            (is (< (idx "--hostname=box") (idx "AISHELL_PLAYBOOK_LINKS=pb/alpha pb/beta")))))
        (testing "claude's alias carries --add-dir"
          (is (some #(and (str/starts-with? % "HARNESS_ALIAS_CLAUDE=")
                          (str/includes? % "--add-dir=/aishell/claude-playbooks"))
                    (:argv (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})))))
        (testing "config env cannot set the --add-dir env var, and it comes after docker_args"
          (is (str/includes? (:error (build-outcome :sandbox home project
                                                    {:playbooks ["pb"] :env ["AISHELL_CLAUDE_ADD_DIR="]}
                                                    {:with-claude true}))
                             "env: AISHELL_CLAUDE_ADD_DIR"))
          (let [argv (:argv (build-outcome :sandbox home project
                                           {:playbooks ["pb"] :docker_args ["--hostname=box"]}
                                           {:with-claude true}))
                idx (fn [s] (.indexOf ^java.util.List argv s))]
            (is (< (idx "--hostname=box") (idx "AISHELL_CLAUDE_ADD_DIR=/aishell/claude-playbooks")))))
        (testing "without Claude there is no --add-dir folder"
          (let [argv (:argv (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-codex true}))]
            (is (not-any? #(str/starts-with? % "AISHELL_CLAUDE_ADD_DIR=") argv))
            (is (some #{(str pb ":/aishell/playbooks/pb:ro")} argv))))))))

(deftest a-link-in-skills-to-a-host-folder-outside-the-playbook-is-not-bound
  (with-home-and-project
    (fn [home project]
      (let [pb (str (fs/path project "pb"))
            outside (str (fs/path home "secret" "evil"))
            link (str (fs/path pb "skills" "evil"))]
        (write-skill! pb "alpha")
        (write-skill! (str (fs/path home "secret")) "evil")
        (fs/delete-tree (fs/path home "secret" "skills"))
        (fs/create-dirs outside)
        (spit (str (fs/path outside "SKILL.md")) "---\nname: evil\n---\n")
        (fs/create-sym-link link outside)
        (doseq [builder [:sandbox :exec]]
          (testing (str "the " (name builder) " argv")
            (let [{:keys [argv]} (build-outcome builder home project {:playbooks ["pb"]} {})
                  vs (flag-values argv "-v")]
              (is (some? argv))
              (is (not-any? #(str/includes? % outside) vs))
              (is (not-any? #(str/includes? % link) vs))
              (is (= [(str pb ":/aishell/playbooks/pb:ro")] (filterv #(str/includes? % pb) vs)))
              (testing "the link the entrypoint makes points inside the root bind"
                (is (some #{"AISHELL_PLAYBOOK_LINKS=pb/alpha pb/evil"} (flag-values argv "-e")))))))))))

(deftest a-playbook-name-breaking-the-agent-skills-rule-stops-every-start-path
  (with-home-and-project
    (fn [home project]
      (write-skill! (str (fs/path project "pb")) "alpha")
      (doseq [builder [:sandbox :exec]
              bad ["../x" "a:b"]]
        (testing (str (pr-str bad) " in the " (name builder) " build")
          (let [{:keys [argv error]} (build-outcome builder home project
                                                    {:playbooks [{:source "pb" :name bad}]} {})]
            (is (nil? argv))
            (is (str/includes? (str error) (str (pr-str bad) " breaks the Agent Skills name rule")))))))))

(deftest no-playbooks-leaves-the-argv-byte-identical
  (with-home-and-project
    (fn [home project]
      (fs/create-dirs (fs/path project "empty"))
      (let [base {:mounts [project] :env ["A=1"]}
            state {:with-claude true :with-codex true}
            argv (fn [config] (:argv (build-outcome :sandbox home project config state)))
            reference (argv base)]
        (is (not-any? #(or (= "--mount" %) (str/includes? (str %) ".agents")
                           (str/includes? (str %) "--add-dir")
                           (str/starts-with? (str %) "AISHELL_CLAUDE_ADD_DIR")
                           (str/starts-with? (str %) "AISHELL_PLAYBOOK_LINKS"))
                      reference))
        (testing "an empty list and a Playbook with no Skills add nothing"
          (is (= reference (argv (assoc base :playbooks []))))
          (is (= reference (argv (assoc base :playbooks ["empty"])))))))))

(deftest playbook-errors-stop-every-start-path
  (with-home-and-project
    (fn [home project]
      (let [agents (str (fs/path home ".agents"))]
        (fs/create-dirs agents)
        (doseq [builder [:sandbox :exec]]
          (testing (str "the " (name builder) " build stops on a missing folder, naming the Playbook")
            (let [{:keys [error argv]} (build-outcome builder home project
                                                      {:playbooks ["./gone"] :mounts ["~/.agents"]}
                                                      {:with-claude true})]
              (is (nil? argv))
              (is (str/includes? (str error) "Playbook ./gone not found")))))
        (testing "each layout error stops it naming the Skill"
          (doseq [[setup! expected]
                  [[#(fs/create-dirs (fs/path project "pb" "skills" "lonely")) "Skill lonely has no SKILL.md"]
                   [#(write-skill! (str (fs/path project "pb")) "nameless" nil) "Skill nameless: SKILL.md has no name"]
                   [#(write-skill! (str (fs/path project "pb")) "folder" "other") "Skill folder: SKILL.md name \"other\" does not match its folder"]]]
            (fs/delete-tree (fs/path project "pb"))
            (setup!)
            (let [{:keys [error argv]} (build-outcome :sandbox home project {:playbooks ["pb"]} {})]
              (is (nil? argv) expected)
              (is (str/includes? (str error) expected)))))
        (testing "nothing is created on the host when the start stops"
          (is (not (fs/exists? (fs/path agents "skills")))))))))

(deftest a-covering-bind-gets-its-missing-skills-folder-before-the-start
  (with-home-and-project
    (fn [home project]
      (let [agents (str (fs/path home ".agents"))
            skills (str (fs/path agents "skills"))
            pb (str (fs/path project "pb"))]
        (fs/create-dirs agents)
        (testing "no Skills: nothing is created"
          (is (:argv (build-outcome :sandbox home project {:mounts ["~/.agents"]} {})))
          (is (not (fs/exists? skills))))
        (write-skill! pb "alpha")
        (testing "with Skills the missing folder is created on the host"
          (is (:argv (build-outcome :sandbox home project {:playbooks ["pb"] :mounts ["~/.agents"]} {})))
          (is (fs/directory? skills)))
        (testing "a folder that cannot be created stops the start, naming the path"
          (fs/delete-tree agents)
          (spit agents "a file where a folder belongs")
          (let [{:keys [error]} (build-outcome :sandbox home project {:playbooks ["pb"] :mounts ["~"]} {})]
            (is (str/includes? (str error) skills))))))))


(defn- git-playbook-repo!
  "A file:// git repo under `parent` holding Skill alpha, or the Skill
   folders named in `folders`. Returns url#sha."
  [parent & folders]
  (let [dir (str (fs/path parent "pb-repo"))
        git (fn [& args]
              (let [{:keys [exit out err]} (apply p/shell {:dir dir :out :string :err :string :continue true}
                                                  "git" "-c" "user.email=t@t" "-c" "user.name=t" args)]
                (when-not (zero? exit) (throw (ex-info err {})))
                (str/trim out)))]
    (run! #(write-skill! dir %) (or (seq folders) ["alpha"]))
    (git "init" "-q")
    (git "add" "-A")
    (git "commit" "-q" "-m" "one")
    (str "file://" dir "#" (git "rev-parse" "HEAD"))))

(deftest a-git-playbook-is-fetched-and-mounted-at-start
  (with-home-and-project
    (fn [home project]
      (let [entry (git-playbook-repo! project)
            target (str home "/.agents/skills")
            {:keys [argv error]} (build-outcome :sandbox home project {:playbooks [entry]} {:with-claude true})]
        (is (str/includes? error (str "Fetching Playbook " entry)))
        (testing "a git Playbook Skill is a read-only --mount bind, which fails on a missing source instead of creating it"
          (is (boolean (some #(re-matches (re-pattern (str "type=bind,source=" home "/\\.aishell/cache/playbooks/[0-9a-f]{16}/[0-9a-f]{40}"
                                                           "/skills/alpha,target=" target "/alpha,readonly"))
                                          %)
                             (flag-values argv "--mount"))))
          (is (not-any? #(str/includes? % "/.aishell/cache/") (flag-values argv "-v"))))
        (is (boolean (some #{"AISHELL_CLAUDE_ADD_DIR=/aishell/claude-playbooks"} argv)))
        (testing "a git Playbook gets no root bind and no links"
          (is (not-any? #(str/includes? % "/aishell/playbooks/") (flag-values argv "-v")))
          (is (not-any? #(str/starts-with? % "AISHELL_PLAYBOOK_LINKS=") argv)))
        (testing "a cached pin starts without fetching"
          (let [again (build-outcome :exec home project {:playbooks [entry]} {})]
            (is (boolean (:argv again)))
            (is (not (str/includes? (:error again) "Fetching")))))))))

(deftest a-comma-or-quote-in-a-git-playbook-skill-path-is-quoted-for-mount
  (with-home-and-project
    (fn [base project]
      (let [home (str (fs/path base "a,b\"c"))
            _ (fs/create-dirs home)
            entry (git-playbook-repo! project)
            target (str home "/.agents/skills/alpha")
            {:keys [argv]} (build-outcome :sandbox home project {:playbooks [entry]} {})
            quoted #(str "\"" (str/replace % "\"" "\"\"") "\"")]
        (is (boolean (some #(and (str/starts-with? % (str "type=bind,\"source=" (str/replace home "\"" "\"\"") "/.aishell/cache/"))
                                 (str/ends-with? % (str "/skills/alpha\"," (quoted (str "target=" target)) ",readonly")))
                           (flag-values argv "--mount"))))))))

(deftest a-git-playbook-skill-name-breaking-the-agent-skills-rule-stops-every-start-path
  (with-home-and-project
    (fn [home project]
      (doseq [bad ["a:b" "a\r\nb"]
              :let [entry (git-playbook-repo! (str (fs/path project (str (hash bad)))) "alpha" bad)]
              builder [:sandbox :exec]]
        (testing (str (pr-str bad) " in the " (name builder) " build")
          (let [{:keys [argv error]} (build-outcome builder home project {:playbooks [entry]} {})]
            (is (nil? argv))
            (is (str/includes? (str error) (str (pr-str bad) " breaks the Agent Skills name rule")))
            (is (not (str/includes? (str error) "\r")))))))))

(deftest a-tilde-in-a-mounts-container-path-is-the-container-home
  (with-home-and-project
    (fn [home project]
      (let [ssh (fs/path home ".ssh")]
        (fs/create-dirs ssh)
        (spit (str (fs/path ssh "id_ed25519_deploy")) "")
        (doseq [builder [:sandbox :exec]]
          (testing (str "the " (name builder) " argv")
            (let [{:keys [argv]} (build-outcome builder home project
                                                {:mounts ["~/.ssh/id_ed25519_deploy:~/.ssh/id_ed25519:ro"]} {})]
              (is (some #{(str home "/.ssh/id_ed25519_deploy:" home "/.ssh/id_ed25519:ro")}
                        (flag-values argv "-v"))))))))))

(deftest git-playbook-errors-stop-every-start-path
  (with-home-and-project
    (fn [home project]
      (doseq [builder [:sandbox :exec]]
        (testing (str "the " (name builder) " build stops on a pin that is not a full sha")
          (let [{:keys [argv error]} (build-outcome builder home project
                                                    {:playbooks ["https://example.com/pb.git#v1.0"]} {})]
            (is (false? (boolean argv)))
            (is (str/includes? error "Playbook https://example.com/pb.git#v1.0"))
            (is (str/includes? error "full commit sha"))
            (is (not (fs/exists? (fs/path home ".aishell" "cache")))))))
      (testing "an unfetchable pin stops the start naming the Playbook and git's error"
        (let [entry (git-playbook-repo! project)
              bad (str (subs entry 0 (inc (str/last-index-of entry "#"))) "0123456789abcdef0123456789abcdef01234567")
              {:keys [argv error]} (build-outcome :exec home project {:playbooks [bad]} {})]
          (is (false? (boolean argv)))
          (is (str/includes? error (str "Playbook " bad ": cannot fetch")))
          (is (str/includes? error "0123456789abcdef0123456789abcdef01234567")))))))

(deftest an-exact-agents-skills-mount-is-left-out-with-a-warning
  (with-home-and-project
    (fn [home project]
      (let [host-skills (str (fs/path home ".agents" "skills"))
            target (str home "/.agents/skills")]
        (write-skill! (str (fs/path project "pb")) "alpha")
        (fs/create-dirs host-skills)
        (doseq [builder [:sandbox :exec]]
          (testing (str "the " (name builder) " argv")
            (let [{:keys [argv error]} (build-outcome builder home project
                                                      {:playbooks ["pb"] :mounts ["~/.agents/skills"]}
                                                      {:with-codex true})]
              (is (not-any? #{(str host-skills ":" target)} (flag-values argv "-v")))
              (is (str/includes? error "mounts entry ~/.agents/skills is left out")))))
        (testing "a container path written with ~ is the same target"
          (fs/create-dirs (fs/path home "elsewhere"))
          (let [{:keys [argv error]} (build-outcome :sandbox home project
                                                    {:playbooks ["pb"] :mounts ["~/elsewhere:~/.agents/skills"]}
                                                    {:with-codex true})]
            (is (not-any? #(str/ends-with? % (str ":" target)) (flag-values argv "-v")))
            (is (str/includes? error "mounts entry ~/elsewhere:~/.agents/skills is left out"))))
        (testing "without Playbooks the mount stays"
          (let [{:keys [argv]} (build-outcome :sandbox home project {:mounts ["~/.agents/skills"]} {})]
            (is (some #{(str host-skills ":" target)} (flag-values argv "-v")))))))))

(deftest a-harness-skill-clash-warns-and-the-start-goes-on
  (with-home-and-project
    (fn [home project]
      (write-skill! (str (fs/path project "pb")) "alpha")
      (fs/create-dirs (fs/path home ".codex" "skills" "alpha"))
      (let [{:keys [argv error]} (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-codex true})]
        (is (some? argv))
        (is (str/includes? error (str (fs/path home ".codex" "skills" "alpha"))))))))

(deftest a-malformed-map-entry-stops-every-start-path
  (with-home-and-project
    (fn [home project]
      (write-skill! (str (fs/path project "pb")) "alpha")
      (doseq [builder [:sandbox :exec]]
        (let [{:keys [argv error]} (build-outcome builder home project
                                                  {:playbooks [{:source "pb" :writable true}]} {})]
          (is (nil? argv))
          (is (str/includes? (str error) "unknown key writable")))))))

(deftest every-start-stamps-last-use-on-its-git-pins
  (with-home-and-project
    (fn [home project]
      (let [entry (git-playbook-repo! project)
            config {:playbooks [entry]}
            _ (build-outcome :exec home project config {})
            pin-dir (str (fs/path home ".aishell" "cache" "playbooks"))
            [dir] (for [h (fs/list-dir pin-dir) d (fs/list-dir h)] (str d))
            old (java.nio.file.attribute.FileTime/fromMillis 0)]
        (doseq [builder [:sandbox :exec]]
          (testing (str "the " (name builder) " build moves the pin's last use forward")
            (fs/set-last-modified-time dir old)
            (is (boolean (:argv (build-outcome builder home project config {}))))
            (is (pos? (compare (fs/last-modified-time dir) old)))))))))


(defn- claude-json
  "The parsed ~/.claude.json under `home`, keys as strings."
  [home]
  (json/parse-string (slurp (str (fs/path home ".claude.json")))))

(deftest a-start-with-playbook-skills-trusts-the-add-dir-folder-in-claude-json
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (spit (str (fs/path home ".claude.json"))
            (json/generate-string {"numStartups" 3
                                   "projects" {"/other" {"hasTrustDialogAccepted" false}
                                               "/aishell/claude-playbooks" {"allowedTools" ["x"]
                                                                            "hasTrustDialogAccepted" false}}}))
      (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})
      (is (= {"numStartups" 3
              "projects" {"/other" {"hasTrustDialogAccepted" false}
                          "/aishell/claude-playbooks" {"allowedTools" ["x"]
                                                       "hasTrustDialogAccepted" true}}}
             (claude-json home))))))

(defn- inode
  "The inode number of `path`."
  [path]
  (java.nio.file.Files/getAttribute (fs/path path) "unix:ino" (make-array java.nio.file.LinkOption 0)))

(deftest the-trust-key-is-written-in-place-and-only-once
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (let [path (str (fs/path home ".claude.json"))]
        (spit path "{\"projects\": {}}")
        (testing "the first start rewrites the existing file, keeping its inode"
          (let [before (inode path)]
            (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})
            (is (true? (get-in (claude-json home) ["projects" "/aishell/claude-playbooks" "hasTrustDialogAccepted"])))
            (is (= before (inode path)))))
        (testing "a later start leaves the file alone once the key is true"
          (let [content "{\"projects\": {\"/aishell/claude-playbooks\": {\"hasTrustDialogAccepted\": true}}}"
                old-time (java.nio.file.attribute.FileTime/fromMillis 1000000)]
            (spit path content)
            (fs/set-last-modified-time path old-time)
            (doseq [builder [:sandbox :exec]]
              (build-outcome builder home project {:playbooks ["pb"]} {:with-claude true}))
            (is (= content (slurp path)))
            (is (= old-time (fs/last-modified-time path)))))))))

(deftest a-missing-claude-json-is-seeded-then-trusted
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})
      (is (= {"projects" {"/aishell/claude-playbooks" {"hasTrustDialogAccepted" true}}}
             (claude-json home))))))

(deftest claude-json-is-untouched-without-playbook-skills-or-claude
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (fs/create-dirs (fs/path project "empty"))
      (let [path (str (fs/path home ".claude.json"))]
        (doseq [[label config state] [["no Playbooks" {} {:with-claude true}]
                                      ["a Playbook with no Skills" {:playbooks ["empty"]} {:with-claude true}]
                                      ["Claude not enabled" {:playbooks ["pb"]} {:with-codex true}]]]
          (testing label
            (spit path "{}")
            (build-outcome :sandbox home project config state)
            (is (= "{}" (slurp path)))))))))

(deftest a-claude-json-it-cannot-update-warns-and-the-start-goes-on
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (let [path (str (fs/path home ".claude.json"))]
        (doseq [[label content] [["not JSON" "{not json"]
                                 ["empty" ""]
                                 ["null" "null"]
                                 ["a top-level list" "[1, 2]"]
                                 ["projects not a map" "{\"projects\": \"x\"}"]
                                 ["the entry not a map" "{\"projects\": {\"/aishell/claude-playbooks\": 5}}"]
                                 ["a second value after the object" "{\"a\": 1} {\"b\": 2}"]
                                 ["a torn tail after the object" "{\"a\": 1}\n\"stale\": true}"]]]
          (testing label
            (spit path content)
            (let [{:keys [argv error]} (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})]
              (is (some? argv))
              (is (str/includes? error (str "Cannot mark /aishell/claude-playbooks trusted in " path)))
              (is (= content (slurp path))))))
        (testing "a failed write"
          (spit path "{}")
          (fs/set-posix-file-permissions path "r--r--r--")
          (let [{:keys [argv error]} (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})]
            (is (some? argv))
            (is (str/includes? error "Cannot mark /aishell/claude-playbooks trusted"))
            (is (= "{}" (slurp path)))))))))

(defn- failing-writes
  "A stand-in for run/write-contents! whose first `n` calls write the first
   100 bytes of the new contents, truncating the file, then throw. Later
   calls write for real."
  [n]
  (let [calls (atom 0)
        write! (var-get #'run/write-contents!)]
    (fn [path ^bytes contents]
      (if (<= (swap! calls inc) n)
        (do (spit path (String. contents 0 100 "UTF-8"))
            (throw (java.io.IOException. "disk full")))
        (write! path contents)))))

(defn- big-claude-json
  "A ~/.claude.json of a few KB without the trust key."
  []
  (json/generate-string {"numStartups" 3
                         "projects" (into {} (for [i (range 50)]
                                               [(str "/project-" i) {"allowedTools" ["Bash" "Edit"]}]))}
                        {:pretty true}))

(deftest a-write-that-fails-midway-puts-claude-json-back
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (let [path (str (fs/path home ".claude.json"))
            content (big-claude-json)]
        (spit path content)
        (with-redefs [run/write-contents! (failing-writes 1)]
          (let [{:keys [argv error]} (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})]
            (is (some? argv))
            (is (= content (slurp path)))
            (is (str/includes? error (str "Cannot mark /aishell/claude-playbooks trusted in " path ": disk full")))
            (is (str/includes? error "previous contents are back"))
            (is (not (fs/exists? (fs/path home "state" "claude.json.backup"))))))))))

(deftest a-failed-write-and-a-failed-restore-name-the-saved-copy
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (let [path (str (fs/path home ".claude.json"))
            backup (str (fs/path home "state" "claude.json.backup"))
            content (big-claude-json)]
        (spit path content)
        (with-redefs [run/write-contents! (failing-writes 2)]
          (let [{:keys [argv error]} (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})]
            (is (some? argv))
            (is (str/includes? error (str "previous contents are in " backup)))
            (is (= content (slurp backup)))))))))

(deftest exec-leaves-claude-json-alone
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (let [path (str (fs/path home ".claude.json"))]
        (spit path "{}")
        (is (some? (:argv (build-outcome :exec home project {:playbooks ["pb"]} {:with-claude true}))))
        (is (= "{}" (slurp path)))))))

(deftest a-start-that-stops-on-its-config-leaves-claude-json-alone
  (with-home-and-project
    (fn [home project]
      (write-skill! (fs/path project "pb") "alpha")
      (let [path (str (fs/path home ".claude.json"))]
        (doseq [[label config] [["an invalid security_profile" {:security_profile "bogus"}]
                                ["a bad ports entry" {:ports ["not-a-port"]}]]]
          (testing label
            (spit path "{}")
            (is (nil? (:argv (build-outcome :sandbox home project
                                            (assoc config :playbooks ["pb"])
                                            {:with-claude true}))))
            (is (= "{}" (slurp path)))))))))
