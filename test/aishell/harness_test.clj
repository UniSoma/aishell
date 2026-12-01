(ns aishell.harness-test
  (:require [clojure.test :refer [deftest is testing]]
            [aishell.harness :as harness]))

;; ---------------------------------------------------------------------------
;; Registry membership and order
;; ---------------------------------------------------------------------------

(deftest registry-holds-every-descriptor-in-display-order
  (testing "the registry is the closed, ordered set of harnesses"
    (is (= [:claude :opencode :codex :copilot :gemini :pi :omp]
           (mapv :id harness/registry))))
  (testing "descriptors are pure data, with no functions in any row"
    (is (empty? (for [d harness/registry
                      v (tree-seq coll? seq d)
                      :when (fn? v)]
                  v)))))

(deftest descriptors-are-addressable-by-id
  (testing "lookup by identity keyword"
    (is (= :codex (:id (harness/descriptor :codex)))))
  (testing "an unknown id has no descriptor"
    (is (nil? (harness/descriptor :openspec)))
    (is (nil? (harness/descriptor :gitleaks)))))

(deftest canonical-long-labels
  (testing "one canonical label per harness"
    (is (= {:claude "Claude Code"
            :opencode "OpenCode"
            :codex "Codex CLI"
            :copilot "GitHub Copilot CLI"
            :gemini "Gemini CLI"
            :pi "Pi coding agent"
            :omp "oh-my-pi (omp)"}
           (into {} (map (juxt :id :label)) harness/registry)))))

;; ---------------------------------------------------------------------------
;; Table-driven completeness
;;
;; The rules below are written independently of the registry: a descriptor that
;; drops a field it requires must fail this test.
;; ---------------------------------------------------------------------------

(def ^:private always-required
  [:id :label :subcommand :state-key :version-key :install])

(def ^:private conditional-rules
  [{:name "npm installs name their package"
    :when #(= :npm (get-in % [:install :kind]))
    :require [[:install :package]]}
   {:name "github-release installs name the repo, asset, binary, tag prefix and checksum file"
    :when #(= :github-release (get-in % [:install :kind]))
    :require [[:install :repo] [:install :asset] [:install :binary]
              [:install :tag-prefix] [:install :checksums]]}
   {:name "alias emitters say whether they emit unconditionally"
    :when :alias
    :require [[:alias :always?]]}])

(defn- missing-path? [descriptor path]
  (nil? (get-in descriptor (if (vector? path) path [path]))))

(defn- descriptor-violations
  "Independent completeness checker: returns a seq of [id rule-name path]."
  [descriptor]
  (concat
   (for [k always-required
         :when (missing-path? descriptor k)]
     [(:id descriptor) "always required" k])
   (for [{:keys [name] rule-when :when required :require} conditional-rules
         :when (rule-when descriptor)
         path required
         :when (missing-path? descriptor path)]
     [(:id descriptor) name path])))

(deftest every-descriptor-carries-its-required-fields
  (testing "no descriptor in the registry violates a completeness rule"
    (is (= [] (vec (mapcat descriptor-violations harness/registry))))))

(deftest completeness-checker-rejects-an-incomplete-descriptor
  (testing "a descriptor missing an unconditionally required field is caught"
    (is (seq (descriptor-violations (dissoc (harness/descriptor :pi) :label)))))
  (testing "a descriptor missing its version key is caught"
    (is (seq (descriptor-violations (dissoc (harness/descriptor :gemini) :version-key)))))
  (testing "an npm install missing its package is caught"
    (is (seq (descriptor-violations (update (harness/descriptor :claude) :install dissoc :package)))))
  (testing "a github-release install missing its checksum file is caught"
    (is (seq (descriptor-violations (update (harness/descriptor :omp) :install dissoc :checksums)))))
  (testing "an alias emitter missing :always? is caught"
    (is (seq (descriptor-violations (update (harness/descriptor :codex) :alias dissoc :always?))))))

