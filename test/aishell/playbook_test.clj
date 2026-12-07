(ns aishell.playbook-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [babashka.process :as p]
            [clj-yaml.core :as yaml]
            [aishell.playbook :as playbook]
            [aishell.util :as util]))

(defn- temp-dir [] (str (fs/create-temp-dir)))

(defn- write-skill!
  "Create skills/<folder>/SKILL.md under playbook-dir with `content`."
  [playbook-dir folder content]
  (let [dir (fs/path playbook-dir "skills" folder)]
    (fs/create-dirs dir)
    (spit (str (fs/path dir "SKILL.md")) content)
    (str dir)))

(defn- skill-md [name]
  (str "---\nname: " name "\ndescription: test skill\n---\n\nBody.\n"))

(defn- resolve-in
  "Resolve `config` with HOME and the project folder pointed at temp dirs,
   and `state` as the setup state (none by default)."
  ([config home project] (resolve-in config home project nil))
  ([config home project state]
   (with-redefs [util/get-home (constantly home)]
     (playbook/resolve config project home state))))

(deftest a-missing-folder-is-an-error-naming-the-playbook
  (let [home (temp-dir) project (temp-dir)]
    (try
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["./gone"]} home project)]
        (is (empty? skills))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) "./gone"))
        (is (str/includes? (first errors) "not found")))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-folder-without-skill-md-is-an-error-naming-the-skill
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (fs/create-dirs (fs/path pb "skills" "lonely"))
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? skills))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) "pb"))
        (is (str/includes? (first errors) "lonely"))
        (is (str/includes? (first errors) "no SKILL.md")))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-md-without-name-is-an-error-naming-the-skill
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (write-skill! pb "nameless" "---\ndescription: no name\n---\n")
      (write-skill! pb "bare" "No frontmatter at all.\n")
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? skills))
        (is (= 2 (count errors)))
        (is (some #(and (str/includes? % "nameless") (str/includes? % "no name")) errors))
        (is (some #(and (str/includes? % "bare") (str/includes? % "no name")) errors)))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-md-whose-name-differs-from-its-folder-is-an-error
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (write-skill! pb "folder-name" (skill-md "other-name"))
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? skills))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) "folder-name"))
        (is (str/includes? (first errors) "other-name")))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-folder-name-breaking-the-agent-skills-rule-is-an-error-naming-the-skill
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        refused ["Upper" "a:b" "a\rb" "a\nb" "-lead" "trail-" "a--b" (apply str (repeat 65 "a"))
                 (str "x" (char 27) "]0;t" (char 7))]]
    (try
      (doseq [n refused] (write-skill! pb n (skill-md n)))
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? skills))
        (is (= (count refused) (count errors)))
        (doseq [n refused]
          (testing (pr-str n)
            (is (some #(and (str/includes? % "Agent Skills name rule")
                            (str/includes? % (subs n 0 1)))
                      errors))))
        (testing "each name shows quoted"
          (doseq [n (take 8 refused)]
            (is (some #(str/includes? % (pr-str n)) errors))))
        (testing "a character outside printable ASCII reaches the message only escaped"
          (is (not-any? #(re-find #"[^\x20-\x7e]" %) errors))
          (is (some #(str/includes? % "\\u001b]0;t\\u0007") errors))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skills-filter-naming-a-folder-that-breaks-the-name-rule-is-an-error
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (write-skill! pb "Upper" (skill-md "Upper"))
      (write-skill! pb "alpha" (skill-md "alpha"))
      (let [{:keys [errors skills]} (resolve-in {:playbooks [{:source "pb" :skills ["Upper"]}]} home project)]
        (is (empty? skills))
        (is (= 1 (count errors)))
        (is (str/includes? (first errors) "\"Upper\" breaks the Agent Skills name rule")))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-skill-folder-name-within-the-agent-skills-rule-is-delivered
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        accepted ["a" "a-1" "x9" (apply str (repeat 64 "a"))]]
    (try
      (doseq [n accepted] (write-skill! pb n (skill-md n)))
      (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
        (is (empty? errors))
        (is (= (sort accepted) (sort (map :name skills)))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-folder-playbook-lists-its-skills
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (let [a (write-skill! pb "alpha" (skill-md "alpha"))
            b (write-skill! pb "beta" (skill-md "beta"))]
        (spit (str (fs/path pb "skills" "README.md")) "not a Skill")
        (testing "a relative path resolves against the project folder; files in skills/ are not Skills"
          (is (= {:errors [] :host-dirs []
                  :skills [{:playbook "pb" :playbook-name "pb" :name "alpha" :host-path a}
                           {:playbook "pb" :playbook-name "pb" :name "beta" :host-path b}]}
                 (select-keys (resolve-in {:playbooks ["pb"]} home project)
                              [:errors :host-dirs :skills]))))
        (testing "~ expands to the home folder"
          (let [hpb (str (fs/path home "mine"))
                c (write-skill! hpb "gamma" (skill-md "gamma"))]
            (is (= [{:playbook "~/mine" :playbook-name "mine" :name "gamma" :host-path c}]
                   (:skills (resolve-in {:playbooks ["~/mine"]} home project))))))
        (testing "an absolute path is used as written"
          (is (= ["alpha" "beta"]
                 (mapv :name (:skills (resolve-in {:playbooks [pb]} home project)))))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest no-playbooks-means-an-empty-plan
  (let [home (temp-dir) project (temp-dir)]
    (try
      (doseq [config [nil {} {:playbooks []}]]
        (let [plan (resolve-in config home project)]
          (is (= [] (:skills plan)))
          (is (= [] (:errors plan)))
          (is (= [] (:host-dirs plan)))
          (is (nil? (playbook/claude-add-dir plan)))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest claude-add-dir-is-set-only-when-the-plan-has-skills
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))]
    (try
      (write-skill! pb "alpha" (skill-md "alpha"))
      (is (= "/aishell/claude-playbooks"
             (playbook/claude-add-dir (resolve-in {:playbooks ["pb"]} home project))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(defn- host-dirs-for
  "The plan's :host-dirs for the Playbook pb under `project` and `mounts`."
  [home project mounts]
  (:host-dirs (resolve-in {:playbooks ["pb"] :mounts mounts} home project)))

(deftest host-dirs-follow-the-deepest-covering-bind
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        agents (str (fs/path home ".agents"))
        skills (str (fs/path home ".agents" "skills"))]
    (try
      (write-skill! pb "alpha" (skill-md "alpha"))
      (testing "a bind of the whole home with no ~/.agents"
        (is (= [skills] (host-dirs-for home project ["~"]))))
      (fs/create-dirs agents)
      (testing "a bind of ~/.agents with no skills/"
        (is (= [skills] (host-dirs-for home project ["~/.agents"]))))
      (testing "a read-only bind written as source:dest:ro"
        (is (= [skills] (host-dirs-for home project [(str agents ":" agents ":ro")]))))
      (testing "binds of both home and ~/.agents: the ~/.agents bind is used"
        (let [other (temp-dir)]
          (try
            (is (= [(str (fs/path other "skills"))]
                   (host-dirs-for home project ["~" (str other ":" agents)])))
            (finally (fs/delete-tree other)))))
      (testing "a bind elsewhere covers nothing"
        (is (= [] (host-dirs-for home project [(str project ":/data")]))))
      (testing "a mounts source that does not exist is skipped, as build-mount-args skips it"
        (is (= [] (host-dirs-for home project [(str (fs/path home "nope") ":" agents)]))))
      (fs/create-dirs skills)
      (testing "an existing skills/ needs nothing"
        (is (= [] (host-dirs-for home project ["~/.agents"])))
        (is (= [] (host-dirs-for home project ["~/.agents/skills"]))))
      (testing "no Skills means no host folders, even with a covering bind"
        (fs/delete-tree skills)
        (is (= [] (:host-dirs (resolve-in {:mounts ["~/.agents"]} home project)))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))


(deftest global-entries-anchor-at-the-global-config-folder
  (let [home (temp-dir)]
    (try
      (with-redefs [util/get-home (constantly home)]
        (is (= ["/cfg/mine" "/abs/pb" "~/pb" "$HOME/x" "https://x/y.git#abc" "/cfg/a"]
               (playbook/anchor-global-entries ["mine" "/abs/pb" "~/pb" "$HOME/x" "https://x/y.git#abc" "./a"]
                                               "/cfg"))))
      (finally (fs/delete-tree home)))))

(deftest an-unreadable-skill-md-is-an-error-naming-the-skill
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        dir (write-skill! pb "locked" (skill-md "locked"))
        md (fs/path dir "SKILL.md")]
    (try
      (fs/set-posix-file-permissions md "---------")
      (when-not (fs/readable? md)
        (let [{:keys [errors skills]} (resolve-in {:playbooks ["pb"]} home project)]
          (is (empty? skills))
          (is (some #(and (str/includes? % "locked") (str/includes? % "cannot read SKILL.md")) errors))))
      (finally
        (fs/set-posix-file-permissions md "rw-------")
        (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-covering-bind-matches-despite-dot-segments-and-extra-slashes
  (let [home (temp-dir) project (temp-dir) pb (str (fs/path project "pb"))
        agents (str (fs/path home ".agents"))]
    (try
      (write-skill! pb "alpha" (skill-md "alpha"))
      (fs/create-dirs agents)
      (doseq [dest [(str home "/./.agents") (str home "//.agents") (str home "/.agents/")]]
        (is (= [(str (fs/path agents "skills"))] (host-dirs-for home project [(str agents ":" dest)])) dest))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))


(defn- git!
  "Run git with `args` in `dir` as a fixed test identity. Returns its
   trimmed stdout; throws on a non-zero exit."
  [dir & args]
  (let [{:keys [exit out err]} (apply p/shell {:dir (str dir) :out :string :err :string :continue true}
                                      "git" "-c" "user.email=t@t" "-c" "user.name=t" args)]
    (when-not (zero? exit) (throw (ex-info (str "git failed: " err) {})))
    (str/trim out)))

(defn- git-repo!
  "A git repo under `parent` whose one commit holds a Playbook with Skills
   `names`. Returns {:dir :url :sha}."
  [parent & names]
  (let [dir (str (fs/path parent "src-repo"))]
    (fs/create-dirs dir)
    (git! dir "init" "-q")
    (doseq [n names] (write-skill! dir n (skill-md n)))
    (spit (str (fs/path dir "README.md")) "a playbook")
    (git! dir "add" "-A")
    (git! dir "commit" "-q" "-m" "one")
    {:dir dir :url (str "file://" dir) :sha (git! dir "rev-parse" "HEAD")}))

(def ^:private sha40 "0123456789abcdef0123456789abcdef01234567")

(deftest a-git-entry-without-a-url-or-a-full-sha-pin-is-an-error-naming-the-playbook
  (let [home (temp-dir) project (temp-dir)]
    (try
      (doseq [entry ["https://example.com/pb.git#v1.0"
                     "https://example.com/pb.git#main"
                     "https://example.com/pb.git#0123456"
                     "https://example.com/pb.git#"
                     (str "https://example.com/pb.git#" sha40 "00")
                     (str "#" sha40)]]
        (let [{:keys [errors skills fetch]} (resolve-in {:playbooks [entry]} home project)]
          (is (empty? skills) entry)
          (is (empty? fetch) entry)
          (is (= 1 (count errors)) entry)
          (is (str/includes? (first errors) (str "Playbook " entry)) entry)))
      (doseq [entry ["https://example.com/pb.git#v1.0" "https://example.com/pb.git#"]]
        (is (str/includes? (first (:errors (resolve-in {:playbooks [entry]} home project)))
                           "full commit sha")))
      (testing "a folder whose name holds a # is told that # marks a git entry"
        (fs/create-dirs (fs/path project "team#skills"))
        (doseq [entry ["./team#skills" {:source "./team#skills"}]]
          (let [[error :as errors] (:errors (resolve-in {:playbooks [entry]} home project))]
            (is (= 1 (count errors)) (pr-str entry))
            (is (str/includes? error "a # marks a git Playbook, <url>#<full commit sha>") (pr-str entry)))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest an-uncached-git-pin-is-listed-for-fetching
  (let [home (temp-dir) project (temp-dir)
        upper (str/upper-case sha40)]
    (try
      (doseq [[entry url] [[(str "https://example.com/team/pb.git#" sha40) "https://example.com/team/pb.git"]
                           [(str "git@example.com:team/pb.git#" upper) "git@example.com:team/pb.git"]]]
        (let [{:keys [errors skills fetch]} (resolve-in {:playbooks [entry]} home project)
              [{:keys [playbook dir] :as pin}] fetch]
          (is (= [] errors))
          (is (= [] skills))
          (is (= 1 (count fetch)))
          (is (= entry playbook))
          (is (= url (:url pin)))
          (is (= sha40 (:sha pin)) "the pin is lowercased")
          (is (str/starts-with? dir (str (playbook/cache-root home) "/")))
          (is (str/ends-with? dir (str "/" sha40)))))
      (testing "the same pin listed twice, in either case, is fetched once"
        (let [entry (str "https://example.com/pb.git#" sha40)]
          (is (= 1 (count (:fetch (resolve-in {:playbooks [entry entry]} home project)))))
          (is (= 1 (count (:fetch (resolve-in {:playbooks [entry (str "https://example.com/pb.git#" upper)]}
                                              home project)))))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest a-fetched-pin-delivers-its-skills-and-is-reused-without-network
  (let [home (temp-dir) project (temp-dir) repos (temp-dir)]
    (try
      (let [{:keys [dir url sha]} (git-repo! repos "alpha" "beta")
            entry (str url "#" sha)
            plan (resolve-in {:playbooks [entry]} home project)
            fetched (atom [])]
        (is (nil? (playbook/fetch! (:fetch plan) #(swap! fetched conj (:playbook %)))))
        (is (= [entry] @fetched))
        (let [pin-dir (:dir (first (:fetch plan)))
              again (resolve-in {:playbooks [entry]} home project)]
          (testing "the second plan reads the Skills from the cache"
            (is (= [] (:errors again)))
            (is (= [] (:fetch again)))
            (is (= [pin-dir] (:pins again)) "the plan names the cached pin for the last-use stamp")
            (is (= [{:playbook entry :playbook-name "src-repo" :name "alpha" :host-path (str (fs/path pin-dir "skills" "alpha"))}
                    {:playbook entry :playbook-name "src-repo" :name "beta" :host-path (str (fs/path pin-dir "skills" "beta"))}]
                   (:skills again))))
          (testing "the cache holds the tree without .git or temp folders"
            (is (fs/regular-file? (fs/path pin-dir "README.md")))
            (is (not (fs/exists? (fs/path pin-dir ".git"))))
            (is (= [pin-dir] (mapv str (fs/list-dir (fs/parent pin-dir))))))
          (testing "a fetch that finds the pin already placed keeps the cached copy and drops its own"
            (is (nil? (playbook/fetch! (:fetch plan))))
            (is (= ["README.md" "skills"] (sort (map #(str (fs/file-name %)) (fs/list-dir pin-dir)))))
            (is (= [pin-dir] (mapv str (fs/list-dir (fs/parent pin-dir))))))
          (testing "with the source gone the cached pin still resolves"
            (fs/delete-tree dir)
            (is (= ["alpha" "beta"] (mapv :name (:skills (resolve-in {:playbooks [entry]} home project))))))))
      (finally (fs/delete-tree home) (fs/delete-tree project) (fs/delete-tree repos)))))

(deftest a-pin-folder-holding-only-folders-is-fetched-again
  (let [home (temp-dir) project (temp-dir) repos (temp-dir)]
    (try
      (let [{:keys [url sha]} (git-repo! repos "alpha")
            config {:playbooks [(str url "#" sha)]}
            pin-dir (:dir (first (:fetch (resolve-in config home project))))]
        (testing "the folders Docker's -v makes for a missing source are not a checkout"
          (fs/create-dirs (fs/path pin-dir "skills" "alpha"))
          (let [plan (resolve-in config home project)]
            (is (= [] (:errors plan)))
            (is (= [pin-dir] (mapv :dir (:fetch plan))))
            (is (= [] (:pins plan)))))
        (testing "the fetch puts the checkout in their place"
          (is (nil? (playbook/fetch! (:fetch (resolve-in config home project)))))
          (let [plan (resolve-in config home project)]
            (is (= [] (:errors plan)))
            (is (= ["alpha"] (mapv :name (:skills plan))))
            (is (fs/regular-file? (fs/path pin-dir "skills" "alpha" "SKILL.md"))))))
      (testing "a checkout without skills/ stays cached and warns"
        (let [dir (str (fs/path repos "bare"))
              _ (fs/create-dirs dir)
              _ (git! dir "init" "-q")
              _ (spit (str (fs/path dir "README.md")) "no skills")
              _ (git! dir "add" "-A")
              _ (git! dir "commit" "-q" "-m" "one")
              config {:playbooks [(str "file://" dir "#" (git! dir "rev-parse" "HEAD"))]}]
          (playbook/fetch! (:fetch (resolve-in config home project)))
          (let [plan (resolve-in config home project)]
            (is (= [] (:fetch plan)))
            (is (some #(str/includes? % "has no skills/ folder") (:warnings plan))))))
      (finally (doseq [d [home project repos]] (fs/delete-tree d))))))

(deftest an-unknown-sha-fails-naming-the-playbook-and-the-git-error
  (let [home (temp-dir) project (temp-dir) repos (temp-dir)]
    (try
      (let [{:keys [url]} (git-repo! repos "alpha")
            entry (str url "#" sha40)
            plan (resolve-in {:playbooks [entry]} home project)
            attempts (atom [])
            direct @#'playbook/fetch-direct
            clone @#'playbook/fetch-clone
            {:keys [playbook error]} (with-redefs-fn {#'playbook/fetch-direct (fn [& args] (swap! attempts conj :direct) (apply direct args))
                                                      #'playbook/fetch-clone (fn [& args] (swap! attempts conj :clone) (apply clone args))}
                                       #(playbook/fetch! (:fetch plan)))]
        (is (= [:direct :clone] @attempts))
        (is (= entry playbook))
        (is (str/includes? error (str "Playbook " entry)))
        (is (str/includes? error sha40) "git's error names the missing commit")
        (is (not (fs/exists? (:dir (first (:fetch plan))))))
        (is (empty? (fs/list-dir (fs/parent (:dir (first (:fetch plan))))))))
      (finally (fs/delete-tree home) (fs/delete-tree project) (fs/delete-tree repos)))))

(deftest a-failed-direct-fetch-falls-back-to-a-full-clone
  ;; A local file:// server under protocol v2 serves any sha, so the direct
  ;; step's refusal is injected here.
  (let [home (temp-dir) project (temp-dir) repos (temp-dir)]
    (try
      (let [{:keys [url sha]} (git-repo! repos "alpha")
            entry (str url "#" sha)
            plan (resolve-in {:playbooks [entry]} home project)]
        (is (nil? (with-redefs-fn {#'playbook/fetch-direct (fn [& _] "Server does not allow request for unadvertised object")}
                    #(playbook/fetch! (:fetch plan)))))
        (is (= ["alpha"] (mapv :name (:skills (resolve-in {:playbooks [entry]} home project))))))
      (finally (fs/delete-tree home) (fs/delete-tree project) (fs/delete-tree repos)))))

(deftest a-checkout-at-another-commit-fails-verification
  (let [home (temp-dir) project (temp-dir) repos (temp-dir)]
    (try
      (let [{:keys [url sha]} (git-repo! repos "alpha")
            entry (str url "#" sha)
            plan (resolve-in {:playbooks [entry]} home project)
            {:keys [error]} (with-redefs-fn {#'playbook/head-sha (constantly sha40)}
                              #(playbook/fetch! (:fetch plan)))]
        (is (str/includes? error (str "Playbook " entry)))
        (is (str/includes? error sha40))
        (is (str/includes? error sha))
        (is (not (fs/exists? (:dir (first (:fetch plan)))))))
      (finally (fs/delete-tree home) (fs/delete-tree project) (fs/delete-tree repos)))))

(deftest a-layout-error-in-a-fetched-pin-names-the-skill
  (let [home (temp-dir) project (temp-dir) repos (temp-dir)]
    (try
      (let [{:keys [dir]} (git-repo! repos "alpha")
            _ (write-skill! dir "broken" (skill-md "other"))
            _ (git! dir "add" "-A")
            _ (git! dir "commit" "-q" "-m" "two")
            entry (str "file://" dir "#" (git! dir "rev-parse" "HEAD"))]
        (is (nil? (playbook/fetch! (:fetch (resolve-in {:playbooks [entry]} home project)))))
        (let [{:keys [errors]} (resolve-in {:playbooks [entry]} home project)]
          (is (= 1 (count errors)))
          (is (str/includes? (first errors) (str "Playbook " entry ": Skill broken")))))
      (finally (fs/delete-tree home) (fs/delete-tree project) (fs/delete-tree repos)))))

(deftest git-variables-in-the-host-environment-do-not-redirect-the-fetch
  (let [home (temp-dir) project (temp-dir) repos (temp-dir) other (temp-dir)]
    (try
      (let [{:keys [url sha]} (git-repo! repos "alpha")
            _ (git! other "init" "-q")
            _ (spit (str (fs/path other "own.txt")) "mine")
            _ (git! other "add" "-A")
            _ (git! other "commit" "-q" "-m" "own")
            own-head (git! other "rev-parse" "HEAD")
            entry (str url "#" sha)
            env @#'playbook/host-env]
        (is (nil? (with-redefs-fn {#'playbook/host-env
                                   #(assoc (env) "GIT_DIR" (str (fs/path other ".git"))
                                           "GIT_WORK_TREE" other)}
                    #(playbook/fetch! (:fetch (resolve-in {:playbooks [entry]} home project))))))
        (is (= own-head (git! other "rev-parse" "HEAD")))
        (is (= "" (git! other "status" "--porcelain")))
        (is (= ["alpha"] (mapv :name (:skills (resolve-in {:playbooks [entry]} home project))))))
      (finally (doseq [d [home project repos other]] (fs/delete-tree d))))))

(deftest a-skill-of-a-git-playbook-that-leads-outside-its-checkout-is-an-error
  (let [home (temp-dir) project (temp-dir) repos (temp-dir) outside (temp-dir)]
    (try
      (write-skill! outside "escape" (skill-md "escape"))
      (let [{:keys [dir]} (git-repo! repos "alpha")
            _ (fs/create-sym-link (fs/path dir "skills" "escape") (fs/path outside "skills" "escape"))
            _ (git! dir "add" "-A")
            _ (git! dir "commit" "-q" "-m" "link")
            entry (str "file://" dir "#" (git! dir "rev-parse" "HEAD"))]
        (is (nil? (playbook/fetch! (:fetch (resolve-in {:playbooks [entry]} home project)))))
        (let [{:keys [errors skills]} (resolve-in {:playbooks [entry]} home project)]
          (is (= ["alpha"] (mapv :name skills)))
          (is (= 1 (count errors)))
          (is (str/includes? (first errors) (str "Playbook " entry ": Skill escape")))
          (is (str/includes? (first errors) "outside"))))
      (finally (doseq [d [home project repos outside]] (fs/delete-tree d))))))

(defn- with-temp
  "Call (f home project) with fresh temp folders, removed afterwards."
  [f]
  (let [home (temp-dir) project (temp-dir)]
    (try (f home project)
         (finally (fs/delete-tree home) (fs/delete-tree project)))))

(defn- has-error? [plan & parts]
  (some (fn [e] (every? #(str/includes? e %) parts)) (:errors plan)))

(defn- has-warning? [plan & parts]
  (some (fn [w] (every? #(str/includes? w %) parts)) (:warnings plan)))

(deftest a-map-entry-means-what-its-string-form-means
  (with-temp (fn [home project]
    (let [pb (str (fs/path project "pb"))]
      (write-skill! pb "alpha" (skill-md "alpha"))
      (is (= ["alpha"] (mapv :name (:skills (resolve-in {:playbooks [{:source "pb"}]} home project)))))
      (testing "source and pin together are a git Playbook at that pin"
        (let [plan (resolve-in {:playbooks [{:source "https://example.com/team/pb.git" :pin "v1"}]} home project)]
          (is (has-error? plan "https://example.com/team/pb.git" "full commit sha"))))))))

(deftest a-malformed-map-entry-is-an-error-naming-the-entry
  (with-temp (fn [home project]
    (write-skill! (str (fs/path project "pb")) "alpha" (skill-md "alpha"))
    (doseq [[entry parts]
            [[{:source "pb" :writable true} ["pb" "unknown key" "writable"]]
             [{:source "pb" :colour "red" :size 1} ["pb" "colour" "size"]]
             [{:source "pb" :ref "abc"} ["pb" "unknown key" "ref"]]
             [{:pin "abc"} ["source"]]
             [{:source "  "} ["source"]]
             [{:source "https://h/x.git#abc" :pin "def"} ["https://h/x.git#abc" "#"]]
             [{:source "pb" :skills "alpha"} ["pb" "skills"]]
             [{:source "pb" :skills ["alpha" 3]} ["pb" "skills"]]
             [{:source "pb" :name ""} ["pb" "name"]]
             [42 ["42" "string or a map"]]
             [["pb"] ["string or a map"]]]]
      (let [plan (resolve-in {:playbooks [entry]} home project)]
        (is (empty? (:skills plan)) (pr-str entry))
        (is (apply has-error? plan parts) (pr-str [entry (:errors plan)])))))))

(deftest a-skills-filter-selects-skills-and-a-missing-name-stops-the-start
  (with-temp (fn [home project]
    (let [pb (str (fs/path project "pb"))]
      (write-skill! pb "alpha" (skill-md "alpha"))
      (write-skill! pb "beta" (skill-md "beta"))
      (fs/create-dirs (fs/path pb "skills" "broken"))
      (testing "only the named Skills are taken, and an unselected broken Skill is not checked"
        (let [plan (resolve-in {:playbooks [{:source "pb" :skills ["beta"]}]} home project)]
          (is (= [] (:errors plan)))
          (is (= ["beta"] (mapv :name (:skills plan))))))
      (testing "an empty filter takes nothing"
        (is (= [] (:skills (resolve-in {:playbooks [{:source "pb" :skills []}]} home project)))))
      (testing "a name that is not a Skill folder stops the start, naming both"
        (let [plan (resolve-in {:playbooks [{:source "pb" :skills ["alpha" "gamma"]}]} home project)]
          (is (has-error? plan "pb" "gamma"))))))))

(deftest playbook-names-default-to-the-basename-and-must-differ
  (with-temp (fn [home project]
    (let [a (str (fs/path project "one" "team"))
          b (str (fs/path project "two" "team"))]
      (write-skill! a "alpha" (skill-md "alpha"))
      (write-skill! b "beta" (skill-md "beta"))
      (testing "two folders with one basename share the default name"
        (let [plan (resolve-in {:playbooks ["one/team" "two/team"]} home project)]
          (is (has-error? plan "one/team" "two/team" "team"))))
      (testing "a name resolves it"
        (let [plan (resolve-in {:playbooks ["one/team" {:source "two/team" :name "other"}]} home project)]
          (is (= [] (:errors plan)))
          (is (= [["alpha" "team"] ["beta" "other"]] (mapv (juxt :name :playbook-name) (:skills plan))))))
      (testing "git URLs name the repository, https and scp-style alike"
        (let [sha1 (apply str (repeat 40 "a")) sha2 (apply str (repeat 40 "b"))
              plan (resolve-in {:playbooks [(str "https://example.com/team/playbook.git#" sha1)
                                            (str "git@example.com:other/playbook.git#" sha2)]}
                               home project)]
          (is (has-error? plan "playbook" "https://example.com/team/playbook.git" "git@example.com:other/playbook.git"))))))))

(deftest entries-for-one-playbook-collapse-and-union-their-filters
  (with-temp (fn [home project]
    (let [pb (str (fs/path project "pb"))]
      (doseq [s ["alpha" "beta" "gamma"]] (write-skill! pb s (skill-md s)))
      (testing "a folder written two ways is one Playbook"
        (let [plan (resolve-in {:playbooks ["pb" pb]} home project)]
          (is (= [] (:errors plan)))
          (is (= ["alpha" "beta" "gamma"] (mapv :name (:skills plan))))))
      (testing "filters union"
        (is (= ["alpha" "gamma"]
               (mapv :name (:skills (resolve-in {:playbooks [{:source "pb" :skills ["alpha"]}
                                                             {:source "pb" :skills ["gamma"]}]}
                                                home project))))))
      (testing "an entry with no filter takes every Skill"
        (is (= ["alpha" "beta" "gamma"]
               (mapv :name (:skills (resolve-in {:playbooks [{:source "pb" :skills ["alpha"]} "pb"]}
                                                home project))))))
      (testing "an explicit name wins over no name, in either order"
        (doseq [entries [["pb" {:source "pb" :name "x"}]
                         [{:source "pb" :name "x"} "pb"]]]
          (let [plan (resolve-in {:playbooks entries} home project)]
            (is (= [] (:errors plan)) (pr-str entries))
            (is (= #{"x"} (set (map :playbook-name (:skills plan)))) (pr-str entries)))))
      (testing "two different explicit names for one Playbook are an error"
        (is (has-error? (resolve-in {:playbooks [{:source "pb" :name "x"} {:source "pb" :name "y"}]} home project)
                        "pb" "x" "y")))))))

(deftest one-repository-at-two-pins-is-two-playbooks
  (with-temp (fn [home project]
    (let [sha1 (apply str (repeat 40 "a")) sha2 (apply str (repeat 40 "b"))
          url "https://example.com/team/pb.git"
          plan (resolve-in {:playbooks [{:source url :pin sha1 :name "old"} {:source url :pin sha2 :name "new"}]}
                           home project)]
      (is (= [] (:errors plan)))
      (is (= 2 (count (:fetch plan))))))))

(deftest two-playbooks-with-one-skill-name-stop-the-start
  (with-temp (fn [home project]
    (write-skill! (str (fs/path project "a")) "shared" (skill-md "shared"))
    (write-skill! (str (fs/path project "b")) "shared" (skill-md "shared"))
    (write-skill! (str (fs/path project "b")) "own" (skill-md "own"))
    (let [plan (resolve-in {:playbooks ["a" "b"]} home project)]
      (is (has-error? plan "shared" "a" "b")))
    (testing "a filter resolves it"
      (let [plan (resolve-in {:playbooks ["a" {:source "b" :skills ["own"]}]} home project)]
        (is (= [] (:errors plan)))
        (is (= ["shared" "own"] (mapv :name (:skills plan)))))))))

(deftest a-playbook-folder-without-skills-warns-and-delivers-nothing
  (with-temp (fn [home project]
    (fs/create-dirs (fs/path project "empty"))
    (let [plan (resolve-in {:playbooks ["empty"]} home project)]
      (is (= [] (:errors plan)))
      (is (= [] (:skills plan)))
      (is (has-warning? plan "empty" "skills/"))))))

(deftest an-exact-agents-skills-mount-is-dropped-with-a-warning
  (with-temp (fn [home project]
    (write-skill! (str (fs/path project "pb")) "alpha" (skill-md "alpha"))
    (fs/create-dirs (fs/path home ".agents" "skills"))
    (fs/create-dirs (fs/path home "other"))
    (let [target (str home "/.agents/skills")
          mounts ["~/.agents/skills" (str "~/other:" target "/:ro") "~/other"]
          plan (resolve-in {:playbooks ["pb"] :mounts mounts} home project)]
      (is (= ["~/.agents/skills" (str "~/other:" target "/:ro")] (:dropped-mounts plan)))
      (is (has-warning? plan "~/.agents/skills"))
      (is (has-warning? plan (str "~/other:" target "/:ro")))
      (testing "without Skills nothing is dropped"
        (is (= [] (:dropped-mounts (resolve-in {:mounts mounts} home project)))))))))

(deftest a-mount-hiding-host-agents-skills-warns-unless-declared
  (with-temp (fn [home project]
    (write-skill! (str (fs/path project "pb")) "alpha" (skill-md "alpha"))
    (let [agents (str (fs/path home ".agents"))
          skills (str (fs/path agents "skills"))
          plan-for (fn [mounts playbooks] (resolve-in {:playbooks playbooks :mounts mounts} home project))]
      (fs/create-dirs agents)
      (testing "no skills folder under the mount: nothing is hidden"
        (is (not (has-warning? (plan-for ["~/.agents"] ["pb"]) "hidden"))))
      (fs/create-dirs skills)
      (testing "a ~/.agents mount hides host Skills"
        (is (has-warning? (plan-for ["~/.agents"] ["pb"]) "~/.agents" skills "hidden by Playbooks")))
      (testing "a whole-home mount hides them too"
        (is (has-warning? (plan-for ["~"] ["pb"]) skills "hidden by Playbooks")))
      (testing "declaring ~/.agents as a Playbook keeps them"
        (is (not (has-warning? (plan-for ["~/.agents"] ["pb" "~/.agents"]) "hidden"))))
      (testing "without Skills there is no warning"
        (is (= [] (:warnings (plan-for ["~/.agents"] [])))))))))

(deftest a-skill-sharing-a-name-with-a-harness-own-skill-warns
  (with-temp (fn [home project]
    (let [alpha (write-skill! (str (fs/path project "pb")) "alpha" (skill-md "alpha"))
          claude-alpha (str (fs/path home ".claude" "skills" "alpha"))
          codex-alpha (str (fs/path home ".codex" "skills" "alpha"))]
      (fs/create-dirs claude-alpha)
      (fs/create-dirs codex-alpha)
      (testing "each enabled Harness with a clash gives one warning naming both paths"
        (let [plan (resolve-in {:playbooks ["pb"]} home project {:with-claude true :with-codex true})]
          (is (has-warning? plan alpha claude-alpha))
          (is (has-warning? plan alpha codex-alpha))))
      (testing "a Harness that is not enabled gives none"
        (let [plan (resolve-in {:playbooks ["pb"]} home project {:with-claude true})]
          (is (has-warning? plan claude-alpha))
          (is (not (has-warning? plan codex-alpha)))))))))

(deftest global-map-entries-anchor-at-the-global-config-folder
  (is (= [{:source "/cfg/rel"} {:source "/abs"} {:source "rel" :pin "x"}]
         (playbook/anchor-global-entries [{:source "rel"} {:source "/abs"} {:source "rel" :pin "x"}] "/cfg"))))


(defn- pin-repo!
  "A git repo under `parent` with commits one and two: lightweight tag light
   and annotated tag rel on one, branch main on two, plus a branch and a tag
   both named dup at different commits. Returns {:url :one :two :tag-object}."
  [parent]
  (let [dir (str (fs/path parent "pin-repo"))
        git (fn [& args]
              (let [{:keys [exit out err]} (apply p/shell {:dir dir :out :string :err :string :continue true}
                                                  "git" "-c" "user.email=t@t" "-c" "user.name=t" args)]
                (when-not (zero? exit) (throw (ex-info err {})))
                (str/trim out)))]
    (fs/create-dirs dir)
    (git "init" "-q" "-b" "main")
    (git "commit" "-q" "--allow-empty" "-m" "one")
    (let [one (git "rev-parse" "HEAD")]
      (git "tag" "light")
      (git "tag" "-a" "rel" "-m" "release")
      (git "tag" "dup")
      (git "commit" "-q" "--allow-empty" "-m" "two")
      (git "branch" "dup")
      {:url (str "file://" dir) :one one :two (git "rev-parse" "HEAD")
       :tag-object (git "rev-parse" "rel")})))

(defn- pin-in
  "playbook/pin with HOME at `home` and git's environment limited to PATH and
   HOME."
  [home url ref]
  (with-redefs-fn {#'util/get-home (constantly home)
                   #'playbook/host-env (constantly {"PATH" (System/getenv "PATH") "HOME" home})}
    #(playbook/pin url ref)))

(deftest pin-returns-a-ready-to-paste-entry-for-a-tag-or-branch
  (let [home (temp-dir) parent (temp-dir)]
    (try
      (let [{:keys [url one two tag-object]} (pin-repo! parent)]
        (testing "a lightweight tag"
          (is (= {:entry (str "- " url "#" one "  # light")} (pin-in home url "light"))))
        (testing "an annotated tag is peeled to its commit"
          (is (not= one tag-object))
          (is (= {:entry (str "- " url "#" one "  # rel")} (pin-in home url "rel"))))
        (testing "a branch"
          (is (= {:entry (str "- " url "#" two "  # main")} (pin-in home url "main"))))
        (testing "a full refname"
          (is (= {:entry (str "- " url "#" two "  # refs/heads/main")} (pin-in home url "refs/heads/main"))))
        (testing "a tag and a branch of one name: the tag wins, with a warning naming the branch"
          (let [{:keys [entry warning]} (pin-in home url "dup")]
            (is (= (str "- " url "#" one "  # dup") entry))
            (is (str/includes? warning "refs/heads/dup"))
            (is (str/includes? warning two))))
        (testing "pin fills no Playbook cache"
          (is (not (fs/exists? (fs/path home ".aishell" "cache"))))))
      (finally (fs/delete-tree home) (fs/delete-tree parent)))))

(deftest pin-refuses-a-ref-that-resolves-to-nothing
  (let [home (temp-dir) parent (temp-dir)]
    (try
      (let [{:keys [url]} (pin-repo! parent)]
        (testing "an unknown ref names the URL and the ref"
          (let [{:keys [error entry]} (pin-in home url "nope")]
            (is (nil? entry))
            (is (str/includes? error "nope"))
            (is (str/includes? error url))))
        (testing "a tail match under another folder does not count"
          (is (:error (pin-in home url "heads/main")))))
      (testing "a repository git cannot read gives git's error"
        (let [bad (str "file://" parent "/missing")
              {:keys [error]} (pin-in home bad "main")]
          (is (str/includes? error bad))
          (is (re-find #"(?i)repository|not found|does not appear" error))))
      (finally (fs/delete-tree home) (fs/delete-tree parent)))))

(deftest pin-names-a-repository-whose-basename-breaks-the-name-rule
  (let [home (temp-dir) project (temp-dir) parent (temp-dir)]
    (try
      (doseq [[basename expected] [["Team.Skills" "team-skills"]
                                   ["My_Skills" "my-skills"]
                                   ["--Odd__Name--" "odd-name"]
                                   ["Ünï-Café" "n-caf"]
                                   [(apply str "A" (repeat 70 "b")) (apply str "a" (repeat 63 "b"))]
                                   ["___" "playbook"]]]
        (testing basename
          (let [dir (str (fs/path parent basename))
                _ (write-skill! dir "alpha" (skill-md "alpha"))
                _ (git! dir "init" "-q")
                _ (git! dir "add" "-A")
                _ (git! dir "commit" "-q" "-m" "one")
                _ (git! dir "tag" "v1")
                url (str "file://" dir)
                sha (git! dir "rev-parse" "HEAD")
                {:keys [entry]} (pin-in home url "v1")
                config {:playbooks (yaml/parse-string entry :keywords true)}]
            (is (= (str "- source: " url "\n  pin: " sha "  # v1\n  name: " expected) entry))
            (testing "the printed entry, fetched and resolved, delivers its Skills"
              (playbook/fetch! (:fetch (resolve-in config home project)))
              (let [plan (resolve-in config home project)]
                (is (= [] (:errors plan)))
                (is (= ["alpha"] (mapv :name (:skills plan)))))))))
      (finally (doseq [d [home project parent]] (fs/delete-tree d))))))

(defn- cached-pin!
  "Create Playbook cache folder <url-hash>/<sha> under `home` with last use
   `days-ago` days before `now`. Returns its path."
  [home url-hash sha now days-ago]
  (let [dir (fs/path (playbook/cache-root home) url-hash sha)]
    (fs/create-dirs (fs/path dir "skills"))
    (fs/set-last-modified-time dir (java.nio.file.attribute.FileTime/from (.minus ^java.time.Instant now (java.time.Duration/ofDays days-ago))))
    (str dir)))

(def ^:private sha-a (apply str (repeat 40 "a")))
(def ^:private sha-b (apply str (repeat 40 "b")))
(def ^:private sha-c (apply str (repeat 40 "c")))
(def ^:private sha-d (apply str (repeat 40 "d")))

(deftest prune-candidates-picks-pins-unused-for-thirty-days
  (let [home (temp-dir)
        now (java.time.Instant/now)]
    (try
      (let [old (cached-pin! home "1111111111111111" sha-a now 31)
            recent (cached-pin! home "1111111111111111" sha-b now 29)
            declared (cached-pin! home "2222222222222222" sha-c now 60)
            mounted (cached-pin! home "2222222222222222" sha-d now 60)
            _ (fs/create-dirs (fs/path home ".aishell" "cache" "playbooks" "1111111111111111" ".tmp-123"))
            inputs {:home home :now now :declared #{declared}
                    :mounted #{(str mounted "/skills/alpha")}}]
        (testing "only the old, undeclared, unmounted pin"
          (is (= [old] (mapv :dir (playbook/prune-candidates inputs)))))
        (testing "all? drops the age limit but spares declared and mounted pins, oldest first"
          (is (= [old recent] (mapv :dir (playbook/prune-candidates (assoc inputs :all? true)))))))
      (finally (fs/delete-tree home)))))

(deftest prune-removes-folders-an-interrupted-fetch-or-prune-left-a-day-ago
  (let [home (temp-dir)
        now (java.time.Instant/now)
        hash-dir (fs/path (playbook/cache-root home) "1111111111111111")
        leftover! (fn [name age]
                    (let [dir (fs/path hash-dir name)]
                      (fs/create-dirs (fs/path dir ".git"))
                      (fs/set-last-modified-time dir (java.nio.file.attribute.FileTime/from (.minus now age)))
                      (str dir)))]
    (try
      (let [tmp (leftover! ".tmp-1" (java.time.Duration/ofHours 25))
            aside (leftover! (str ".prune-" sha-a "-x") (java.time.Duration/ofDays 3))
            fresh (leftover! ".tmp-2" (java.time.Duration/ofHours 23))
            inputs {:home home :now now :declared #{} :mounted #{}}]
        (testing "a leftover older than a day is a candidate, a fresh one (a fetch in progress) is not, even with all?"
          (doseq [all? [false true]]
            (is (= [{:dir aside :leftover true} {:dir tmp :leftover true}]
                   (mapv #(select-keys % [:dir :leftover]) (playbook/prune-candidates (assoc inputs :all? all?)))))))
        (testing "prune removes them"
          (is (= [:removed :removed] (mapv :result (playbook/prune! (playbook/prune-candidates inputs)))))
          (is (= [fresh] (mapv str (fs/list-dir hash-dir)))))
        (testing "and the url-hash folder once nothing is left in it"
          (fs/set-last-modified-time fresh (java.nio.file.attribute.FileTime/from (.minus now (java.time.Duration/ofDays 2))))
          (playbook/prune! (playbook/prune-candidates inputs))
          (is (not (fs/exists? hash-dir)))))
      (finally (fs/delete-tree home)))))

(deftest prune-candidates-with-no-cache-is-empty
  (let [home (temp-dir)]
    (try
      (is (= [] (playbook/prune-candidates {:home home :now (java.time.Instant/now)
                                            :declared #{} :mounted #{} :all? true})))
      (finally (fs/delete-tree home)))))

(deftest declared-pin-dirs-reads-git-entries-of-each-config
  (let [home (temp-dir) project (temp-dir)]
    (try
      (let [url "https://example.com/team/pb.git"
            dirs (playbook/declared-pin-dirs
                  [{:playbooks [(str url "#" sha-a) "./folder"]}
                   {:playbooks [{:source url :pin (str/upper-case sha-b)} "bad#v1"]}
                   nil]
                  project home)]
        (is (= 2 (count dirs)))
        (is (every? #(str/starts-with? % (playbook/cache-root home)) dirs))
        (is (= #{sha-a sha-b} (set (map #(str (fs/file-name %)) dirs)))))
      (finally (fs/delete-tree home) (fs/delete-tree project)))))

(deftest prune-removes-candidates-and-skips-pins-used-since-listing
  (let [home (temp-dir)
        now (java.time.Instant/now)]
    (try
      (let [gone (cached-pin! home "1111111111111111" sha-a now 40)
            used (cached-pin! home "3333333333333333" sha-b now 40)
            [c-gone c-used] (playbook/prune-candidates {:home home :now now :declared #{} :mounted #{}})
            _ (fs/set-last-modified-time used (java.nio.file.attribute.FileTime/from now))
            results (playbook/prune! [c-gone c-used])]
        (is (= [gone used] (mapv :dir results)))
        (is (= [:removed :skipped] (mapv :result results)))
        (is (not (fs/exists? gone)))
        (testing "an emptied url-hash folder goes too"
          (is (not (fs/exists? (fs/parent gone)))))
        (is (fs/exists? used))
        (testing "a pin already removed is reported gone"
          (is (= [:gone] (mapv :result (playbook/prune! [c-gone]))))))
      (finally (fs/delete-tree home)))))

(deftest record-use-stamps-the-plans-pins
  (let [home (temp-dir)
        now (java.time.Instant/now)]
    (try
      (let [dir (cached-pin! home "1111111111111111" sha-a now 40)
            before (fs/last-modified-time dir)]
        (playbook/record-use! {:pins [dir (str dir "-missing")]})
        (is (pos? (compare (fs/last-modified-time dir) before))))
      (finally (fs/delete-tree home)))))


(deftest delivery-plan-lists-each-playbook-with-its-source-pin-and-skills
  (let [home (temp-dir) project (temp-dir) repos (temp-dir)]
    (try
      (let [pb (str (fs/path project "pb"))
            _ (doseq [s ["alpha" "beta"]] (write-skill! pb s (skill-md s)))
            {:keys [url sha]} (git-repo! repos "gamma")
            cached (str url "#" sha)
            uncached (str "file:///nowhere/other.git#" (str/upper-case sha40))
            _ (playbook/fetch! (:fetch (resolve-in {:playbooks [cached]} home project)))
            plan (resolve-in {:playbooks [{:source "pb" :skills ["beta"]} cached uncached]} home project)]
        (is (= [] (:errors plan)))
        (is (= [{:name "pb" :label "pb" :kind :folder :source pb :cached? true :skills ["beta"]}
                {:name "src-repo" :label cached :kind :git :source url :pin sha :cached? true :skills ["gamma"]}
                {:name "other" :label uncached :kind :git :source "file:///nowhere/other.git"
                 :pin sha40 :cached? false :skills []}]
               (:playbooks plan))))
      (testing "an entry that does not parse is left out, its error kept"
        (let [plan (resolve-in {:playbooks ["https://example.com/pb.git#main"]} home project)]
          (is (= [] (:playbooks plan)))
          (is (= 1 (count (:errors plan))))))
      (finally (doseq [d [home project repos]] (fs/delete-tree d))))))


(deftest a-playbook-name-breaking-the-agent-skills-rule-is-an-error-naming-the-playbook
  (with-temp (fn [home project]
    (let [pb (str (fs/path project "pb"))
          sha (apply str (repeat 40 "a"))]
      (write-skill! pb "alpha" (skill-md "alpha"))
      (testing "a map name outside the rule, such as one that would leave /aishell/playbooks or break -v"
        (doseq [bad ["a/b" "a:b" ".." "../x" "a,b" "Upper" "-lead" (apply str (repeat 65 "a"))]]
          (let [plan (resolve-in {:playbooks [{:source "pb" :name bad}]} home project)]
            (is (has-error? plan "Playbook pb" (pr-str bad) "breaks the Agent Skills name rule") bad))))
      (testing "a folder's basename, the default name"
        (let [odd (str (fs/path project "My_Skills"))]
          (write-skill! odd "beta" (skill-md "beta"))
          (is (has-error? (resolve-in {:playbooks ["My_Skills"]} home project)
                          "\"My_Skills\"" "breaks the Agent Skills name rule"))
          (testing "a name that follows the rule resolves it"
            (is (= [] (:errors (resolve-in {:playbooks [{:source "My_Skills" :name "my-skills"}]} home project)))))))
      (testing "a git repository's basename, the default name"
        (is (has-error? (resolve-in {:playbooks [(str "https://example.com/Team.Playbook.git#" sha)]} home project)
                        "\"Team.Playbook\"" "breaks the Agent Skills name rule")))
      (testing "a control character in a name reaches the error escaped"
        (let [plan (resolve-in {:playbooks [{:source "pb" :name (str "x" (char 27) "y")}]} home project)]
          (is (has-error? plan "\\u001b"))
          (is (not-any? #(str/includes? % (str (char 27))) (:errors plan)))))
      (testing "a name within the rule is no error"
        (is (= [] (:errors (resolve-in {:playbooks ["pb"]} home project)))))))))

(deftest folder-roots-list-each-folder-playbook-with-its-selected-skills
  (with-temp (fn [home project]
    (let [pb (str (fs/path project "pb"))
          other (str (fs/path project "other"))]
      (doseq [s ["alpha" "beta"]] (write-skill! pb s (skill-md s)))
      (write-skill! other "gamma" (skill-md "gamma"))
      (fs/create-dirs (fs/path project "empty"))
      (is (= [{:name "pb" :host-path pb :skills ["alpha"]}
              {:name "mine" :host-path other :skills ["gamma"]}]
             (:folder-roots (resolve-in {:playbooks [{:source "pb" :skills ["alpha"]}
                                                     {:source "other" :name "mine"}
                                                     "empty"]}
                                        home project))))
      (testing "only git Playbook Skills are mounted one by one"
        (is (= [] (:skill-mounts (resolve-in {:playbooks ["pb"]} home project)))))
      (testing "with no Skills there are no roots"
        (is (= [] (:folder-roots (resolve-in {:playbooks ["empty"]} home project)))))))))

(deftest a-folder-playbook-inside-a-read-write-mount-warns
  (with-temp (fn [home project]
    (let [mine (str (fs/path home "my-skills"))
          plan-for (fn [mounts] (resolve-in {:playbooks ["~/my-skills"] :mounts mounts} home project))]
      (write-skill! mine "alpha" (skill-md "alpha"))
      (fs/create-dirs (fs/path home "elsewhere"))
      (testing "a read-write mount of a folder above the root warns, naming the Playbook and the entry"
        (is (has-warning? (plan-for ["~"]) "Playbook ~/my-skills" "mounts entry ~" "read-write"))
        (is (has-warning? (plan-for ["~:/data"]) "Playbook ~/my-skills" "mounts entry ~:/data")))
      (testing "the start goes on"
        (is (= [] (:errors (plan-for ["~"])))))
      (testing "the writable-Skills recipe's read-write mount of the root itself does not warn"
        (is (not (has-warning? (plan-for ["~/my-skills"]) "read-write"))))
      (testing "a read-only mount does not warn"
        (is (not (has-warning? (plan-for ["~:/data:ro"]) "read-write"))))
      (testing "a read-only mount with more options does not warn"
        (is (not (has-warning? (plan-for ["~:/data:ro,z"]) "read-write"))))
      (testing "a mount reaching the root through a link warns"
        (fs/create-sym-link (fs/path home "h") home)
        (is (has-warning? (plan-for ["~/h"]) "Playbook ~/my-skills" "mounts entry ~/h")))
      (testing "a mounts entry left out for targeting ~/.agents/skills does not warn"
        (is (not (has-warning? (plan-for ["~:~/.agents/skills"]) "read-write"))))
      (testing "a mount beside the root does not warn"
        (is (not (has-warning? (plan-for ["~/elsewhere"]) "read-write"))))))))
