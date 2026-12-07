(ns aishell.cli-test
  (:require [clojure.test :refer [deftest is testing]]
            [babashka.fs :as fs]
            [aishell.attach :as attach]
            [clojure.set :as set]
            [clojure.string :as str]
            [aishell.docker :as docker]
            [aishell.docker.base :as base]
            [aishell.docker.bootstrap :as bootstrap]
            [aishell.docker.naming :as naming]
            [aishell.docker.volume :as vol]
            [aishell.harness :as harness]
            [aishell.output :as output]
            [aishell.playbook :as playbook]
            [aishell.config :as config]
            [aishell.util :as util]
            [aishell.run :as run]
            [aishell.state :as state]
            [aishell.update-check :as update-check]
            [aishell.vscode :as vscode]
            [aishell.cli :as cli]))

(deftest resolve-setup-state-plain-setup-is-declarative
  (testing "plain setup does not inherit omitted flags from saved state"
    (is (= {:reuse-config? false
            :state-map {:with-claude true
                        :with-opencode false
                        :with-codex false
                        :with-copilot false
                        :with-gemini false
                        :with-pi false
                        :with-omp false
                        :unisoma false
                        :with-vscode false
                        :claude-version "2.0.22"
                        :opencode-version nil
                        :codex-version nil
                        :copilot-version nil
                        :gemini-version nil
                        :pi-version nil
                        :omp-version nil}}
           (cli/resolve-setup-state {:with-claude "2.0.22"}
                                    {:with-opencode true
                                     :opencode-version "1.2.3"
                                     :with-gitleaks true
                                     :unisoma true})))))

(deftest resolve-setup-state-reuse-config-merges-and-overrides
  (testing "reuse mode inherits omitted options and bare flags reset versions to latest"
    (is (= {:with-claude true
            :with-opencode true
            :with-codex false
            :with-copilot true
            :with-gemini false
            :with-pi true
            :with-omp true
            :unisoma true
            :with-vscode false
            :claude-version "2.0.22"
            :opencode-version nil
            :codex-version nil
            :copilot-version "0.0.339"
            :gemini-version nil
            :pi-version "1.0.0"
            :omp-version "18.12.1"}
           (:state-map (cli/resolve-setup-state {:reuse-config true
                                                 :with-opencode true
                                                 :with-pi "1.0.0"}
                                                {:with-claude true
                                                 :claude-version "2.0.22"
                                                 :with-opencode true
                                                 :opencode-version "0.9.0"
                                                 :with-gitleaks true
                                                 :with-copilot true
                                                 :copilot-version "0.0.339"
                                                 :with-omp true
                                                 :omp-version "18.12.1"
                                                 :unisoma true}))))))

(deftest resolve-setup-state-drops-removed-openspec-keys
  (testing "reuse mode ignores OpenSpec left over in a saved setup"
    (let [state-map (:state-map (cli/resolve-setup-state
                                 {:reuse-config true}
                                 {:with-claude true
                                  :claude-version "2.0.22"
                                  :with-openspec true
                                  :openspec-version "1.2.3"}))]
      (is (not (contains? state-map :with-openspec)))
      (is (not (contains? state-map :openspec-version)))
      (is (true? (:with-claude state-map))))))

(deftest resolve-setup-state-reuse-config-requires-saved-setup
  (testing "reuse mode fails clearly when no saved setup exists"
    (is (= {:reuse-config? true
            :error "--reuse-config requires an existing saved setup. Run plain 'aishell setup --with-...' to write a new configuration."}
           (cli/resolve-setup-state {:reuse-config true} nil)))))

(deftest setup-validation-error-validates-merged-effective-config
  (testing "inherited OpenCode satisfies --unisoma in reuse mode"
    (is (nil? (cli/setup-validation-error
               (cli/resolve-setup-state {:reuse-config true :unisoma true}
                                        {:with-opencode true
                                         :opencode-version "1.2.3"})))))
  (testing "invalid saved config includes a recovery hint"
    (is (= "Saved setup config is invalid: --unisoma requires --with-opencode.\nRun plain 'aishell setup --with-...' to write a new configuration."
           (cli/setup-validation-error
            {:reuse-config? true
             :state-map {:with-opencode false
                         :unisoma true}})))))

(deftest normalize-config-dir-name-accepts-valid
  (testing "literal names, with or without leading dot"
    (is (= ".aishell" (cli/normalize-config-dir-name ".aishell")))
    (is (= ".sandbox" (cli/normalize-config-dir-name ".sandbox")))
    (is (= ".aishell" (cli/normalize-config-dir-name "aishell")))
    (is (= ".sandbox" (cli/normalize-config-dir-name "sandbox")))))

(deftest normalize-config-dir-name-rejects-invalid
  (testing "anything else is nil"
    (is (nil? (cli/normalize-config-dir-name ".secrets")))
    (is (nil? (cli/normalize-config-dir-name "foo")))
    (is (nil? (cli/normalize-config-dir-name "")))
    (is (nil? (cli/normalize-config-dir-name nil)))))

(deftest scaffold-config-dir-creates-sandbox
  (testing "scaffolds .sandbox/config.yaml into an empty project"
    (let [dir (str (fs/create-temp-dir {:prefix "aishell-scaffold-test"}))]
      (try
        (cli/scaffold-config-dir! ".sandbox" dir)
        (is (fs/exists? (fs/path dir ".sandbox" "config.yaml")))
        (finally
          (fs/delete-tree dir))))))

(deftest format-ps-data-empty
  (testing "no containers yields an empty vector"
    (is (= [] (cli/format-ps-data [])))))

(deftest classify-json-command-supported
  (testing "wired-today subcommands and --version are :supported"
    (is (= :supported (cli/classify-json-command ["ps"])))
    (is (= :supported (cli/classify-json-command ["--version"])))
    (is (= :supported (cli/classify-json-command ["-v"])))))

