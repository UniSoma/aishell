(ns aishell.docker.run-playbook-test
  "Playbook Skills in the docker argv: mounts, the --add-dir env var, the
   refusals every start path shares, and host folders under a covering bind."
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [aishell.util :as util]
            [aishell.docker.run :as run]
            [aishell.output :as output]))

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
   `state` against fixed HOME and project folders. Returns {:argv argv}, or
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
                    output/exit! (fn [_] (throw (ex-info "exit" {})))]
        (try
          {:argv (case builder
                   :sandbox (run/build-docker-args (assoc inputs :skip-pre-start false))
                   :exec (run/build-docker-args-for-exec (assoc inputs :tty? false)))}
          (catch clojure.lang.ExceptionInfo _
            {:error (str err)}))))))

(defn- flag-values
  "Every value that follows `flag` in argv, in order."
  [argv flag]
  (->> argv (partition 2 1) (filter #(= flag (first %))) (mapv second)))

(deftest playbook-skills-mount-read-only-inside-a-container-only-folder
  (with-home-and-project
    (fn [home project]
      (let [pb (str (fs/path project "pb"))
            alpha (write-skill! pb "alpha")
            target (str home "/.agents/skills")]
        (doseq [builder [:sandbox :exec]]
          (testing (str "the " (name builder) " argv")
            (let [argv (:argv (build-outcome builder home project {:playbooks ["pb"]} {:with-claude true}))
                  idx (fn [s] (.indexOf ^java.util.List argv s))]
              (is (= [(str "type=tmpfs,destination=" target)] (flag-values argv "--mount")))
              (is (some #{(str alpha ":" target "/alpha:ro")} (flag-values argv "-v")))
              (is (< (idx (str "type=tmpfs,destination=" target))
                     (idx (str alpha ":" target "/alpha:ro"))))
              (is (some #{"AISHELL_CLAUDE_ADD_DIR=/aishell/claude-playbooks"} argv)))))
        (testing "claude's alias carries --add-dir"
          (is (some #(and (str/starts-with? % "HARNESS_ALIAS_CLAUDE=")
                          (str/includes? % "--add-dir=/aishell/claude-playbooks"))
                    (:argv (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-claude true})))))
        (testing "config env cannot override the --add-dir env var"
          (let [argv (:argv (build-outcome :sandbox home project
                                           {:playbooks ["pb"] :env ["AISHELL_CLAUDE_ADD_DIR="]}
                                           {:with-claude true}))
                idx (fn [s] (.indexOf ^java.util.List argv s))]
            (is (< (idx "AISHELL_CLAUDE_ADD_DIR=") (idx "AISHELL_CLAUDE_ADD_DIR=/aishell/claude-playbooks")))))
        (testing "without Claude there is no --add-dir folder"
          (let [argv (:argv (build-outcome :sandbox home project {:playbooks ["pb"]} {:with-codex true}))]
            (is (not-any? #(str/starts-with? % "AISHELL_CLAUDE_ADD_DIR=") argv))
            (is (some #{(str alpha ":" target "/alpha:ro")} argv))))))))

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
                           (str/starts-with? (str %) "AISHELL_CLAUDE_ADD_DIR"))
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
