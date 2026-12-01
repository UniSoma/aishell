(ns aishell.config-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [aishell.config :as config]
            [aishell.harness :as harness]
            [aishell.output :as output]
            [aishell.util :as util]))

(deftest resolve-claude-isolation-defaults-to-shared
  (testing "absent key defaults to :shared"
    (is (= :shared (config/resolve-claude-isolation {})))
    (is (= :shared (config/resolve-claude-isolation nil))))
  (testing "nil value defaults to :shared"
    (is (= :shared (config/resolve-claude-isolation {:claude_isolation nil}))))
  (testing "explicit shared is :shared"
    (is (= :shared (config/resolve-claude-isolation {:claude_isolation "shared"}))))
  (testing "unknown value falls back to :shared"
    (is (= :shared (config/resolve-claude-isolation {:claude_isolation "bogus"})))))

(deftest resolve-claude-isolation-project
  (testing "project value resolves to :project"
    (is (= :project (config/resolve-claude-isolation {:claude_isolation "project"}))))
  (testing "keyword value also resolves (coerced via name)"
    (is (= :project (config/resolve-claude-isolation {:claude_isolation :project})))))

(defn- captured-warnings [f]
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (f))
    (str err)))

(deftest validate-claude-isolation-warns-on-invalid
  (testing "invalid value produces a warning naming the value and valid options"
    (let [out (captured-warnings
               #(config/validate-claude-isolation "bogus" "/tmp/config.yaml"))]
      (is (re-find #"Invalid claude_isolation" out))
      (is (re-find #"bogus" out))
      (is (re-find #"shared, project" out))))
  (testing "valid values do not warn"
    (is (= "" (captured-warnings #(config/validate-claude-isolation "shared" "/x"))))
    (is (= "" (captured-warnings #(config/validate-claude-isolation "project" "/x"))))))

(deftest merge-configs-claude-isolation-project-overrides-global
  (testing "project claude_isolation overrides global (scalar override) and survives merge"
    (let [merged (config/merge-configs {:claude_isolation "shared"}
                                       {:claude_isolation "project"})]
      (is (= "project" (:claude_isolation merged)))
      (is (= :project (config/resolve-claude-isolation merged)))))
  (testing "global-only value survives merge when project omits it"
    (let [merged (config/merge-configs {:claude_isolation "project"} {})]
      (is (= "project" (:claude_isolation merged)))))
  (testing "guards against the :else-drop trap: value is not silently dropped"
    (let [merged (config/merge-configs {} {:claude_isolation "project"})]
      (is (contains? merged :claude_isolation)))))

(deftest merge-configs-claude-shared-paths-additive
  (testing "global and project claude_shared_paths concatenate (list-key merge)"
    (let [merged (config/merge-configs {:claude_shared_paths ["a" "b"]}
                                       {:claude_shared_paths ["c"]})]
      (is (= ["a" "b" "c"] (:claude_shared_paths merged)))))
  (testing "project-only claude_shared_paths survives the merge (not :else-dropped)"
    (let [merged (config/merge-configs {} {:claude_shared_paths ["c"]})]
      (is (= ["c"] (:claude_shared_paths merged)))))
  (testing "global-only claude_shared_paths survives the merge"
    (let [merged (config/merge-configs {:claude_shared_paths ["a"]} {})]
      (is (= ["a"] (:claude_shared_paths merged))))))

(deftest validate-claude-shared-paths-warns-on-bad-entries
  (testing "non-list value warns"
    (is (re-find #"must be a list"
                 (captured-warnings
                  #(config/validate-claude-shared-paths "nope" "/x")))))
  (testing "blank/non-string entries warn"
    (is (re-find #"non-empty string"
                 (captured-warnings
                  #(config/validate-claude-shared-paths ["ok" "" 5] "/x")))))
  (testing "valid list of strings does not warn"
    (is (= "" (captured-warnings
               #(config/validate-claude-shared-paths ["skills" "notes/x.md"] "/x"))))))

(deftest harness-args-accepts-every-harness
  (testing "each registry harness is accepted"
    (doseq [{:keys [subcommand]} harness/registry]
      (is (= "" (captured-warnings
                 #(config/validate-harness-names {(keyword subcommand) ["--x"]}
                                                 "config.yaml")))
          (str subcommand " should be a known harness name")))))

(deftest harness-args-accepts-vscode
  (testing "vscode has no descriptor but its harness_args are consumed, so it stays known"
    (is (= "" (captured-warnings
               #(config/validate-harness-names {:vscode ["--verbose"]} "config.yaml"))))))

(deftest harness-args-warns-about-unknown-harness-names
  (testing "a leftover gitleaks entry is an unknown harness name"
    (let [out (captured-warnings
               #(config/validate-harness-names {:gitleaks ["--redact"]} "config.yaml"))]
      (is (re-find #"Unknown harness names" out))
      (is (re-find #"gitleaks" out))))
  (testing "a name no harness answers to is still reported as unknown"
    (let [out (captured-warnings
               #(config/validate-harness-names {:openspec ["--x"]} "config.yaml"))]
      (is (re-find #"Unknown harness names" out)))))

(deftest harness-args-warns-for-a-name-no-harness-owns
  (testing "a genuine typo still warns"
    (is (re-find #"opnecode"
                 (captured-warnings
                  #(config/validate-harness-names {:opnecode ["--x"]} "config.yaml"))))))

(deftest merge-configs-resources-shallow-merge
  (testing "a project key overrides the global key; other global keys are kept"
    (is (= {:memory "16g" :cpus "4"}
           (:resources (config/merge-configs {:resources {:memory "8g" :cpus "4"}}
                                             {:resources {:memory "16g"}})))))
  (testing "global-only and project-only maps survive the merge"
    (is (= {:cpus "2"} (:resources (config/merge-configs {:resources {:cpus "2"}} {}))))
    (is (= {:cpus "2"} (:resources (config/merge-configs {} {:resources {:cpus "2"}})))))
  (testing "no resources on either side adds none"
    (is (not (contains? (config/merge-configs {:env {:A "1"}} {}) :resources)))))

(deftest validate-config-knows-resources
  (testing "resources is a known key"
    (is (= "" (captured-warnings
               #(config/validate-config {:resources {:memory "8g" :cpus "2"}} "/x")))))
  (testing "an unknown key under resources warns without exiting"
    (let [out (captured-warnings
               #(config/validate-config {:resources {:swap "1g"}} "/x"))]
      (is (re-find #"resources" out))
      (is (re-find #"swap" out)))))

(deftest load-config-resources-follow-extends
  (let [dir (fs/create-temp-dir)
        global (str (fs/path dir "global.yaml"))
        project (str (fs/path dir "project.yaml"))
        load (fn [project-yaml]
               (spit global "resources:\n  memory: 8g\n  cpus: 4\n")
               (spit project project-yaml)
               (with-redefs [config/global-config-path (constantly global)
                             config/project-config-path (constantly project)]
                 (:resources (config/load-config (str dir)))))]
    (try
      (testing "extends: global merges the project key over the global map"
        (is (= {:memory "16g" :cpus 4} (load "resources:\n  memory: 16g\n"))))
      (testing "extends: none drops the global map"
        (is (= {:memory "16g"} (load "extends: none\nresources:\n  memory: 16g\n"))))
      (finally
        (fs/delete-tree dir)))))


;; security_profile

(defn- exit-outcome
  "(resolve config), or {:error <stderr>} when it exits."
  [resolve config]
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (with-redefs [output/exit! (fn [_] (throw (ex-info "exit" {})))]
        (try
          (resolve config)
          (catch clojure.lang.ExceptionInfo _
            {:error (str err)}))))))

(def ^:private profile-outcome (partial exit-outcome config/resolve-security-profile))

(deftest security-profile-defaults-to-default
  (is (= :default (profile-outcome nil)))
  (is (= :default (profile-outcome {})))
  (is (= :default (profile-outcome {:security_profile "default"})))
  (is (= :strict (profile-outcome {:security_profile "strict"}))))

(deftest null-security-profile-means-default
  (is (= :default (profile-outcome {:security_profile nil}))))

(deftest unknown-security-profile-exits-naming-key-and-values
  (doseq [v ["paranoid" "" "Strict" true 1]]
    (let [{:keys [error]} (profile-outcome {:security_profile v})]
      (is (some? error) (pr-str v))
      (is (str/includes? (str error) "security_profile") (pr-str v))
      (is (str/includes? (str error) "default, strict") (pr-str v)))))

(deftest merge-configs-security-profile-stricter-wins
  (testing "a project cannot relax a global strict"
    (is (= "strict" (:security_profile (config/merge-configs {:security_profile "strict"}
                                                             {:security_profile "default"})))))
  (testing "a project can tighten a global default"
    (is (= "strict" (:security_profile (config/merge-configs {:security_profile "default"}
                                                             {:security_profile "strict"})))))
  (testing "one side alone applies"
    (is (= "strict" (:security_profile (config/merge-configs {:security_profile "strict"} {}))))
    (is (= "default" (:security_profile (config/merge-configs {} {:security_profile "default"})))))
  (testing "an unknown value survives the merge so the launch refuses it"
    (is (= "bogus" (:security_profile (config/merge-configs {:security_profile "strict"}
                                                            {:security_profile "bogus"}))))))

(deftest validate-config-knows-security-profile
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (config/validate-config {:security_profile "strict"} "/p/config.yaml"))
    (is (not (str/includes? (str err) "Unknown config keys")))))


(deftest playbooks-is-a-known-key
  (is (= "" (captured-warnings #(config/validate-config {:playbooks ["pb"]} "/x/config.yaml")))))

(deftest playbooks-lists-concatenate-global-then-project
  (is (= ["/g/one" "two"]
         (:playbooks (config/merge-configs {:playbooks ["/g/one"]} {:playbooks ["two"]}))))
  (is (= ["two"] (:playbooks (config/merge-configs {} {:playbooks ["two"]}))))
  (is (not (contains? (config/merge-configs {:env {:A "1"}} {}) :playbooks))))

(defn- with-configs
  "Write global and project config.yaml text (nil skips one) under temp HOME
   and project folders, then call (f project-dir home)."
  [global-yaml project-yaml f]
  (let [home (str (fs/create-temp-dir))
        project (str (fs/create-temp-dir))]
    (try
      (when global-yaml
        (fs/create-dirs (fs/path home ".aishell"))
        (spit (str (fs/path home ".aishell" "config.yaml")) global-yaml))
      (when project-yaml
        (fs/create-dirs (fs/path project ".aishell"))
        (spit (str (fs/path project ".aishell" "config.yaml")) project-yaml))
      (with-redefs [util/get-home (constantly home)]
        (f project home))
      (finally
        (fs/delete-tree home)
        (fs/delete-tree project)))))

(deftest global-playbook-folders-resolve-against-the-global-config-folder
  (with-configs "playbooks:\n  - mine\n  - /abs/pb\n  - ~/pb\n  - https://x/y.git#abc\n" nil
    (fn [project home]
      (is (= [(str (fs/path home ".aishell" "mine")) "/abs/pb" "~/pb" "https://x/y.git#abc"]
             (:playbooks (config/load-config project)))))))

(deftest extends-none-drops-global-playbooks
  (with-configs "playbooks:\n  - mine\n" "extends: none\nplaybooks:\n  - local\n"
    (fn [project _]
      (is (= ["local"] (:playbooks (config/load-config project))))))
  (with-configs "playbooks:\n  - mine\n" "playbooks:\n  - local\n"
    (fn [project home]
      (is (= [(str (fs/path home ".aishell" "mine")) "local"]
             (:playbooks (config/load-config project)))))))


(deftest playbooks-written-as-a-string-warns
  (is (str/includes? (captured-warnings #(config/validate-config {:playbooks "~/pb"} "/x/config.yaml"))
                     "playbooks in /x/config.yaml must be a list")))


;; subprocess_env_scrub

(def ^:private scrub-outcome (partial exit-outcome config/resolve-subprocess-env-scrub))

(deftest subprocess-env-scrub-is-off-unless-true
  (is (false? (scrub-outcome nil)))
  (is (false? (scrub-outcome {})))
  (is (false? (scrub-outcome {:subprocess_env_scrub nil})))
  (is (false? (scrub-outcome {:subprocess_env_scrub false})))
  (is (true? (scrub-outcome {:subprocess_env_scrub true}))))

(deftest non-boolean-subprocess-env-scrub-exits-naming-the-key
  (doseq [v ["true" "yes" "on" 1 []]]
    (let [{:keys [error]} (scrub-outcome {:subprocess_env_scrub v})]
      (is (some? error) (pr-str v))
      (is (str/includes? (str error) "subprocess_env_scrub") (pr-str v))
      (is (str/includes? (str error) "true, false") (pr-str v)))))

(deftest merge-configs-subprocess-env-scrub-on-when-either-side-is-on
  (let [merged (fn [g p] (:subprocess_env_scrub (config/merge-configs g p)))]
    (testing "a project false does not turn off a global true"
      (is (true? (merged {:subprocess_env_scrub true} {:subprocess_env_scrub false}))))
    (testing "a project can turn it on over a global false"
      (is (true? (merged {:subprocess_env_scrub false} {:subprocess_env_scrub true}))))
    (testing "one side alone applies"
      (is (true? (merged {:subprocess_env_scrub true} {})))
      (is (true? (merged {} {:subprocess_env_scrub true})))
      (is (false? (merged {:subprocess_env_scrub false} {}))))
    (testing "absent on both sides leaves the key out"
      (is (not (contains? (config/merge-configs {} {}) :subprocess_env_scrub))))
    (testing "a non-boolean value survives the merge so the launch refuses it"
      (is (= "yes" (merged {:subprocess_env_scrub true} {:subprocess_env_scrub "yes"})))
      (is (= "yes" (merged {:subprocess_env_scrub "yes"} {:subprocess_env_scrub false}))))))

(deftest validate-config-knows-subprocess-env-scrub
  (let [err (java.io.StringWriter.)]
    (binding [*err* err]
      (config/validate-config {:subprocess_env_scrub true} "/p/config.yaml"))
    (is (not (str/includes? (str err) "Unknown config keys")))))