(deftest classify-json-command-unsupported
  (testing "known subcommands without a wired JSON path are :unsupported"
    (is (= :unsupported (cli/classify-json-command ["setup"])))
    (is (= :unsupported (cli/classify-json-command ["update"])))
    (is (= :unsupported (cli/classify-json-command ["exec" "ls"])))
    (is (= :unsupported (cli/classify-json-command ["attach" "claude"])))
    (is (= :unsupported (cli/classify-json-command ["a" "claude"])))
    (is (= :unsupported (cli/classify-json-command ["claude"])))
    (is (= :unsupported (cli/classify-json-command ["opencode"])))
    (is (= :unsupported (cli/classify-json-command ["codex"])))
    (is (= :unsupported (cli/classify-json-command ["copilot"])))
    (is (= :unsupported (cli/classify-json-command ["gemini"])))
    (is (= :unsupported (cli/classify-json-command ["pi"])))
    (is (= :unsupported (cli/classify-json-command ["vscode"])))
    (is (= :unsupported (cli/classify-json-command ["upgrade"]))))
  (testing "gitleaks is no longer a subcommand"
    (is (= :unknown (cli/classify-json-command ["gitleaks"]))))
  (testing "Group-A-eventually subcommands without a wired JSON path are :unsupported"
    (is (= :unsupported (cli/classify-json-command ["volumes"])))
    (is (= :unsupported (cli/classify-json-command ["volumes" "list"])))
    (is (= :unsupported (cli/classify-json-command ["info"])))
    (is (= :unsupported (cli/classify-json-command ["check"]))))
  (testing "no subcommand (bare --json) is :unsupported"
    (is (= :unsupported (cli/classify-json-command [])))))

(deftest classify-json-command-unknown
  (testing "unknown command beats unsupported_json"
    (is (= :unknown (cli/classify-json-command ["foobar"])))
    (is (= :unknown (cli/classify-json-command ["nope" "extra" "args"])))))

(deftest classify-json-command-help
  (testing "--help wins over --json regardless of position or subcommand"
    (is (= :help (cli/classify-json-command ["--help"])))
    (is (= :help (cli/classify-json-command ["-h"])))
    (is (= :help (cli/classify-json-command ["ps" "--help"])))
    (is (= :help (cli/classify-json-command ["setup" "-h"])))
    (is (= :help (cli/classify-json-command ["foobar" "--help"])))))

(deftest format-ps-data-extracts-short-name-and-keys
  (testing "each container produces {:name :fullName :status :created :bootstrap :ready}"
    (is (= [{:name "claude"
             :fullName "aishell-a1b2c3d4-claude"
             :status "Up 3 minutes"
             :created "2026-05-07 14:00:00 +0000 UTC"
             :bootstrap :ready
             :ready true}
            {:name "shell"
             :fullName "aishell-a1b2c3d4-shell"
             :status "Exited (0) 2 hours ago"
             :created "2026-05-07 12:00:00 +0000 UTC"
             :bootstrap :none
             :ready false}
            {:name "boot"
             :fullName "aishell-a1b2c3d4-boot"
             :status "Up 5 seconds"
             :created "2026-05-07 14:05:00 +0000 UTC"
             :bootstrap :pending
             :ready false}
            {:name "broken"
             :fullName "aishell-a1b2c3d4-broken"
             :status "Up 1 minute"
             :created "2026-05-07 14:04:00 +0000 UTC"
             :bootstrap :failed
             :ready false}
            {:name "bare"
             :fullName "aishell-a1b2c3d4-bare"
             :status "Up 2 minutes"
             :created "2026-05-07 14:03:00 +0000 UTC"
             :bootstrap :none
             :ready true}]
           (cli/format-ps-data
            [{:name "aishell-a1b2c3d4-claude"
              :status "Up 3 minutes"
              :created "2026-05-07 14:00:00 +0000 UTC"
              :bootstrap :ready}
             {:name "aishell-a1b2c3d4-shell"
              :status "Exited (0) 2 hours ago"
              :created "2026-05-07 12:00:00 +0000 UTC"
              :bootstrap :none}
             {:name "aishell-a1b2c3d4-boot"
              :status "Up 5 seconds"
              :created "2026-05-07 14:05:00 +0000 UTC"
              :bootstrap :pending}
             {:name "aishell-a1b2c3d4-broken"
              :status "Up 1 minute"
              :created "2026-05-07 14:04:00 +0000 UTC"
              :bootstrap :failed}
             {:name "aishell-a1b2c3d4-bare"
              :status "Up 2 minutes"
              :created "2026-05-07 14:03:00 +0000 UTC"
              :bootstrap :none}])))))

;; --- command surface --------------------------------------------------------

(deftest every-harness-is-a-recognised-subcommand
  (testing "each registry harness dispatches as its own subcommand"
    (is (= (set (harness/subcommands))
           (set/intersection cli/known-subcommands (set (harness/subcommands))))))
  (testing "recognised subcommands and the suggestion vocabulary are one surface"
    (is (= output/known-commands cli/known-subcommands))))

(deftest every-harness-passes-its-argv-through
  (testing "pass-through is exactly the harness subcommands"
    (is (= (set (harness/subcommands)) cli/pass-through-harnesses))))

;; --- setup flags and labels -------------------------------------------------

(deftest setup-spec-carries-one-flag-per-harness
  (testing "every harness has a --with-<id> flag"
    (is (= #{:with-claude :with-opencode :with-codex :with-copilot
             :with-gemini :with-pi :with-omp}
           (set/intersection (set (keys cli/setup-spec))
                             (set (map :state-key harness/registry))))))
  (testing "each flag takes an optional =VERSION and so is not coerced"
    (is (= {:desc "Include Claude Code (optional: =VERSION)"}
           (:with-claude cli/setup-spec)))
    (is (= {:desc "Include Pi coding agent (optional: =VERSION)"}
           (:with-pi cli/setup-spec)))
    (is (= {:desc "Include Codex CLI (optional: =VERSION)"}
           (:with-codex cli/setup-spec))))
  (testing "Copilot supports an optional npm version or distribution tag"
    (is (= {:desc "Include GitHub Copilot CLI (optional: =VERSION)"}
           (:with-copilot cli/setup-spec))))
  (testing "omp takes an optional release version"
    (is (= {:desc "Include oh-my-pi (omp) (optional: =VERSION)"}
           (:with-omp cli/setup-spec))))
  (testing "Gitleaks has no setup flag"
    (is (not (contains? cli/setup-spec :with-gitleaks))))
  (testing "non-harness options are untouched"
    (is (= {:coerce :boolean :desc "Force rebuild (bypass Docker cache)"}
           (:force cli/setup-spec)))))

