(ns aishell.config-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [clojure.string :as str]
            [aishell.config :as config]
            [aishell.docker.run :as docker-run]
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

(defn- with-layers
  "Write global, project and local config text (nil skips one) under temp HOME
   and a project whose config dir is `dir-name`, then call (f project-dir home)."
  [dir-name global-yaml project-yaml local-yaml f]
  (let [home (str (fs/create-temp-dir))
        project (str (fs/create-temp-dir))]
    (try
      (when global-yaml
        (fs/create-dirs (fs/path home ".aishell"))
        (spit (str (fs/path home ".aishell" "config.yaml")) global-yaml))
      (when (or project-yaml local-yaml)
        (fs/create-dirs (fs/path project dir-name)))
      (when project-yaml
        (spit (str (fs/path project dir-name "config.yaml")) project-yaml))
      (when local-yaml
        (spit (str (fs/path project dir-name "config.local.yaml")) local-yaml))
      (with-redefs [util/get-home (constantly home)]
        (f project home))
      (finally
        (fs/delete-tree home)
        (fs/delete-tree project)))))

(defn- with-configs
  "with-layers under .aishell with no Local config."
  [global-yaml project-yaml f]
  (with-layers ".aishell" global-yaml project-yaml nil f))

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


(deftest subprocess-env-scrub-is-an-unknown-key
  (is (str/includes? (captured-warnings #(config/validate-config {:subprocess_env_scrub true} "/p/config.yaml"))
                     "Unknown config keys in /p/config.yaml: subprocess_env_scrub")))


;; Local config

(defn- load-layered
  "[config warnings] from load-config over the three layers under .aishell."
  [global-yaml project-yaml local-yaml]
  (with-layers ".aishell" global-yaml project-yaml local-yaml
    (fn [project _]
      (let [cfg (atom nil)
            warnings (captured-warnings #(reset! cfg (config/load-config project)))]
        [@cfg warnings]))))

(deftest local-config-merges-over-global-and-project
  (let [[cfg] (load-layered "mounts: [/g]\nenv:\n  A: g\n  B: g\nharness_args:\n  claude: [--g]\n"
                            "mounts: [/p]\nenv:\n  B: p\npre_start: echo p\nharness_args:\n  claude: [--p]\n"
                            "mounts: [/l]\nenv:\n  B: l\npre_start: echo l\nharness_args:\n  claude: [--l]\nresources:\n  memory: 4g\n")]
    (is (= ["/g" "/p" "/l"] (:mounts cfg)))
    (is (= {:A "g" :B "l"} (:env cfg)))
    (is (= "echo l" (:pre_start cfg)))
    (is (= {:claude ["--g" "--p" "--l"]} (:harness_args cfg)))
    (is (= {:memory "4g"} (:resources cfg)))
    (is (= [:global :project :local] (config/config-layers cfg)))))

(deftest local-config-cannot-relax-the-security-profile
  (is (= "strict" (:security_profile (first (load-layered nil "security_profile: strict\n"
                                                          "security_profile: default\n")))))
  (is (= "strict" (:security_profile (first (load-layered "security_profile: strict\n" nil
                                                          "security_profile: default\n")))))
  (is (= "strict" (:security_profile (first (load-layered nil "security_profile: default\n"
                                                          "security_profile: strict\n"))))))

(deftest extends-in-a-local-config-warns-and-is-ignored
  (testing "the Global config still applies"
    (let [[cfg warnings] (load-layered "mounts: [/g]\n" "mounts: [/p]\n" "extends: none\nmounts: [/l]\n")]
      (is (= ["/g" "/p" "/l"] (:mounts cfg)))
      (is (not (contains? cfg :extends)))
      (is (str/includes? warnings "extends in "))
      (is (str/includes? warnings "config.local.yaml will be ignored"))))
  (testing "the Project config's extends: none still drops the Global config"
    (let [[cfg] (load-layered "mounts: [/g]\n" "extends: none\nmounts: [/p]\n" "extends: global\nmounts: [/l]\n")]
      (is (= ["/p" "/l"] (:mounts cfg)))
      (is (= [:project :local] (config/config-layers cfg))))))

(deftest local-config-applies-without-a-project-config
  (let [[cfg] (load-layered "mounts: [/g]\n" nil "mounts: [/l]\n")]
    (is (= ["/g" "/l"] (:mounts cfg)))
    (is (= [:global :local] (config/config-layers cfg))))
  (let [[cfg] (load-layered nil nil "mounts: [/l]\n")]
    (is (= ["/l"] (:mounts cfg)))
    (is (= [:local] (config/config-layers cfg)))))

(deftest global-only-keys-in-a-local-config-are-dropped-with-a-warning
  (let [[cfg warnings] (load-layered "pi_packages: [g]\n" nil
                                     "pi_packages: [l]\nupdate_check:\n  enabled: false\n")]
    (is (= ["g"] (:pi_packages cfg)))
    (is (not (contains? cfg :update_check)))
    (is (str/includes? warnings "pi_packages in "))
    (is (str/includes? warnings "update_check in "))))

(deftest local-config-relative-playbooks-stay-for-the-project-dir
  (let [[cfg] (load-layered nil nil "playbooks:\n  - mine\n")]
    (is (= ["mine"] (:playbooks cfg)))))

(deftest local-config-is-read-from-the-sandbox-alias
  (with-layers ".sandbox" nil "mounts: [/p]\n" "mounts: [/l]\n"
    (fn [project _]
      (is (= (str (fs/path project ".sandbox" "config.local.yaml"))
             (config/local-config-path project)))
      (is (= ["/p" "/l"] (:mounts (config/load-config project)))))))

(deftest layers-label-joins-the-applied-layers
  (is (= "global + project + local"
         (config/layers-label (first (load-layered "mounts: [/g]\n" "mounts: [/p]\n" "mounts: [/l]\n")))))
  (is (= "project + local"
         (config/layers-label (first (load-layered nil "mounts: [/p]\n" "mounts: [/l]\n"))))))

(defn- start-config-stderr
  "[config stderr] from load-start-config over the three layers under .aishell."
  [global-yaml project-yaml local-yaml]
  (with-layers ".aishell" global-yaml project-yaml local-yaml
    (fn [project _]
      (let [err (java.io.StringWriter.)
            cfg (binding [*err* err] (config/load-start-config project))]
        [cfg (str err) (config/local-config-path project)]))))

(deftest a-start-names-the-local-config-it-applies
  (let [[cfg stderr path] (start-config-stderr nil "mounts: [/p]\n" "mounts: [/l]\n")]
    (is (= ["/p" "/l"] (:mounts cfg)))
    (is (= (str "Applying local config: " path "\n") stderr))))

(deftest a-start-without-a-local-config-prints-nothing
  (let [[cfg stderr] (start-config-stderr "mounts: [/g]\n" "mounts: [/p]\n" nil)]
    (is (= ["/g" "/p"] (:mounts cfg)))
    (is (= "" stderr))))

(deftest a-start-in-json-mode-does-not-name-the-local-config
  (binding [output/*json-output* true]
    (let [[cfg stderr] (start-config-stderr nil nil "mounts: [/l]\n")]
      (is (= ["/l"] (:mounts cfg)))
      (is (= "" stderr)))))

(deftest config-layers-names-the-layers-without-a-local-config
  (is (= [:global :project] (config/config-layers (first (load-layered "mounts: [/g]\n" "mounts: [/p]\n" nil)))))
  (is (= [:global] (config/config-layers (first (load-layered "mounts: [/g]\n" nil nil)))))
  (is (nil? (first (load-layered nil nil nil)))))

(deftest privileged-in-a-local-config-is-a-refused-entry
  (let [[cfg] (load-layered nil "mounts: [/p]\n" "docker_args: [--privileged]\n")]
    (is (= [{:key "docker_args" :entry "--privileged"}]
           (map #(select-keys % [:key :entry]) (docker-run/refused-entries cfg))))))


;; A string mounts

(deftest a-string-mounts-loads-as-one-entry-in-every-layer
  (doseq [[label layers] [["global" ["mounts: /s\n" nil nil]]
                          ["project" [nil "mounts: /s\n" nil]]
                          ["local" [nil nil "mounts: /s\n"]]]]
    (testing label
      (is (= ["/s"] (:mounts (first (apply load-layered layers))))))))

(deftest a-string-mounts-gives-launch-mount-args-for-that-entry-only
  (let [dir (str (fs/create-temp-dir))]
    (try
      (let [[cfg] (load-layered nil (str "mounts: " dir "\n") nil)]
        (is (= ["-v" (str dir ":" dir)] (vec (#'docker-run/build-mount-args (:mounts cfg))))))
      (finally (fs/delete-tree dir)))))

(deftest a-string-mounts-merges-with-a-list-as-one-entry
  (is (= ["/g" "/p" "/l"] (:mounts (first (load-layered "mounts: [/g]\n" "mounts: /p\n" "mounts: [/l]\n"))))))

(deftest a-string-mounts-naming-docker-sock-is-a-refused-entry
  (doseq [project-yaml ["mounts: /var/run/docker.sock\n" "mounts: [/var/run/docker.sock]\n"]]
    (testing project-yaml
      (let [[cfg] (load-layered nil project-yaml nil)]
        (is (= [{:key "mounts" :entry "/var/run/docker.sock"}]
               (map #(select-keys % [:key :entry]) (docker-run/refused-entries cfg))))))))

(deftest a-blank-string-mounts-loads-as-no-mounts
  (is (nil? (:mounts (first (load-layered nil "mounts: \"  \"\npre_start: echo p\n" nil))))))


;; A string in any other list-valued key

(def ^:private string-list-keys
  "Keys whose string value loads as one entry: [key yaml-value entry]."
  [[:ports "8080:80" "8080:80"]
   [:claude_shared_paths "agents" "agents"]
   [:playbooks "/pb" "/pb"]])

(deftest a-string-list-key-loads-as-one-entry-in-every-layer
  (doseq [[k v entry] string-list-keys
          [label layers] [["global" [(str (name k) ": " v "\n") nil nil]]
                          ["project" [nil (str (name k) ": " v "\n") nil]]
                          ["local" [nil nil (str (name k) ": " v "\n")]]]]
    (testing (str k " " label)
      (is (= [entry] (get (first (apply load-layered layers)) k))))))

(deftest a-string-list-key-merges-with-a-list-as-one-entry
  (doseq [[k] string-list-keys]
    (testing k
      (is (= ["/g" "/p" "/l"]
             (get (first (load-layered (str (name k) ": [/g]\n")
                                       (str (name k) ": /p\n")
                                       (str (name k) ": [/l]\n")))
                  k))))))

(deftest a-string-harness-args-value-merges-as-one-entry
  (is (= {:claude ["--g" "--p" "--l"]}
         (:harness_args (first (load-layered "harness_args:\n  claude: [--g]\n"
                                             "harness_args:\n  claude: --p\n"
                                             "harness_args:\n  claude: [--l]\n"))))))

(deftest a-string-env-gives-one-env-arg-in-every-layer
  (doseq [[label layers] [["global" ["env: FOO=bar\n" nil nil]]
                          ["project" [nil "env: FOO=bar\n" nil]]
                          ["local" [nil nil "env: FOO=bar\n"]]]]
    (testing label
      (is (= ["-e" "FOO=bar"]
             (vec (#'docker-run/build-env-args (:env (first (apply load-layered layers)))))))))
  (testing "merged with another layer's list"
    (is (= {:BAZ "1" :FOO "bar"}
           (:env (first (load-layered "env: [BAZ=1]\n" "env: FOO=bar\n" nil)))))))

(deftest a-string-harness-args-value-loads-as-one-entry-in-every-layer
  (doseq [[label layers] [["global" ["harness_args:\n  claude: --model x\n" nil nil]]
                          ["project" [nil "harness_args:\n  claude: --model x\n" nil]]
                          ["local" [nil nil "harness_args:\n  claude: --model x\n"]]]]
    (testing label
      (is (= ["--model x"] (get-in (first (apply load-layered layers)) [:harness_args :claude]))))))

(deftest a-string-pi-packages-in-the-global-config-loads-as-one-entry
  (doseq [project-yaml [nil "mounts: [/p]\n"]]
    (testing (pr-str project-yaml)
      (let [[cfg warnings] (load-layered "pi_packages: npm:foo\n" project-yaml nil)]
        (is (= ["npm:foo"] (:pi_packages cfg)))
        (is (not (str/includes? warnings "must be a list")))))))

(deftest a-string-list-key-loads-without-a-must-be-a-list-warning
  (doseq [k [:playbooks :claude_shared_paths]]
    (testing k
      (let [[_ warnings] (load-layered nil (str (name k) ": /p\n") nil)]
        (is (not (str/includes? warnings "must be a list")))))))

(deftest a-blank-string-list-key-loads-as-no-value
  (doseq [[label yaml path] [["ports" "ports: \"  \"\n" [:ports]]
                             ["claude_shared_paths" "claude_shared_paths: \"\"\n" [:claude_shared_paths]]
                             ["playbooks" "playbooks: \" \"\n" [:playbooks]]
                             ["env" "env: \" \"\n" [:env]]
                             ["detection.allowlist" "detection:\n  allowlist: \" \"\n" [:detection :allowlist]]]]
    (testing label
      (let [[cfg warnings] (load-layered nil (str yaml "pre_start: echo p\n") nil)]
        (is (nil? (get-in cfg path)))
        (is (not (str/includes? warnings "must be a list"))))))
  (testing "pi_packages"
    (is (nil? (:pi_packages (first (load-layered "pi_packages: \"\"\npre_start: echo g\n" nil nil)))))))


;; A value that is neither a string nor a list in a list-valued key

(defn- load-refusal
  "The stderr of load-config over the three layers under .aishell when it
   exits, else nil. f receives the layer paths and returns [global project
   local] yaml."
  [f]
  (let [home (str (fs/create-temp-dir))
        project (str (fs/create-temp-dir))
        paths {:global (str (fs/path home ".aishell" "config.yaml"))
               :project (str (fs/path project ".aishell" "config.yaml"))
               :local (str (fs/path project ".aishell" "config.local.yaml"))}
        [g p l] (f paths)]
    (try
      (fs/create-dirs (fs/path home ".aishell"))
      (fs/create-dirs (fs/path project ".aishell"))
      (when g (spit (:global paths) g))
      (when p (spit (:project paths) p))
      (when l (spit (:local paths) l))
      (let [err (java.io.StringWriter.)]
        (binding [*err* err]
          (with-redefs [util/get-home (constantly home)
                        output/exit! (fn [_] (throw (ex-info "exit" {})))]
            (try
              (config/load-config project)
              nil
              (catch clojure.lang.ExceptionInfo _
                (str err))))))
      (finally
        (fs/delete-tree home)
        (fs/delete-tree project)))))

(def ^:private list-valued-keys
  "[label yaml-fn valid-list-yaml] for each list-valued key but env, where a
   map is also valid; yaml-fn writes
   the key with the given YAML value."
  (let [top (fn [k] (fn [v] (str (name k) ": " v "\n")))]
    [["mounts" (top :mounts) "[/x]"]
     ["ports" (top :ports) "[\"1:1\"]"]
     ["pi_packages" (top :pi_packages) "[npm:x]"]
     ["claude_shared_paths" (top :claude_shared_paths) "[x]"]
     ["playbooks" (top :playbooks) "[/x]"]
     ["docker_args" (top :docker_args) "[--init]"]
     ["detection.allowlist" (fn [v] (str "detection:\n  allowlist: " v "\n")) "[{path: x, reason: r}]"]
     ["harness_args.claude" (fn [v] (str "harness_args:\n  claude: " v "\n")) "[--x]"]]))

(def ^:private non-list-values
  "[yaml shown-as] for values that are neither a string nor a list."
  [["8080" "8080"] ["22:22" "1342"] ["1.5" "1.5"] ["true" "true"] ["{a: b}" "{a: b}"]])

(deftest a-non-list-value-in-a-list-valued-key-stops-the-load-in-every-layer
  (doseq [[label yaml-fn list-yaml] list-valued-keys
          [v shown] non-list-values
          [layer place] [[:global [:v nil nil]] [:project [nil :v nil]] [:local [nil nil :v]]
                         [:project [:list :v nil]] [:global [:v :list nil]] [:local [nil :list :v]]]]
    (testing (str label " " v " " layer " " place)
      (let [err (load-refusal
                 (fn [_] (mapv #(case % :v (yaml-fn v) :list (yaml-fn list-yaml) nil) place)))]
        (is (some? err))
        (is (str/includes? (str err) (str " " shown)))
        (is (str/includes? (str err) (str label " in ")))
        (is (not (str/includes? (str err) "Invalid YAML")))))))

(deftest a-non-list-value-error-names-the-key-the-file-and-the-value
  (let [expected (atom nil)
        err (load-refusal (fn [paths]
                            (reset! expected (str "ports in " (:project paths)
                                                  " must be a string or a list of strings, got 1342"))
                            [nil "ports: 22:22\n" nil]))]
    (is (str/includes? (str err) @expected))))

(deftest a-number-or-boolean-env-stops-the-load
  (doseq [[v shown] [["8080" "8080"] ["true" "true"] ["1.5" "1.5"]]
          place [[:v nil nil] [nil :v nil] [nil nil :v] [nil "env: [A=1]\n" :v]
                 ["env: [A=1]\n" :v nil] [:v "env: [A=1]\n" nil]]]
    (testing (str v " " place)
      (let [err (load-refusal (fn [_] (mapv #(if (= :v %) (str "env: " v "\n") %) place)))]
        (is (str/includes? (str err) "env in "))
        (is (not (str/includes? (str err) "Invalid YAML")))
        (is (str/includes? (str err) (str "got " shown)))))))

(deftest an-env-map-still-loads-and-merges
  (is (= {:A "1" :B "2"} (:env (first (load-layered "env:\n  A: \"1\"\n" nil "env:\n  B: \"2\"\n"))))))

(deftest an-integer-ports-value-error-says-to-quote-the-mapping
  (doseq [v ["22:22" "8080"]]
    (testing v
      (let [err (load-refusal (fn [_] [nil (str "ports: " v "\n") nil]))]
        (is (str/includes? (str err) "an unquoted 22:22 is read as the number 1342; quote the mapping: \"22:22\""))))))

(deftest only-an-integer-ports-value-gets-the-port-hint
  (is (not (str/includes? (str (load-refusal (fn [_] [nil "ports: true\n" nil]))) "unquoted")))
  (is (not (str/includes? (str (load-refusal (fn [_] [nil "mounts: 8080\n" nil]))) "unquoted"))))

(deftest a-string-list-or-null-still-loads-in-list-valued-keys
  (doseq [[label yaml-fn list-yaml] (conj list-valued-keys ["env" #(str "env: " % "\n") "[A=1]"])
          v ["/p" list-yaml "null"]
          :when (not (and (= label "detection.allowlist") (= v "/p")))]
    (testing (str label " " v)
      (is (nil? (load-refusal (fn [_] ["pre_start: echo g\n" (yaml-fn v) nil])))))))

(deftest docker-args-still-splits-a-string-on-whitespace
  (is (= ["--init" "--rm"] (:docker_args (first (load-layered nil "docker_args: \"--init --rm\"\n" nil))))))

(deftest a-numeric-harness-args-key-warns-and-its-bad-value-stops-the-load
  (let [[cfg warnings] (load-layered nil "harness_args:\n  1: [x]\n" nil)]
    (is (= ["x"] (get-in cfg [:harness_args 1])))
    (is (str/includes? warnings "Unknown harness names in "))
    (is (str/includes? warnings "harness_args: 1")))
  (is (str/includes? (str (load-refusal (fn [_] [nil "harness_args:\n  1: 5\n" nil])))
                     "harness_args.1 in ")))


;; A wrong-shaped value at any level stops the load

(def ^:private wrong-shapes
  "[yaml expected] for each wrong shape the load refuses; expected is the
   error after the file path."
  [["- a\n" " must be a map of settings, got [a]"]
   ["5\n" " must be a map of settings, got 5"]
   ["abc\n" " must be a map of settings, got abc"]
   ["extends: {a: b}\n" " must be global or none, got {a: b}"]
   ["harness_args: 5\n" " must be a map of Harness names to arguments, got 5"]
   ["harness_args: true\n" " must be a map of Harness names to arguments, got true"]
   ["detection: true\n" " must be a map, got true"]
   ["detection:\n  enabled: [a]\n" " must be true or false, got [a]"]
   ["detection:\n  enabled: {a: b}\n" " must be true or false, got {a: b}"]
   ["detection:\n  custom_patterns:\n    '*.k': true\n" " must be a severity string or a map, got true"]
   ["detection:\n  allowlist: [{path: true, reason: r}]\n" " must be a string, got true"]
   ["detection:\n  allowlist: [{path: {a: b}, reason: r}]\n" " must be a string, got {a: b}"]
   ["env:\n  FOO: [[a, b]]\n" " must be a string, number, boolean or null, got [[a, b]]"]
   ["env:\n  5: x\n" " must be a variable name, got 5"]
   ["env:\n  ON: x\n" " must be a variable name, got true (YAML reads an unquoted yes, no, on or off as true or false; quote it)"]
   ["env:\n  ~: x\n" " must be a variable name, got null"]
   ["mounts: [2024-01-01]\n" " must be a string, got '2024-01-01' (YAML reads an unquoted date as a timestamp; quote it)"]
   ["update_check:\n  enabled: [a]\n" " must be true or false, got [a]"]
   ["update_check:\n  enabled: {a: b}\n" " must be true or false, got {a: b}"]
   ["claude_isolation: true\n" " must be a string, got true"]
   ["claude_isolation: {a: b}\n" " must be a string, got {a: b}"]
   ["security_profile: true\n" " must be a string, got true"]
   ["security_profile: [a]\n" " must be a string, got [a]"]
   ["extends: 5\n" " must be global or none, got 5"]
   ["extends: nonee\n" " must be global or none, got nonee"]
   ["extends: [none]\n" " must be global or none, got [none]"]
   ["harness_args: abc\n" " must be a map of Harness names to arguments, got abc"]
   ["harness_args: [a]\n" " must be a map of Harness names to arguments, got [a]"]
   ["harness_args:\n  claude: [~]\n" " must be a string, got null"]
   ["harness_args:\n  claude: [{a: b}]\n" " must be a string, got {a: b}"]
   ["harness_args:\n  claude: [[a, b]]\n" " must be a string, got [a, b]"]
   ["detection: 5\n" " must be a map, got 5"]
   ["detection: [a]\n" " must be a map, got [a]"]
   ["detection:\n  enabled: \"off\"\n" " must be true or false, got 'off'"]
   ["detection:\n  enabled: 1\n" " must be true or false, got 1"]
   ["detection:\n  custom_patterns: [a]\n" " must be a map of glob to severity, got [a]"]
   ["detection:\n  custom_patterns: abc\n" " must be a map of glob to severity, got abc"]
   ["detection:\n  custom_patterns:\n    '*.k': 5\n" " must be a severity string or a map, got 5"]
   ["detection:\n  custom_patterns:\n    '*.k': ~\n" " must be a severity string or a map, got null"]
   ["detection:\n  custom_patterns:\n    '*.k': [high]\n" " must be a severity string or a map, got [high]"]
   ["detection:\n  custom_patterns:\n    '*.k': {severity: 5}\n" " must be a string, got 5"]
   ["detection:\n  allowlist: [abc]\n" " must be a map with path and reason, got abc"]
   ["detection:\n  allowlist: [~]\n" " must be a map with path and reason, got null"]
   ["detection:\n  allowlist: [[a]]\n" " must be a map with path and reason, got [a]"]
   ["detection:\n  allowlist: [{reason: r}]\n" " must be a map with path and reason, got {reason: r}"]
   ["detection:\n  allowlist: [{path: 5, reason: r}]\n" " must be a string, got 5"]
   ["detection:\n  allowlist: [{path: [a], reason: r}]\n" " must be a string, got [a]"]
   ["env: [~]\n" " must be a string, got null"]
   ["env: [{a: b}]\n" " must be a string, got {a: b}"]
   ["env: [[a, b]]\n" " must be a string, got [a, b]"]
   ["env:\n  FOO: [a]\n" " must be a string, number, boolean or null, got [a]"]
   ["env:\n  FOO: {a: b}\n" " must be a string, number, boolean or null, got {a: b}"]
   ["mounts: [~]\n" " must be a string, got null"]
   ["mounts: [{a: b}]\n" " must be a string, got {a: b}"]
   ["mounts: [[a, b]]\n" " must be a string, got [a, b]"]
   ["ports: [~]\n" " must be a string, got null"]
   ["ports: [{a: b}]\n" " must be a string, got {a: b}"]
   ["ports: [[a, b]]\n" " must be a string, got [a, b]"]
   ["docker_args: [~]\n" " must be a string, got null"]
   ["docker_args: [{a: b}]\n" " must be a string, got {a: b}"]
   ["docker_args: [[a, b]]\n" " must be a string, got [a, b]"]
   ["claude_shared_paths: [~]\n" " must be a non-empty string, got null"]
   ["claude_shared_paths: [\" \"]\n" " must be a non-empty string, got ' '"]
   ["claude_shared_paths: [{a: b}]\n" " must be a non-empty string, got {a: b}"]
   ["claude_shared_paths: [[a]]\n" " must be a non-empty string, got [a]"]
   ["pi_packages: [~]\n" " must be a non-empty string, got null"]
   ["pi_packages: [\"\"]\n" " must be a non-empty string, got ''"]
   ["pi_packages: [{a: b}]\n" " must be a non-empty string, got {a: b}"]
   ["pi_packages: [[a]]\n" " must be a non-empty string, got [a]"]
   ["pre_start: 5\n" " must be a string or a list of strings, got 5"]
   ["pre_start: true\n" " must be a string or a list of strings, got true"]
   ["pre_start: {a: b}\n" " must be a string or a list of strings, got {a: b}"]
   ["pre_start: [{a: b}]\n" " must be a string, got {a: b}"]
   ["pre_start: [[a, b]]\n" " must be a string, got [a, b]"]
   ["resources: 5\n" " must be a map, got 5"]
   ["resources: [a]\n" " must be a map, got [a]"]
   ["resources:\n  memory: true\n" " must be a string or an integer, got true"]
   ["resources:\n  memory: 1.5\n" " must be a string or an integer, got 1.5"]
   ["resources:\n  cpus: [a]\n" " must be a string or a number, got [a]"]
   ["resources:\n  cpus: true\n" " must be a string or a number, got true"]
   ["claude_isolation: 5\n" " must be a string, got 5"]
   ["claude_isolation: [project]\n" " must be a string, got [project]"]
   ["security_profile: 5\n" " must be a string, got 5"]
   ["security_profile: {a: b}\n" " must be a string, got {a: b}"]
   ["update_check: abc\n" " must be true, false or a map, got abc"]
   ["update_check: 5\n" " must be true, false or a map, got 5"]
   ["update_check: [a]\n" " must be true, false or a map, got [a]"]
   ["update_check:\n  enabled: abc\n" " must be true or false, got abc"]
   ["update_check:\n  interval_days: abc\n" " must be a number, got abc"]
   ["update_check:\n  interval_days: true\n" " must be a number, got true"]])

(deftest a-wrong-shaped-value-stops-the-load-in-every-layer
  (doseq [[yaml expected] wrong-shapes
          [layer place] [[:global [:v nil nil]] [:project [nil :v nil]] [:local [nil nil :v]]]]
    (testing (str (pr-str yaml) " " layer)
      (let [file (atom nil)
            err (str (load-refusal (fn [paths]
                                     (reset! file (get paths layer))
                                     (mapv #(when (= :v %) yaml) place))))]
        (is (str/includes? err (str @file expected)) err)
        (is (not (str/includes? err "Invalid YAML")))
        (is (not (str/includes? err "#ordered")))))))

(deftest a-wrong-shaped-error-names-the-key-path
  (doseq [[yaml label] [["detection:\n  custom_patterns:\n    '*.k': {severity: 5}\n" "detection.custom_patterns.'*.k'.severity in "]
                        ["env:\n  5: x\n" "env key in "]
                        ["harness_args:\n  'claude entry': [~]\n" "harness_args.claude entry entry in "]
                        ["detection:\n  allowlist: [{path: 5, reason: r}]\n" "path of a detection.allowlist entry in "]
                        ["env:\n  FOO: [a]\n" "env.FOO in "]
                        ["harness_args:\n  claude: [~]\n" "harness_args.claude entry in "]
                        ["mounts: [~]\n" "mounts entry in "]
                        ["update_check:\n  interval_days: abc\n" "update_check.interval_days in "]]]
    (testing label
      (is (str/includes? (str (load-refusal (fn [_] [nil yaml nil]))) label)))))

(deftest every-wrong-shaped-value-in-a-file-is-reported-in-one-error
  (let [err (str (load-refusal (fn [_] [nil "mounts: [~]\nresources: 5\n" nil])))]
    (is (str/includes? err "mounts entry in "))
    (is (str/includes? err "resources in "))))

(deftest a-wrong-shaped-value-in-the-global-config-stops-load-yaml-config
  (with-configs "resources: 5\n" nil
    (fn [_ home]
      (let [path (str (fs/path home ".aishell" "config.yaml"))
            {:keys [error]} (exit-outcome config/load-yaml-config path)]
        (is (str/includes? (str error) (str "resources in " path " must be a map, got 5")))))))

(deftest a-number-entry-or-env-value-still-loads
  (let [[cfg] (load-layered nil "docker_args: [--cpus, 2]\nenv: {N: 5}\npre_start: [echo, 5]\n" nil)]
    (is (= ["--cpus" 2] (:docker_args cfg)))
    (is (= ["-e" "N=5"] (vec (#'docker-run/build-env-args (:env cfg)))))
    (is (= "echo && 5" (:pre_start cfg)))))

(deftest an-empty-comment-only-or-null-file-loads-as-no-settings
  (doseq [yaml ["" "# nothing\n" "~\n"]]
    (testing (pr-str yaml)
      (is (nil? (load-refusal (fn [_] [nil yaml nil]))))
      (is (= ["/g"] (:mounts (first (load-layered "mounts: [/g]\n" yaml nil))))))))

(deftest an-unknown-key-warns-at-every-level
  (doseq [[yaml warning] [["foo: 1\n" "Unknown config keys in "]
                          ["5: x\n" "Unknown config keys in "]
                          ["resources:\n  swap: 1g\n" "Unknown resources keys in "]
                          ["detection:\n  enable: false\n" "Unknown detection keys in "]
                          ["detection:\n  enabld: ~\n" "Unknown detection keys in "]
                          ["detection:\n  allowlist: [{path: a, reason: r, note: n}]\n" "Unknown detection.allowlist entry keys in "]
                          ["detection:\n  custom_patterns:\n    '*.k': {severity: high, sev: low}\n" "Unknown detection.custom_patterns.'*.k' keys in "]]]
    (testing yaml
      (let [[_ warnings] (load-layered nil yaml nil)]
        (is (str/includes? warnings warning) warnings))))
  (testing "update_check, in the Global config"
    (let [[cfg warnings] (load-layered "update_check:\n  enabeld: false\n" nil nil)]
      (is (some? cfg))
      (is (str/includes? warnings "Unknown update_check keys in ")))))

(deftest a-non-string-top-level-key-warns-as-yaml
  (let [[cfg warnings] (load-layered nil "5: x\nmounts: [/p]\n" nil)]
    (is (= ["/p"] (:mounts cfg)))
    (is (str/includes? warnings "config.yaml: 5\n"))))

(deftest an-unknown-severity-string-warns-in-either-form
  (doseq [yaml ["detection:\n  custom_patterns:\n    '*.k': hihg\n"
                "detection:\n  custom_patterns:\n    '*.k': {severity: hihg}\n"]]
    (testing yaml
      (let [[cfg warnings] (load-layered nil yaml nil)]
        (is (some? cfg))
        (is (str/includes? warnings "Invalid severity in "))
        (is (str/includes? warnings "custom pattern '*.k': hihg"))))))

(deftest a-null-claude-isolation-loads-without-a-warning
  (let [[cfg warnings] (load-layered nil "claude_isolation: ~\n" nil)]
    (is (= :shared (config/resolve-claude-isolation cfg)))
    (is (= "" warnings))))

(deftest update-check-true-loads
  (is (nil? (load-refusal (fn [_] ["update_check: true\n" nil nil])))))

(deftest any-number-of-interval-days-loads
  (doseq [v ["0" "0.5" "-1" "7"]]
    (testing v
      (is (nil? (load-refusal (fn [_] [(str "update_check:\n  interval_days: " v "\n") nil nil])))))))

(deftest extends-none-does-not-load-the-global-config
  (doseq [global ["resources: 5\n" "mounts: [unclosed\n"]]
    (testing (pr-str global)
      (is (nil? (load-refusal (fn [_] [global "extends: none\n" nil]))))
      (let [[cfg] (load-layered global "extends: none\nmounts: [/p]\n" nil)]
        (is (= ["/p"] (:mounts cfg)))
        (is (= [:project] (config/config-layers cfg)))))))

(deftest a-null-detection-enabled-leaves-detection-on
  (is (not (contains? (:detection (first (load-layered nil "detection:\n  enabled: ~\n" nil))) :enabled))))

(deftest a-yaml-value-prints-as-flow-yaml
  (is (= "{a: b}" (#'config/yaml-value (array-map :a "b"))))
  (is (= "[[a, b]]" (#'config/yaml-value [["a" "b"]])))
  (is (= "5" (#'config/yaml-value 5)))
  (is (= "abc" (#'config/yaml-value "abc")))
  (is (= "null" (#'config/yaml-value nil)))
  (is (= "\"a\\nb\"" (#'config/yaml-value "a\nb")))
  (testing "a long or deep value is cut"
    (is (= "[0, 1, 2, 3, 4, 5, 6, 7, 8, 9, '...']" (#'config/yaml-value (range 100))))
    (is (= "[[['...']]]" (#'config/yaml-value [[[[["x"]]]]])))
    (is (= 203 (count (#'config/yaml-value (apply str (repeat 500 "x"))))))))

(deftest a-yaml-alias-bomb-is-refused-quickly
  (let [levels (for [i (range 1 12)]
                 (str "x" i ": &a" i " [" (str/join ", " (repeat 4 (str "*a" (dec i)))) "]\n"))
        yaml (str "x0: &a0 [x, x, x, x]\n" (str/join levels) "mounts: [*a11]\n")
        start (System/currentTimeMillis)
        err (str (load-refusal (fn [_] [nil yaml nil])))]
    (is (str/includes? err "mounts entry in "))
    (is (< (count err) 2000))
    (is (< (- (System/currentTimeMillis) start) 10000))))

(deftest a-number-entry-in-claude-shared-paths-or-pi-packages-loads-as-a-string
  (let [[cfg] (load-layered "pi_packages: [5]\n" "claude_shared_paths: [5, true]\n" nil)]
    (is (= ["5"] (:pi_packages cfg)))
    (is (= ["5" "true"] (:claude_shared_paths cfg)))))

(deftest a-number-reason-loads
  (is (nil? (load-refusal (fn [_] [nil "detection:\n  allowlist: [{path: a, reason: 5}]\n  custom_patterns:\n    '*.k': {severity: high, reason: 5}\n" nil])))))

(deftest a-string-detection-allowlist-stops-the-load-in-every-layer
  (doseq [place [["detection:\n  allowlist: secret.env\n" nil nil]
                 [nil "detection:\n  allowlist: secret.env\n" nil]
                 [nil nil "detection:\n  allowlist: secret.env\n"]]]
    (testing (pr-str place)
      (is (str/includes? (str (load-refusal (fn [_] place)))
                         "must be a map with path and reason, got secret.env")))))
