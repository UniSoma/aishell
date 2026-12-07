(ns aishell.check-test
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [babashka.fs :as fs]
            [aishell.util :as util]
            [aishell.docker.naming :as naming]
            [aishell.check :as check]
            [aishell.cli :as cli]
            [aishell.config :as config]
            [aishell.state :as state]
            [aishell.docker.build :as build]
            [aishell.docker.extension :as ext]
            [aishell.docker :as docker]
            [aishell.docker.base :as base]
            [aishell.docker.hash :as hash]
            [aishell.docker.templates :as templates]
            [aishell.output :as output]
            [aishell.playbook :as playbook]
            [babashka.process :as p]))

(def ^:private check-isolation #'check/check-claude-isolation)
(def ^:private check-harnesses #'check/check-harnesses)
(def ^:private check-vscode #'check/check-vscode)
(def ^:private check-config #'check/check-config)

(defn- with-temp-env
  "Run f with util/get-home and util/state-dir redefined to fresh temp dirs.
   Calls f with a map of {:home :state :project-dir}, returning the captured
   stdout string."
  [f]
  (let [home (str (fs/create-temp-dir))
        state (str (fs/create-temp-dir))
        project-dir (str (fs/create-temp-dir))]
    (with-redefs [util/get-home (fn [] home)
                  util/state-dir (fn [] state)]
      (with-out-str
        (f {:home home :state state :project-dir project-dir})))))

(deftest reports-shared-mode
  (let [out (with-temp-env
              (fn [{:keys [project-dir]}]
                (check-isolation project-dir {} {:with-claude true})))]
    (testing "shared is the default and is reported"
      (is (str/includes? out "Claude isolation: shared"))
      (is (not (str/includes? out "Claude isolation: project"))))))

(deftest reports-project-mode
  (let [out (with-temp-env
              (fn [{:keys [project-dir]}]
                (check-isolation project-dir
                                 {:claude_isolation "project"}
                                 {:with-claude true})))]
    (testing "project mode reported with state dir and no-creds branch"
      (is (str/includes? out "Claude isolation: project"))
      (is (str/includes? out "Claude project state dir"))
      (is (str/includes? out "Claude credentials: none yet")))))

(deftest project-mode-reports-existing-state-dir
  (let [path (atom nil)
        out (with-temp-env
              (fn [{:keys [project-dir]}]
                (let [dot-claude (naming/claude-dot-claude-dir project-dir)]
                  (reset! path dot-claude)
                  (fs/create-dirs dot-claude))
                (check-isolation project-dir
                                 {:claude_isolation "project"}
                                 {:with-claude true})))]
    (testing "existing state dir reported by path, as present"
      (is (str/includes? out @path))
      (is (str/includes? out "Claude project state dir:"))
      (is (not (str/includes? out "created on first start"))))))

(deftest project-mode-host-mounted-credentials
  (let [out (with-temp-env
              (fn [{:keys [home project-dir]}]
                (let [host-claude (fs/path home ".claude")]
                  (fs/create-dirs host-claude)
                  (spit (str (fs/path host-claude ".credentials.json")) "{}"))
                (check-isolation project-dir
                                 {:claude_isolation "project"}
                                 {:with-claude true})))]
    (testing "host credentials reported as host-mounted"
      (is (str/includes? out "Claude credentials: host-mounted")))))

(deftest project-mode-project-local-credentials
  (let [out (with-temp-env
              (fn [{:keys [project-dir]}]
                (let [dot-claude (naming/claude-dot-claude-dir project-dir)]
                  (fs/create-dirs dot-claude)
                  (spit (str (fs/path dot-claude ".credentials.json")) "{}"))
                (check-isolation project-dir
                                 {:claude_isolation "project"}
                                 {:with-claude true})))]
    (testing "project-local credentials reported and promotion noted"
      (is (str/includes? out "Claude credentials: project-local"))
      (is (str/includes? out "promoted on next start")))))

(deftest no-output-when-claude-not-installed
  (let [out (with-temp-env
              (fn [{:keys [project-dir]}]
                (check-isolation project-dir
                                 {:claude_isolation "project"}
                                 {:with-claude false})))]
    (testing "gated on :with-claude — nothing printed when Claude absent"
      (is (str/blank? out)))))

(deftest harness-report-uses-canonical-labels
  (let [out (with-out-str (check-harnesses {:with-claude true
                                            :with-codex true :codex-version "1.2.3"
                                            :with-copilot true :copilot-version "0.0.339"
                                            :with-omp true :omp-version "18.12.1"}))]
    (testing "every harness is reported, by its canonical label"
      (is (str/includes? out "Claude Code installed"))
      (is (str/includes? out "Codex CLI installed (1.2.3)"))
      (is (str/includes? out "GitHub Copilot CLI installed (0.0.339)"))
      (is (str/includes? out "Pi coding agent not installed"))
      (is (str/includes? out "oh-my-pi (omp) installed (18.12.1)"))
      (is (str/includes? out "Gemini CLI not installed"))
      (is (str/includes? out "OpenCode not installed")))
    (testing "Gitleaks is not reported"
      (is (not (str/includes? out "Gitleaks"))))))

(deftest staleness-check-passes-a-foundation-built-from-current-content
  (let [out (with-out-str
              (#'check/check-foundation-staleness
               {:dockerfile-hash (hash/compute-hash templates/foundation-content)}))]
    (is (str/includes? out "Foundation image matches its embedded Dockerfile"))))

(deftest staleness-check-prefers-foundation-hash-over-dockerfile-hash
  (let [out (with-out-str
              (#'check/check-foundation-staleness
               {:foundation-hash (hash/compute-hash templates/foundation-content)
                :dockerfile-hash "old"}))]
    (is (str/includes? out "Foundation image matches its embedded Dockerfile"))))

(deftest base-image-check-looks-up-the-base-image-tag
  (let [checked (atom nil)]
    (with-redefs [base/base-image-tag "aishell:base-under-test"
                  docker/image-exists? (fn [tag] (reset! checked tag) true)]
      (with-out-str (#'check/check-base-image)))
    (is (= "aishell:base-under-test" @checked))))

(deftest base-dockerfile-check-says-the-base-image-is-built-from-it
  (with-redefs [base/base-dockerfile-exists? (constantly true)
                base/needs-base-rebuild? (constantly false)]
    (let [out (with-out-str (#'check/check-base-dockerfile))]
      (is (not (str/includes? out "custom")))
      (is (str/includes? out "Base image: built from ~/.aishell/Dockerfile")))))

(defn- state-as-setup-writes-it
  "Run cli/handle-setup with Docker stubbed out and return the state map it
   writes."
  []
  (let [written (atom nil)]
    (with-redefs [state/warn-removed-harnesses! (fn [])
                  state/read-state (constantly nil)
                  state/write-state (fn [s] (reset! written s))
                  docker/image-exists? (constantly true)
                  build/build-foundation-image (constantly {:success true :image build/foundation-image-tag})
                  base/ensure-base-image (constantly {:success true :image base/base-image-tag})
                  config/load-config (constantly {})]
      (with-out-str (cli/handle-setup {:opts {}})))
    @written))

(deftest image-checks-on-setup-state-check-the-base-image
  (let [setup-state (state-as-setup-writes-it)
        rebuild-base-tag (atom nil)
        out (with-redefs [docker/image-exists? (constantly true)
                          base/base-dockerfile-exists? (constantly true)
                          base/needs-base-rebuild? (constantly false)
                          ext/project-extension-path (constantly "/project/.aishell/Dockerfile")
                          ext/compute-extended-tag (constantly "aishell:ext-under-test")
                          ext/needs-extended-rebuild?
                          (fn [_extended-tag base-tag _project-dir]
                            (reset! rebuild-base-tag base-tag)
                            (not= base-tag base/base-image-tag))]
              (with-out-str (#'check/check-images setup-state "/project")))]
    (testing "the Base image is reported by the Base image tag"
      (is (str/includes? out (str "Base image exists: " base/base-image-tag)))
      (is (not (str/includes? out build/foundation-image-tag))))
    (testing "the Extended image is compared against the Base image"
      (is (= base/base-image-tag @rebuild-base-tag))
      (is (str/includes? out "Project extension is up to date: aishell:ext-under-test")))))

(deftest image-checks-ignore-the-image-tag-older-setups-wrote
  (let [checked (atom [])]
    (with-redefs [docker/image-exists? (fn [tag] (swap! checked conj tag) true)
                  base/base-dockerfile-exists? (constantly false)
                  ext/project-extension-path (constantly nil)]
      (with-out-str (#'check/check-images {:image-tag build/foundation-image-tag}
                                          "/project")))
    (is (= [base/base-image-tag] @checked))))

(deftest vscode-check-follows-the-setup-option
  (testing "disabled: one info line, and no lookup for code"
    (let [looked-up (atom false)
          out (with-redefs [fs/which (fn [& _] (reset! looked-up true) nil)]
                (with-out-str (check-vscode {:with-claude true})))]
      (is (str/includes? out "VSCode disabled (aishell setup --with-vscode)"))
      (is (false? @looked-up))))
  (testing "enabled and code missing: a warning"
    (let [out (with-redefs [fs/which (constantly nil)]
                (with-out-str (check-vscode {:with-vscode true})))]
      (is (str/includes? out "VSCode 'code' CLI not found")))))


(def ^:private check-security #'check/check-security)

(defn- security-report
  "Run check-security on cfg. Returns [result stdout]."
  [cfg]
  (let [result (atom nil)
        out (binding [output/*json-output* false]
              (with-out-str (reset! result (check-security cfg))))]
    [@result out]))

(deftest security-check-names-the-active-profile
  (is (str/includes? (second (security-report {})) "Security profile: default"))
  (is (str/includes? (second (security-report {:security_profile "strict"}))
                     "Security profile: strict")))

(deftest security-check-fails-on-refused-entries
  (let [[result out] (security-report {:docker_args ["--privileged" "--hostname=x"]
                                       :mounts ["/var/run/docker.sock"]})]
    (is (= :fail result))
    (is (str/includes? out "docker_args: --privileged"))
    (is (str/includes? out "mounts: /var/run/docker.sock"))
    (is (not (str/includes? out "--hostname=x")))))

(deftest security-check-reads-docker-args-as-a-launch-does
  (testing "string-form docker_args"
    (let [[result out] (security-report {:docker_args "--privileged --hostname=x"})]
      (is (= :fail result))
      (is (str/includes? out "docker_args: --privileged")))))

(deftest security-check-fails-on-an-unknown-profile-without-exiting
  (let [[result out] (security-report {:security_profile "max"})]
    (is (= :fail result))
    (is (str/includes? out "Invalid security_profile"))))

(deftest security-check-passes-a-clean-config
  (let [[result out] (security-report {:docker_args ["--hostname=x"]})]
    (is (not= :fail result))
    (is (str/includes? out "No refused docker_args, mounts or env entries"))))

(deftest security-check-fails-on-entries-that-reach-the-root-entrypoint
  (let [[result out] (security-report {:env {:LD_PRELOAD "/x.so"}
                                       :mounts ["/x:/etc"]
                                       :docker_args ["--entrypoint=bash"]})]
    (is (= :fail result))
    (is (str/includes? out "env: LD_PRELOAD"))
    (is (str/includes? out "mounts: /x:/etc"))
    (is (str/includes? out "docker_args: --entrypoint=bash"))))


(def ^:private check-playbooks #'check/check-playbooks)

(defn- skill!
  "Write a minimal Skill named skill-name under playbook-dir's skills/ folder."
  [playbook-dir skill-name]
  (let [dir (fs/path playbook-dir "skills" skill-name)]
    (fs/create-dirs dir)
    (spit (str (fs/path dir "SKILL.md")) (str "---\nname: " skill-name "\n---\n"))))

(defn- playbooks-report
  "Run check-playbooks on cfg in fresh temp home and project folders, after
   (setup project) fills the project folder. Returns [result stdout project];
   both folders are deleted by then."
  ([cfg] (playbooks-report cfg (fn [_])))
  ([cfg setup]
   (let [home (str (fs/create-temp-dir))
         project (str (fs/create-temp-dir))
         result (atom nil)]
     (try
       (setup project)
       (let [out (with-redefs [util/get-home (constantly home)]
                   (with-out-str (reset! result (check-playbooks cfg project home nil))))]
         [@result out project])
       (finally (fs/delete-tree home) (fs/delete-tree project))))))

(deftest playbooks-check-lists-each-playbook-with-its-source-and-skills
  (let [[result out project] (playbooks-report {:playbooks ["pb"]}
                                               #(doseq [s ["alpha" "beta"]] (skill! (fs/path % "pb") s)))]
    (is (not= :fail result))
    (is (str/includes? out "Playbooks"))
    (is (str/includes? out (str "pb: " (fs/path project "pb") "\n")))
    (is (not (re-find #"\((read-only|writable)\)" out)))
    (is (str/includes? out "Skills: alpha, beta"))))

(deftest playbooks-check-shows-an-uncached-pin-as-will-fetch-without-git
  (let [sha (apply str (repeat 40 "a"))
        boom (fn [& _] (throw (ex-info "check must not fetch or run git" {})))
        [result out] (with-redefs [playbook/fetch! boom
                                   playbook/prepare! boom
                                   p/shell boom
                                   p/process boom]
                       (playbooks-report {:playbooks [(str "file:///nowhere/pb.git#" sha)]}))]
    (is (not= :fail result))
    (is (str/includes? out (str "pb: file:///nowhere/pb.git#" sha "\n")))
    (is (str/includes? out "will fetch on start"))))

(deftest playbooks-check-fails-on-errors-and-shows-warnings
  (testing "a missing folder fails the check"
    (let [[result out] (playbooks-report {:playbooks ["missing"]})]
      (is (= :fail result))
      (is (str/includes? out "Playbook missing not found"))))
  (testing "a Skill folder name breaking the Agent Skills name rule fails the check"
    (let [[result out] (playbooks-report {:playbooks ["pb"]} #(skill! (fs/path % "pb") "Upper"))]
      (is (= :fail result))
      (is (str/includes? out "\"Upper\" breaks the Agent Skills name rule"))))
  (testing "a folder without skills/ warns and passes"
    (let [[result out] (playbooks-report {:playbooks ["empty"]} #(fs/create-dirs (fs/path % "empty")))]
      (is (not= :fail result))
      (is (str/includes? out "Skills: none"))
      (is (str/includes? out "has no skills/ folder")))))

(deftest playbooks-check-prints-nothing-without-playbooks
  (doseq [cfg [{} {:playbooks []}]]
    (let [[result out] (playbooks-report cfg)]
      (is (nil? result))
      (is (= "" out)))))


(defn- config-report
  "Stdout of check-config over a git repo project whose .aishell/ holds
   config.local.yaml when local?, a .gitignore with `ignore` lines, and the
   Local config staged in git when commit?."
  [local? ignore & {:keys [commit?]}]
  (with-temp-env
    (fn [{:keys [project-dir]}]
      (p/shell {:dir project-dir :out :string :err :string} "git" "init" "-q")
      (fs/create-dirs (fs/path project-dir ".aishell"))
      (when local?
        (spit (str (fs/path project-dir ".aishell" "config.local.yaml")) "mounts: [/l]\n"))
      (when ignore
        (spit (str (fs/path project-dir ".gitignore")) ignore))
      (when commit?
        (p/shell {:dir project-dir :out :string :err :string}
                 "git" "add" "-f" ".aishell/config.local.yaml"))
      (binding [*err* (java.io.StringWriter.)]
        (check-config project-dir)))))

(deftest config-check-lists-the-local-config-only-when-present
  (is (not (str/includes? (config-report false nil) "Local config")))
  (let [out (config-report true ".aishell/config.local.yaml\n")]
    (is (re-find #"Local config: .*\.aishell/config\.local\.yaml" out))
    (is (not (str/includes? out "not gitignored")))))

(deftest config-check-warns-when-the-local-config-is-not-gitignored
  (is (str/includes? (config-report true nil) "not gitignored")))

(deftest config-check-says-to-untrack-a-tracked-local-config
  (let [out (config-report true ".aishell/config.local.yaml\n" :commit? true)]
    (is (str/includes? out "tracked by git; run: git rm --cached .aishell/config.local.yaml"))
    (is (not (str/includes? out "not gitignored")))))