(deftest install-kinds-are-explicit
  (testing "each harness declares how it is installed"
    (is (= {:claude :npm :opencode :npm :codex :npm :copilot :npm
            :gemini :npm :pi :npm :omp :github-release}
           (into {} (map (juxt :id #(get-in % [:install :kind]))) harness/registry)))))

;; ---------------------------------------------------------------------------
;; Volume-hash sufficiency
;;
;; The hash derivation itself lives in the volume namespace. What the registry
;; owes it: the id as a keyword and the exact state/version key spellings.
;; ---------------------------------------------------------------------------

(deftest state-and-version-key-spellings-match-the-hash-contract
  (testing "state key is :with-<id> and version key is :<id>-version"
    (doseq [d harness/registry]
      (is (= (keyword (str "with-" (name (:id d)))) (:state-key d)))
      (is (= (keyword (str (name (:id d)) "-version")) (:version-key d))))))

(deftest every-enabled-harness-joins-the-volume-config
  (let [all-enabled (into {} (map (juxt :state-key (constantly true))) harness/registry)]
    (testing "every harness enabled puts every id in the volume config, sorted by id"
      (is (= [[:claude "latest"] [:codex "latest"] [:copilot "latest"] [:gemini "latest"]
              [:omp "latest"] [:opencode "latest"] [:pi "latest"]]
             (harness/volume-config all-enabled))))
    (testing "a pinned version replaces latest"
      (is (= [[:pi "1.2.3"]]
             (harness/volume-config {:with-pi true :pi-version "1.2.3"}))))
    (testing "no harness enabled means no volume harnesses"
      (is (= [] (harness/volume-config {})))
      (is (false? (harness/volume-harnesses-enabled? {})))
      (is (true? (harness/volume-harnesses-enabled? {:with-omp true}))))))

;; ---------------------------------------------------------------------------
;; Registry derivations
;; ---------------------------------------------------------------------------

(deftest subcommand-set-covers-every-harness
  (testing "every harness is reachable as a pass-through subcommand"
    (is (= ["claude" "opencode" "codex" "copilot" "gemini" "pi" "omp"]
           (harness/subcommands)))))

(deftest alias-emitters-and-their-unconditional-flag
  (testing "every harness emits a shell alias"
    (is (= [:claude :opencode :codex :copilot :gemini :pi :omp]
           (mapv :id (harness/alias-emitters)))))
  (testing "claude, codex and copilot always emit; the rest only when they carry args"
    (is (= {:claude true :opencode false :codex true :copilot true :gemini false :pi false
            :omp false}
           (into {} (map (juxt :id #(get-in % [:alias :always?]))) (harness/alias-emitters))))))

(deftest config-paths-and-env-passthrough-are-carried
  (testing "claude's config paths distinguish the directory from the seed file"
    (is (= [{:path [".claude"] :type :dir}
            {:path [".claude.json"] :type :file}]
           (:config-paths (harness/descriptor :claude)))))
  (testing "env passthrough keeps its declared order (duplicates dedupe downstream)"
    (is (= ["OPENAI_API_KEY" "CODEX_API_KEY"]
           (:env-passthrough (harness/descriptor :codex))))
    (is (= ["ANTHROPIC_API_KEY"]
           (:env-passthrough (harness/descriptor :claude)))))
  (testing "pi's version check is aishell policy, not a host passthrough"
    (is (= ["PI_CODING_AGENT_DIR"] (:env-passthrough (harness/descriptor :pi))))
    (is (= {"PI_SKIP_VERSION_CHECK" "true"} (:runtime-env (harness/descriptor :pi)))))
  (testing "claude's autoupdater flag is declared where it is read"
    (is (= {"DISABLE_AUTOUPDATER" "1"} (:runtime-env (harness/descriptor :claude)))))
  (testing "copilot carries only its supported persistence and environment contract"
    (is (= [{:path [".copilot"] :type :dir}]
           (:config-paths (harness/descriptor :copilot))))
    (is (= ["COPILOT_GITHUB_TOKEN" "COPILOT_GH_HOST"]
           (:env-passthrough (harness/descriptor :copilot))))
    (is (= {"COPILOT_AUTO_UPDATE" "false"}
           (:runtime-env (harness/descriptor :copilot)))))
  (testing "omp mounts all of ~/.omp and leaves pi's directory variables behind"
    (is (= [{:path [".omp"] :type :dir}]
           (:config-paths (harness/descriptor :omp))))
    (is (= "OMP_PROFILE" (first (:env-passthrough (harness/descriptor :omp)))))
    (is (not-any? #{"PI_CODING_AGENT_DIR" "PI_CONFIG_DIR"}
                  (:env-passthrough (harness/descriptor :omp))))
    (is (nil? (:runtime-env (harness/descriptor :omp))))))

;; ---------------------------------------------------------------------------
;; The skip-permissions override
;; ---------------------------------------------------------------------------

(deftest skip-permissions-override-has-one-spelling
  (testing "the override is read from AISHELL_SKIP_PERMISSIONS"
    (is (= "AISHELL_SKIP_PERMISSIONS" harness/skip-permissions-env-var)))
  (testing "default is on; only the literal string \"false\" turns it off"
    (is (true? (harness/skip-permissions? nil)))
    (is (true? (harness/skip-permissions? "")))
    (is (true? (harness/skip-permissions? "true")))
    (is (true? (harness/skip-permissions? "0")))
    (is (false? (harness/skip-permissions? "false")))))

;; ---------------------------------------------------------------------------
;; The argv interpreter
;; ---------------------------------------------------------------------------

(defn- argv [id inputs]
  (harness/launch-argv (harness/descriptor id) inputs))

(deftest argv-bare-launch-for-every-harness
  (testing "no config defaults, no CLI args, skip-permissions on"
    (is (= ["claude" "--dangerously-skip-permissions"] (argv :claude {:skip-permissions? true})))
    (is (= ["opencode"] (argv :opencode {:skip-permissions? true})))
    (is (= ["codex" "-c" "check_for_update_on_startup=false"] (argv :codex {:skip-permissions? true})))
    (is (= ["copilot"] (argv :copilot {:skip-permissions? true})))
    (is (= ["gemini"] (argv :gemini {:skip-permissions? true})))
    (is (= ["pi"] (argv :pi {:skip-permissions? true})))
    (is (= ["omp"] (argv :omp {:skip-permissions? true}))))
  (testing "skip-permissions off only affects claude"
    (is (= ["claude"] (argv :claude {:skip-permissions? false})))
    (is (= ["opencode"] (argv :opencode {:skip-permissions? false})))
    (is (= ["codex" "-c" "check_for_update_on_startup=false"] (argv :codex {:skip-permissions? false})))
    (is (= ["copilot"] (argv :copilot {:skip-permissions? false})))
    (is (= ["gemini"] (argv :gemini {:skip-permissions? false})))
    (is (= ["pi"] (argv :pi {:skip-permissions? false})))
    (is (= ["omp"] (argv :omp {:skip-permissions? false}))))
  (testing "omitted skip-permissions is treated as off, not as the env default"
    (is (= ["claude"] (argv :claude {})))
    (is (= ["claude"] (argv :claude nil))))
  (testing "copilot never gets an implicit --allow-all or --yolo, skip-permissions on or off"
    (is (not-any? #{"--allow-all" "--yolo"} (argv :copilot {:skip-permissions? true})))
    (is (not-any? #{"--allow-all" "--yolo"} (argv :copilot {:skip-permissions? false})))))

(deftest argv-config-defaults-precede-cli-args
  (testing "defaults come first so CLI args win by position"
    (is (= ["opencode" "--model" "sonnet" "--print"]
           (argv :opencode {:default-args ["--model" "sonnet"] :cli-args ["--print"]}))))
  (testing "claude's skip-permissions flag precedes both"
    (is (= ["claude" "--dangerously-skip-permissions" "--model" "opus" "-p" "hi"]
           (argv :claude {:skip-permissions? true
                          :default-args ["--model" "opus"]
                          :cli-args ["-p" "hi"]}))))
  (testing "codex's update-check flag precedes both"
    (is (= ["codex" "-c" "check_for_update_on_startup=false" "--full-auto" "exec"]
           (argv :codex {:default-args ["--full-auto"] :cli-args ["exec"]}))))
  (testing "copilot, gemini and pi simply append"
    (is (= ["copilot" "--model" "gpt-5" "-p" "hi"]
           (argv :copilot {:skip-permissions? true
                           :default-args ["--model" "gpt-5"]
                           :cli-args ["-p" "hi"]})))
    (is (= ["gemini" "-d" "--yolo"] (argv :gemini {:default-args ["-d"] :cli-args ["--yolo"]})))
    (is (= ["pi" "-d" "--yolo"] (argv :pi {:default-args ["-d"] :cli-args ["--yolo"]})))))

(deftest argv-cli-args-only
  (testing "CLI args alone, no config defaults"
    (is (= ["claude" "--dangerously-skip-permissions" "-p" "x"]
           (argv :claude {:skip-permissions? true :cli-args ["-p" "x"]})))
    (is (= ["gemini" "chat"] (argv :gemini {:cli-args ["chat"]})))))

(deftest argv-returns-a-vector-of-strings
  (testing "callers hand the result straight to process invocation"
    (doseq [d harness/registry]
      (let [v (harness/launch-argv d {:skip-permissions? true
                                      :default-args ["--a"]
                                      :cli-args ["--b"]})]
        (is (vector? v))
        (is (every? string? v))
        (is (= (:subcommand d) (first v)))))))

(deftest setup-flag-descriptions
  (testing "a harness advertises its optional =VERSION"
    (is (= "Include Claude Code (optional: =VERSION)"
           (harness/setup-flag-desc (harness/descriptor :claude))))
    (is (= "Include Pi coding agent (optional: =VERSION)"
           (harness/setup-flag-desc (harness/descriptor :pi))))))


(deftest playbook-dir-adds-one-add-dir-token-for-claude-only
  (testing "Claude gets --add-dir=<dir> as one token after its fixed prefix"
    (is (= ["claude" "--dangerously-skip-permissions" "--add-dir=/aishell/claude-playbooks"
            "--model" "opus" "fix the bug"]
           (harness/launch-argv (harness/descriptor :claude)
                                {:skip-permissions? true
                                 :playbook-dir "/aishell/claude-playbooks"
                                 :default-args ["--model" "opus"]
                                 :cli-args ["fix the bug"]}))))
  (testing "the prompt stays the last token, not a value of --add-dir"
    (is (= ["claude" "--add-dir=/d" "fix the bug"]
           (harness/launch-argv (harness/descriptor :claude)
                                {:playbook-dir "/d" :cli-args ["fix the bug"]}))))
  (testing "a nil dir adds nothing"
    (is (= ["claude" "x"]
           (harness/launch-argv (harness/descriptor :claude) {:cli-args ["x"]}))))
  (testing "a harness without :add-dir-flag ignores the dir"
    (doseq [d (remove :add-dir-flag harness/registry)]
      (is (= (harness/launch-argv d {:cli-args ["x"]})
             (harness/launch-argv d {:playbook-dir "/d" :cli-args ["x"]}))
          (:label d)))))


(deftest subprocess-env-scrub-adds-codex-flag-only
  (testing "Codex gets the scrub flag after its fixed args, before defaults and CLI args"
    (is (= ["codex" "-c" "check_for_update_on_startup=false"
            "-c" "shell_environment_policy.ignore_default_excludes=false"
            "--full-auto" "exec"]
           (argv :codex {:subprocess-env-scrub? true
                         :default-args ["--full-auto"]
                         :cli-args ["exec"]}))))
  (testing "off or absent, every argv is unchanged"
    (doseq [d harness/registry]
      (is (= (harness/launch-argv d {:cli-args ["x"]})
             (harness/launch-argv d {:subprocess-env-scrub? false :cli-args ["x"]}))
          (:label d))))
  (testing "no other harness changes its argv"
    (doseq [d (remove #(= :codex (:id %)) harness/registry)]
      (is (= (harness/launch-argv d {:skip-permissions? true :cli-args ["x"]})
             (harness/launch-argv d {:skip-permissions? true :subprocess-env-scrub? true :cli-args ["x"]}))
          (:label d)))))