(deftest setup-help-lists-harness-flags-in-registry-order
  (testing "harness flags come first, in display order, then the rest"
    (let [out (with-out-str (cli/print-setup-help))
          index (fn [flag] (str/index-of out (str "--" flag)))]
      (is (apply < (map index ["with-claude" "with-opencode" "with-codex" "with-copilot"
                               "with-gemini" "with-pi" "with-omp"
                               "unisoma" "dir"]))))))

(deftest update-help-says-when-the-foundation-image-is-rebuilt
  (let [out (with-out-str (cli/print-update-help))]
    (is (not (str/includes? out "NOT rebuilt unless --force")))
    (is (str/includes? out "Rebuilds the Foundation image when it is missing or stale"))
    (is (= "Force-rebuild the Foundation image, and the Base image when ~/.aishell/Dockerfile exists"
           (get-in cli/update-spec [:force :desc])))))

(deftest update-help-says-the-harness-volume-is-recreated-only-with-a-harness
  (let [out (with-out-str (cli/print-update-help))]
    (is (not (str/includes? out "for a clean slate")))
    (is (str/includes? out "With a harness enabled, deletes and recreates the harness volume"))))

(deftest help-names-images-by-their-glossary-terms
  (testing "setup help says setup builds the Foundation and Base images"
    (let [out (with-out-str (cli/print-setup-help))]
      (is (not (str/includes? out "base image")))
      (is (str/includes? out "Set up the Foundation and Base images"))))
  (testing "update help names the Base image without 'custom'"
    (let [out (with-out-str (cli/print-update-help))]
      (is (not (re-find #"(?i)custom base" out))))))

(deftest prune-resets-an-orphaned-base-image-in-glossary-terms
  (with-redefs [state/read-state (constantly {})
                vol/list-harness-volumes (constantly [])
                docker/image-exists? (constantly true)
                docker/get-image-label (constantly "abc")
                base/base-dockerfile-exists? (constantly false)
                base/tag-foundation-as-base (fn [& _])]
    (let [out (with-out-str (cli/handle-volumes-prune {}))]
      (is (not (re-find #"custom base image|foundation alias" out)))
      (is (str/includes? out "Base image built from a removed ~/.aishell/Dockerfile found"))
      (is (str/includes? out "Base image reset to an alias of the Foundation image.")))))

(defn- volumes-out
  "Output of `f` with one VSCode server volume and no harness volume, under
   setup `state`, with every removal recorded in `removed`."
  [state removed f]
  (with-redefs [state/read-state (constantly state)
                vol/list-harness-volumes (constantly [])
                vol/volume-exists? (fn [n] (= n vol/vscode-server-volume))
                vol/get-volume-size (constantly "12MB")
                vol/volume-in-use? (constantly false)
                vol/remove-volume (fn [n] (swap! removed conj n) {:removed? true})
                docker/image-exists? (constantly false)]
    (with-out-str (f))))

(deftest volumes-list-shows-the-vscode-server-volume
  (testing "active while VSCode is enabled"
    (let [out (volumes-out {:with-vscode true} (atom []) cli/handle-volumes-list)]
      (is (re-find #"aishell-vscode-server\s*\|\s*active" out))))
  (testing "unused once VSCode is disabled"
    (let [out (volumes-out {} (atom []) cli/handle-volumes-list)]
      (is (re-find #"aishell-vscode-server\s*\|\s*unused" out)))))

(deftest volumes-prune-removes-the-vscode-server-volume-only-when-disabled
  (testing "kept while VSCode is enabled"
    (let [removed (atom [])]
      (volumes-out {:with-vscode true} removed #(cli/handle-volumes-prune {:yes true}))
      (is (= [] @removed))))
  (testing "removed once VSCode is disabled"
    (let [removed (atom [])]
      (volumes-out {} removed #(cli/handle-volumes-prune {:yes true}))
      (is (= [vol/vscode-server-volume] @removed)))))

(deftest setup-validation-uses-the-canonical-label
  (testing "a bad version names the harness by its canonical label"
    (is (str/starts-with? (cli/setup-validation-error
                           {:reuse-config? false
                            :state-map {:with-codex true :codex-version "1.2"}})
                          "Invalid Codex CLI version format"))
    (is (str/starts-with? (cli/setup-validation-error
                           {:reuse-config? false
                            :state-map {:with-pi true :pi-version "1.2"}})
                          "Invalid Pi coding agent version format"))
    (is (str/starts-with? (cli/setup-validation-error
                           {:reuse-config? false
                            :state-map {:with-gemini true :gemini-version "1.2"}})
                          "Invalid Gemini CLI version format"))))

(deftest vscode-setup-option-is-a-plain-boolean
  (testing "--with-vscode enables VSCode"
    (is (true? (:with-vscode (:state-map (cli/resolve-setup-state {:with-vscode true} nil))))))
  (testing "plain setup without the flag turns it off"
    (is (false? (:with-vscode (:state-map (cli/resolve-setup-state {:with-claude true}
                                                                   {:with-vscode true}))))))
  (testing "--reuse-config keeps a saved VSCode option"
    (is (true? (:with-vscode (:state-map (cli/resolve-setup-state {:reuse-config true}
                                                                  {:with-vscode true}))))))
  (testing "a value is refused"
    (doseq [v ["1.2" 1.2 "latest" false]]
      (is (= "--with-vscode takes no value"
             (:error (cli/resolve-setup-state {:with-vscode v} nil)))
          (pr-str v))))
  (testing "the summary names it"
    (is (some #{"  VSCode: enabled"}
              (cli/setup-summary-lines (assoc cli/empty-setup-state :with-vscode true))))))

(deftest empty-setup-state-covers-every-harness-key
  (testing "a boolean and a version per harness, plus unisoma and vscode"
    (is (= {:with-claude false :with-opencode false :with-codex false
            :with-copilot false :with-gemini false :with-pi false :with-omp false
            :unisoma false :with-vscode false
            :claude-version nil :opencode-version nil :codex-version nil
            :copilot-version nil :gemini-version nil :pi-version nil :omp-version nil}
           cli/empty-setup-state))))

(deftest copilot-setup-requires-semver
  (testing "a Copilot npm distribution tag is rejected like any other harness"
    (is (str/starts-with? (cli/setup-validation-error
                           (cli/resolve-setup-state {:with-copilot "prerelease"} nil))
                          "Invalid GitHub Copilot CLI version format")))
  (testing "unsafe tag characters remain rejected"
    (is (str/includes? (cli/setup-validation-error
                        (cli/resolve-setup-state {:with-copilot "next;rm"} nil))
                       "shell metacharacters"))))

(deftest omp-setup-takes-a-bare-flag-or-a-release-version
  (testing "--with-omp installs the latest release"
    (is (= (assoc cli/empty-setup-state :with-omp true)
           (cli/explicit-setup-state {:with-omp true}))))
  (testing "--with-omp=18.12.1 pins that release and passes validation"
    (let [resolved (cli/resolve-setup-state {:with-omp "18.12.1"} nil)]
      (is (= (assoc cli/empty-setup-state :with-omp true :omp-version "18.12.1")
             (:state-map resolved)))
      (is (nil? (cli/setup-validation-error resolved))))))

(deftest explicit-setup-state-reads-every-harness-flag
  (testing "flags with versions and bare flags"
    (is (= (assoc cli/empty-setup-state
                  :with-pi true :pi-version "1.2.3"
                  :with-gemini true)
           (cli/explicit-setup-state {:with-pi "1.2.3"
                                      :with-gemini true})))))

(deftest reused-setup-summary-uses-canonical-labels
  (testing "each enabled harness prints its canonical label and version"
    (let [out (with-out-str
                (cli/print-effective-reused-setup
                 (assoc cli/empty-setup-state
                        :with-codex true :codex-version "1.2.3"
                        :with-pi true
                        :unisoma true)))]
      (is (str/includes? out "  Codex CLI: 1.2.3"))
      (is (str/includes? out "  Pi coding agent: latest"))
      (is (str/includes? out "  UniSoma: enabled"))))
  (testing "an empty configuration says so"
    (is (str/includes? (with-out-str (cli/print-effective-reused-setup cli/empty-setup-state))
                       "No harnesses or optional tools enabled"))))

(deftest enabled-harness-list-names-enabled-harnesses
  (testing "enabled harnesses are listed by subcommand"
    (is (= "claude,pi"
           (cli/enabled-harness-list (assoc cli/empty-setup-state
                                            :with-claude true
                                            :with-pi true))))))

(deftest help-lists-every-harness-command-with-its-label
  (testing "with no saved state every harness is listed, for discoverability"
    (let [out (with-redefs [state/read-state (fn [] nil)]
                (binding [output/CYAN "" output/NC "" output/BOLD ""]
                  (with-out-str (cli/print-help))))]
      (is (str/includes? out "claude     Run Claude Code"))
      (is (str/includes? out "opencode   Run OpenCode"))
      (is (str/includes? out "codex      Run Codex CLI"))
      (is (str/includes? out "copilot    Run GitHub Copilot CLI"))
      (is (str/includes? out "gemini     Run Gemini CLI"))
      (is (str/includes? out "pi         Run Pi coding agent"))
      (is (str/includes? out "omp        Run oh-my-pi (omp)"))
      (is (not (str/includes? out "gitleaks")))))
  (testing "only the harnesses in the saved state are listed"
    (let [out (with-redefs [state/read-state (fn [] {:with-pi true})]
                (binding [output/CYAN "" output/NC "" output/BOLD ""]
                  (with-out-str (cli/print-help))))]
      (is (str/includes? out "pi         Run Pi coding agent"))
      (is (not (str/includes? out "  claude     Run Claude Code"))))))

(deftest parse-global-flags-reads-only-the-flags-before-the-subcommand
  (testing "every global flag before the subcommand is aishell's"
    (is (= {:verbose? true :base-image? true :unsafe? true :unsafe-docker-args? true :name "x"
            :args ["claude" "--model" "opus"]}
           (cli/parse-global-flags
            ["--unsafe" "--verbose" "--name" "x" "--unsafe-docker-args" "--base-image"
             "claude" "--model" "opus"]))))
  (testing "after the subcommand they are left for the harness"
    (is (= {:verbose? false :base-image? false :unsafe? false :unsafe-docker-args? false :name nil
            :args ["claude" "--verbose" "--unsafe" "--name" "x" "--base-image"
                   "--unsafe-docker-args"]}
           (cli/parse-global-flags
            ["claude" "--verbose" "--unsafe" "--name" "x" "--base-image" "--unsafe-docker-args"]))))
  (testing "other leading flags stay in front of the subcommand"
    (is (= ["--json" "ps"] (:args (cli/parse-global-flags ["--verbose" "--json" "ps"])))))
  (testing "a harness moves in front of the other leading flags"
    (is (= ["claude" "--json" "-p" "x"]
           (:args (cli/parse-global-flags ["--json" "claude" "-p" "x"])))))
  (testing "global flags alone leave no args"
    (is (= [] (:args (cli/parse-global-flags ["--verbose"]))))))

(defn- dispatched
  "Run cli/dispatch on args with setup, update, launches and the update
   check stubbed. Returns [:setup opts] or [:update opts] for the command
   that ran, the recorded launch call, [:error msg] when aishell errors, or
   nil when nothing runs."
  [args]
  (let [calls (atom nil)]
    (with-redefs [update-check/maybe-check-for-update (fn [& _])
                  cli/handle-setup (fn [{:keys [opts]}] (reset! calls [:setup opts]))
                  cli/handle-update (fn [{:keys [opts]}] (reset! calls [:update opts]))
                  run/run-container (fn [& a] (reset! calls (into [:run] a)))
                  run/run-exec (fn [& a] (reset! calls (into [:exec] a)))
                  output/exit! (fn [_] (throw (ex-info "exit" {})))]
      (let [err (java.io.StringWriter.)]
        (binding [*err* err]
          (try (cli/dispatch args)
               (catch clojure.lang.ExceptionInfo _
                 (reset! calls [:error (str err)]))))))
    @calls))

(defn- dispatched-verbosity
  "Run cli/dispatch on args with the launch stubbed. Returns the harness
   args the launch received and whether aishell's verbose output was on."
  [args]
  (let [seen (atom nil)]
    (with-redefs [update-check/maybe-check-for-update (fn [& _])
                  run/run-container (fn [_ harness-args & _]
                                      (reset! seen [harness-args output/*verbose*]))
                  output/exit! (fn [_] (throw (ex-info "exit" {})))]
      (cli/dispatch args))
    @seen))

(deftest leading-verbose-is-aishells-flag-before-a-harness
  (testing "before the harness it turns on aishell's verbose output"
    (is (= [["-p" "x"] true] (dispatched-verbosity ["--verbose" "claude" "-p" "x"]))))
  (testing "after the harness it is forwarded to the harness"
    (is (= [["--verbose"] false] (dispatched-verbosity ["claude" "--verbose"])))))

(deftest base-image-flag-reaches-every-sandbox-launch
  (testing "a harness launch gets :base-image and keeps its own args"
    (let [[kind cmd args opts] (dispatched ["--base-image" "claude" "-p" "x"])]
      (is (= [:run "claude" ["-p" "x"]] [kind cmd args]))
      (is (true? (:base-image opts)))))
  (testing "after the harness it is the harness's flag"
    (let [[_ cmd args opts] (dispatched ["claude" "--base-image"])]
      (is (= ["claude" ["--base-image"]] [cmd args]))
      (is (not (:base-image opts)))))
  (testing "alone it starts a shell"
    (let [[kind cmd args opts] (dispatched ["--base-image"])]
      (is (= [:run nil []] [kind cmd args]))
      (is (true? (:base-image opts)))))
  (testing "exec gets it and keeps the command untouched"
    (is (= [:exec ["ls" "--base-image"] {:base-image true}]
           (dispatched ["--base-image" "exec" "ls" "--base-image"])))))

(deftest base-image-flag-is-refused-where-no-sandbox-is-created
  (doseq [cmd ["attach" "vscode" "ps" "setup" "update" "check"]]
    (testing cmd
      (let [[kind msg] (dispatched ["--base-image" cmd])]
        (is (= :error kind))
        (is (str/includes? msg "--base-image"))
        (is (str/includes? msg cmd))))))

(deftest base-image-flag-survives-a-leading-name
  (testing "the harness still launches, under the given name"
    (let [[kind cmd _ opts] (dispatched ["--name" "foo" "--base-image" "claude"])]
      (is (= [:run "claude"] [kind cmd]))
      (is (true? (:base-image opts)))
      (is (= "foo" (:container-name opts))))))

(deftest base-image-flag-does-not-turn-help-or-typos-into-a-shell
  (testing "--help still prints help"
    (let [out (with-out-str (is (nil? (dispatched ["--base-image" "--help"]))))]
      (is (str/includes? out "Usage"))))
  (testing "a typo is still an unknown command"
    (let [[kind msg] (dispatched ["--base-image" "clauder"])]
      (is (= :error kind))
      (is (str/includes? msg "clauder")))))

(deftest base-image-refusal-comes-before-the-update-check
  (let [checked (atom false)]
    (with-redefs [update-check/maybe-check-for-update (fn [& _] (reset! checked true))
                  output/exit! (fn [_] (throw (ex-info "exit" {})))]
      (binding [*err* (java.io.StringWriter.)]
        (try (cli/dispatch ["--base-image" "ps"])
             (catch clojure.lang.ExceptionInfo _))))
    (is (false? @checked))))

(deftest leading-name-and-unsafe-reach-a-harness-launch
  (testing "--json after the harness is forwarded, under the given name"
    (let [[kind cmd args opts] (dispatched ["--name" "foo" "claude" "--json"])]
      (is (= [:run "claude" ["--json"]] [kind cmd args]))
      (is (= "foo" (:container-name opts)))))
  (testing "a leading --unsafe reaches the launch"
    (let [[_ cmd args opts] (dispatched ["--unsafe" "claude" "-p" "x"])]
      (is (= ["claude" ["-p" "x"]] [cmd args]))
      (is (true? (:unsafe opts))))))

(deftest name-and-unsafe-are-refused-on-aishells-own-subcommands
  (doseq [flag-args [["--unsafe"] ["--name" "foo"]]
          cmd ["exec" "attach" "a" "vscode" "ps" "setup" "update" "check"
               "volumes" "playbooks" "info" "upgrade"]]
    (testing (str/join " " (conj flag-args cmd))
      (let [[kind msg] (dispatched (conj flag-args cmd))]
        (is (= :error kind))
        (is (str/includes? msg (first flag-args)))
        (is (str/includes? msg cmd))))))

(deftest name-and-unsafe-refusal-comes-before-the-update-check
  (doseq [flag-args [["--unsafe"] ["--name" "foo"]]]
    (testing (first flag-args)
      (let [checked (atom false)]
        (with-redefs [update-check/maybe-check-for-update (fn [& _] (reset! checked true))
                      output/exit! (fn [_] (throw (ex-info "exit" {})))]
          (binding [*err* (java.io.StringWriter.)]
            (try (cli/dispatch (conj flag-args "ps"))
                 (catch clojure.lang.ExceptionInfo _))))
        (is (false? @checked))))))

(deftest name-and-unsafe-leave-help-and-typos-alone
  (testing "--help still prints help"
    (let [out (with-out-str (is (nil? (dispatched ["--unsafe" "--help"]))))]
      (is (str/includes? out "Usage"))))
  (testing "a typo is still an unknown command"
    (let [[kind msg] (dispatched ["--name" "foo" "clauder"])]
      (is (= :error kind))
      (is (str/includes? msg "clauder")))))

(deftest name-and-unsafe-after-the-harness-belong-to-the-harness
  (let [[_ cmd args opts] (dispatched ["claude" "--unsafe" "--name" "x"])]
    (is (= ["claude" ["--unsafe" "--name" "x"]] [cmd args]))
    (is (false? (:unsafe opts)))
    (is (nil? (:container-name opts)))))

(deftest leading-flags-alone-start-a-shell
  (doseq [[args k v] [[["--unsafe"] :unsafe true]
                      [["--name" "foo"] :container-name "foo"]]]
    (testing (str/join " " args)
      (let [[kind cmd harness-args opts] (dispatched args)]
        (is (= [:run nil []] [kind cmd harness-args]))
        (is (= v (get opts k))))))
  (testing "--verbose alone starts a verbose shell"
    (is (= [[] true] (dispatched-verbosity ["--verbose"])))))

(deftest an-empty-command-starts-a-shell
  (testing "bare aishell"
    (is (= [:run nil []] (take 3 (dispatched [])))))
  (testing "flags that parse to nothing leave no command"
    (doseq [args [["--"] ["--no-help"] ["--help=false"]]]
      (is (= [:run nil []] (take 3 (dispatched args))) (str/join " " args))))
  (testing "leading flags reach the shell when -- follows them"
    (let [[kind cmd args opts] (dispatched ["--unsafe" "--"])]
      (is (= [:run nil []] [kind cmd args]))
      (is (true? (:unsafe opts))))))

(deftest leading-name-needs-a-value
  (doseq [args [["--name"] ["--name" "--verbose" "claude"]]]
    (testing (str/join " " args)
      (let [[kind msg] (dispatched args)]
        (is (= :error kind))
        (is (str/includes? msg "--name"))))))

(deftest help-lists-every-leading-global-flag
  (let [out (with-out-str (cli/print-help))]
    (doseq [flag ["--verbose" "--base-image" "--unsafe" "--unsafe-docker-args" "--name"]]
      (is (str/includes? out flag) flag))))

(deftest leading-global-flags-run-the-command-not-a-shell
  (testing "--verbose setup runs setup verbosely"
    (let [[kind opts] (dispatched ["--verbose" "setup" "--with-claude"])]
      (is (= :setup kind))
      (is (true? (:verbose opts)))
      (is (true? (:with-claude opts)))))
  (testing "--verbose update runs update verbosely"
    (let [[kind opts] (dispatched ["--verbose" "update"])]
      (is (= :update kind))
      (is (true? (:verbose opts))))))

(deftest leading-verbose-does-not-turn-help-into-a-shell
  (let [out (with-out-str (is (nil? (dispatched ["--verbose" "--help"]))))]
    (is (str/includes? out "Usage"))))

(deftest json-after-exec-belongs-to-the-container-command
  (testing "it reaches the command untouched"
    (is (= [:exec ["jq" "--json"] {:base-image false}]
           (dispatched ["exec" "jq" "--json"]))))
  (testing "a --json before exec is refused"
    (doseq [args [["--json" "exec" "jq" "--json"] ["--json" "exec" "jq" "--help"]]]
      (let [[kind msg] (dispatched args)]
        (is (= :error kind) (str/join " " args))
        (is (str/includes? (str msg) "unsupported_json") (str/join " " args))))))

(deftest json-before-or-after-ps-emits-json
  (with-redefs [update-check/maybe-check-for-update (fn [& _])
                naming/list-project-containers (fn [_] [])
                bootstrap/attach-bootstrap! identity]
    (doseq [args [["ps" "--json"] ["--json" "ps"]]]
      (is (= "[]\n" (with-out-str (cli/dispatch args))) (str/join " " args)))))

(defn- attached-or-opened
  "Run cli/dispatch on args with attach and vscode stubbed. Returns
   [:attach name command-argv], [:vscode opts], [:vscode-stop],
   [:error stderr], or nil."
  [args]
  (let [calls (atom nil)]
    (with-redefs [update-check/maybe-check-for-update (fn [& _])
                  attach/attach-to-container (fn [name & {:keys [command-argv]}]
                                               (reset! calls [:attach name command-argv]))
                  vscode/open-vscode (fn [opts] (reset! calls [:vscode opts]))
                  vscode/stop-vscode (fn [] (reset! calls [:vscode-stop]))
                  output/exit! (fn [_] (throw (ex-info "exit" {})))]
      (let [err (java.io.StringWriter.)]
        (binding [*err* err]
          (with-out-str
            (try (cli/dispatch args)
                 (catch clojure.lang.ExceptionInfo _
                   (reset! calls [:error (str err)])))))))
    @calls))

(deftest flags-after-attach-separator-belong-to-the-command
  (testing "--json reaches the command untouched"
    (is (= [:attach "x" ["cmd" "--json"]]
           (attached-or-opened ["attach" "x" "--" "cmd" "--json"])))
    (is (= [:attach "x" ["cmd" "--json"]]
           (attached-or-opened ["a" "x" "--" "cmd" "--json"]))))
  (testing "--help reaches the command instead of printing attach help"
    (is (= [:attach "x" ["cmd" "--help"]]
           (attached-or-opened ["attach" "x" "--" "cmd" "--help"]))))
  (testing "a --json before the separator is refused"
    (doseq [args [["attach" "x" "--json" "--" "cmd"] ["--json" "attach" "x" "--" "cmd"]
                  ["attach" "x" "--json" "--" "cmd" "--help"]
                  ["attach" "x" "--json" "--" "cmd" "--version"]]]
      (let [[kind msg] (attached-or-opened args)]
        (is (= :error kind) (str/join " " args))
        (is (str/includes? (str msg) "unsupported_json") (str/join " " args))))))

(deftest flags-after-vscode-separator-belong-to-code
  (testing "--json reaches code without the separator"
    (is (= [:vscode {:detach? false :code-args ["--json"]}]
           (attached-or-opened ["vscode" "--" "--json"]))))
  (testing "aishell's own flags after the separator go to code"
    (is (= [:vscode {:detach? false :code-args ["--detach" "--stop" "--help"]}]
           (attached-or-opened ["vscode" "--" "--detach" "--stop" "--help"]))))
  (testing "aishell's flags before the separator stay aishell's"
    (is (= [:vscode {:detach? true :code-args ["--disable-gpu" "--json"]}]
           (attached-or-opened ["vscode" "--detach" "--disable-gpu" "--" "--json"]))))
  (testing "a first argument that is not a flag names the Sandbox"
    (is (= [:vscode {:name "shell" :detach? false :code-args ["--disable-gpu"]}]
           (attached-or-opened ["vscode" "shell" "--disable-gpu"]))))
  (testing "a flag's value is not taken for a name"
    (is (= [:vscode {:detach? false :code-args ["--profile" "Work"]}]
           (attached-or-opened ["vscode" "--profile" "Work"]))))
  (testing "a --json before the separator is refused"
    (doseq [args [["vscode" "--json" "--" "x"] ["vscode" "--json" "--" "--help"]]]
      (let [[kind msg] (attached-or-opened args)]
        (is (= :error kind) (str/join " " args))
        (is (str/includes? (str msg) "unsupported_json") (str/join " " args))))))


(deftest unsafe-docker-args-reaches-every-sandbox-start
  (testing "a harness launch"
    (let [[kind cmd args opts] (dispatched ["--unsafe-docker-args" "claude" "-p" "x"])]
      (is (= [:run "claude" ["-p" "x"]] [kind cmd args]))
      (is (true? (:unsafe-docker-args opts)))
      (is (false? (:unsafe opts)))))
  (testing "bare aishell"
    (let [[kind cmd _ opts] (dispatched ["--unsafe-docker-args"])]
      (is (= [:run nil] [kind cmd]))
      (is (true? (:unsafe-docker-args opts)))))
  (testing "exec"
    (let [[kind args opts] (dispatched ["--unsafe-docker-args" "exec" "ls"])]
      (is (= [:exec ["ls"]] [kind args]))
      (is (true? (:unsafe-docker-args opts)))))
  (testing "vscode"
    (let [seen (atom nil)]
      (with-redefs [vscode/open-vscode (fn [opts] (reset! seen opts))]
        (dispatched ["--unsafe-docker-args" "vscode" "--detach"]))
      (is (true? (:unsafe-docker-args @seen)))
      (is (true? (:detach? @seen)))))
  (testing "without the flag, launches do not let entries through"
    (is (not (:unsafe-docker-args (last (dispatched ["claude"])))))
    (is (not (:unsafe-docker-args (last (dispatched ["exec" "ls"]))))))
  (testing "after the harness it belongs to the harness"
    (let [[_ cmd args opts] (dispatched ["claude" "--unsafe-docker-args"])]
      (is (= ["claude" ["--unsafe-docker-args"]] [cmd args]))
      (is (false? (:unsafe-docker-args opts))))))

(deftest unsafe-docker-args-is-refused-where-no-sandbox-starts
  (doseq [cmd ["attach" "a" "ps" "setup" "update" "check" "volumes" "playbooks" "info" "upgrade"]]
    (testing cmd
      (let [[kind msg] (dispatched ["--unsafe-docker-args" cmd])]
        (is (= :error kind))
        (is (str/includes? msg "--unsafe-docker-args"))
        (is (str/includes? msg cmd))))))

(defn- playbooks-run
  "Run cli/dispatch on `args` with the update check stubbed and `input` as
   stdin. Returns {:out :err :exit}, :exit the code output/exit! got or nil."
  ([args] (playbooks-run args ""))
  ([args input]
   (let [err (java.io.StringWriter.)
         exit (atom nil)
         out (with-out-str
               (binding [*err* err]
                 (with-in-str input
                   (with-redefs [update-check/maybe-check-for-update (fn [& _])
                                 output/exit! (fn [code] (reset! exit code) (throw (ex-info "exit" {})))]
                     (try (cli/dispatch args)
                          (catch clojure.lang.ExceptionInfo _ nil))))))]
     {:out out :err (str err) :exit @exit})))

(deftest playbooks-pin-prints-the-entry-and-nothing-else
  (with-redefs [playbook/pin (fn [url ref]
                               (is (= ["https://x/pb.git" "v1"] [url ref]))
                               {:entry "- https://x/pb.git#abc  # v1"})]
    (let [{:keys [out exit]} (playbooks-run ["playbooks" "pin" "https://x/pb.git" "v1"])]
      (is (nil? exit))
      (is (= "- https://x/pb.git#abc  # v1\n" out))))
  (testing "a warning goes to stderr"
    (with-redefs [playbook/pin (constantly {:entry "- u#abc  # dup" :warning "dup is both"})]
      (let [{:keys [out err]} (playbooks-run ["playbooks" "pin" "u" "dup"])]
        (is (= "- u#abc  # dup\n" out))
        (is (str/includes? err "dup is both")))))
  (testing "an error exits 1"
    (with-redefs [playbook/pin (constantly {:error "nope does not name a tag or branch in u"})]
      (let [{:keys [out err exit]} (playbooks-run ["playbooks" "pin" "u" "nope"])]
        (is (= 1 exit))
        (is (= "" out))
        (is (str/includes? err "nope does not name")))))
  (testing "a wrong argument count is a usage error"
    (let [{:keys [err exit]} (playbooks-run ["playbooks" "pin" "u"])]
      (is (= 1 exit))
      (is (str/includes? err "aishell playbooks pin <url> <ref>")))))

(defn- prune-run
  "Run `aishell playbooks prune` with `flags` and stdin `input` against a temp
   home holding three pins unused for 40 days: :old, one the project declares
   and one a running container mounts. `docker-answer` :mounted makes Docker
   report the third pin's Skill mount; any other value is Docker's answer as
   given. Returns the run's {:out :err :exit} with :old, the pins left as
   :left and the two pins prune must keep as :spared."
  [flags input docker-answer]
  (let [home (str (fs/create-temp-dir))
        now (java.time.Instant/now)
        declared-entry (str "https://x/pb.git#" (apply str (repeat 40 "b")))
        pin! (fn [sha]
               (let [dir (if (= sha (apply str (repeat 40 "b")))
                           (fs/path (first (playbook/declared-pin-dirs [{:playbooks [declared-entry]}] home home)))
                           (fs/path (playbook/cache-root home) "1111111111111111" sha))]
                 (fs/create-dirs dir)
                 (fs/set-last-modified-time dir (java.nio.file.attribute.FileTime/from (.minus now (java.time.Duration/ofDays 40))))
                 (str dir)))
        [a b c] (map #(apply str (repeat 40 %)) ["a" "b" "c"])]
    (try
      (let [old (pin! a) declared (pin! b) mounted (pin! c)]
        (with-redefs [util/get-home (constantly home)
                      config/load-config (constantly {:playbooks [declared-entry]})
                      config/load-yaml-config (constantly nil)
                      docker/running-mount-sources (constantly (if (= :mounted docker-answer)
                                                                 {:sources #{(str mounted "/skills/alpha")}}
                                                                 docker-answer))]
          (assoc (playbooks-run (into ["playbooks" "prune"] flags) input)
                 :old old
                 :left (set (filter fs/exists? [old declared mounted]))
                 :spared #{declared mounted})))
      (finally (fs/delete-tree home)))))

(deftest playbooks-prune-asks-then-removes-unused-pins
  (testing "y removes the old pin, sparing declared and mounted ones"
    (let [{:keys [out left spared old]} (prune-run [] "y\n" :mounted)]
      (is (str/includes? out "The following Playbook pins will be removed:"))
      (is (str/includes? out (str "1111111111111111/" (fs/file-name old))))
      (is (str/includes? out "Prune complete."))
      (is (= spared left))))
  (testing "n removes nothing"
    (let [{:keys [old left]} (prune-run [] "n\n" :mounted)]
      (is (contains? left old))))
  (testing "--yes skips the prompt"
    (let [{:keys [out left spared]} (prune-run ["--yes"] "" :mounted)]
      (is (not (str/includes? out "(y/n)")))
      (is (= spared left))))
  (testing "a failing Docker read stops prune before anything is listed"
    (let [{:keys [out err exit left old]} (prune-run ["--yes"] "" {:error "permission denied"})]
      (is (= 1 exit))
      (is (str/includes? err "permission denied"))
      (is (not (str/includes? out "will be removed")))
      (is (contains? left old)))))

(deftest playbooks-prune-all-drops-the-age-limit
  (let [home (str (fs/create-temp-dir))
        dir (fs/path (playbook/cache-root home) "1111111111111111" (apply str (repeat 40 "a")))]
    (try
      (fs/create-dirs dir)
      (with-redefs [util/get-home (constantly home)
                    config/load-config (constantly nil)
                    config/load-yaml-config (constantly nil)
                    docker/running-mount-sources (constantly {:sources #{}})]
        (testing "a recent pin is kept without --all"
          (is (str/includes? (:out (playbooks-run ["playbooks" "prune" "--yes"])) "No Playbook pins to prune."))
          (is (fs/exists? dir)))
        (testing "and removed with --all"
          (playbooks-run ["playbooks" "prune" "--all" "--yes"])
          (is (not (fs/exists? dir)))))
      (finally (fs/delete-tree home)))))

(deftest playbooks-prune-lists-what-a-killed-fetch-or-prune-left
  (let [home (str (fs/create-temp-dir))
        hash-dir (fs/path (playbook/cache-root home) "1111111111111111")
        two-days-ago (java.nio.file.attribute.FileTime/from (.minus (java.time.Instant/now) (java.time.Duration/ofDays 2)))]
    (try
      (doseq [n [".tmp-1" ".prune-x"]]
        (fs/create-dirs (fs/path hash-dir n))
        (fs/set-last-modified-time (fs/path hash-dir n) two-days-ago))
      (with-redefs [util/get-home (constantly home)
                    config/load-config (constantly nil)
                    config/load-yaml-config (constantly nil)
                    docker/running-mount-sources (constantly {:sources #{}})]
        (let [{:keys [out]} (playbooks-run ["playbooks" "prune"] "y\n")]
          (is (str/includes? out "1111111111111111/.tmp-1  left by an interrupted fetch"))
          (is (str/includes? out "1111111111111111/.prune-x  left by an interrupted prune"))
          (is (not (fs/exists? hash-dir)))))
      (finally (fs/delete-tree home)))))

(deftest playbooks-commands-appear-in-help
  (is (str/includes? (with-out-str (cli/print-help)) "playbooks"))
  (let [{:keys [out]} (playbooks-run ["playbooks" "--help"])]
    (is (str/includes? out "aishell playbooks pin"))
    (is (str/includes? out "--all")))
  (is (str/includes? (:out (playbooks-run ["playbooks"])) "Subcommands"))
  (let [{:keys [err exit]} (playbooks-run ["playbooks" "bogus"])]
    (is (= 1 exit))
    (is (str/includes? err "Valid subcommands: pin, prune"))))
