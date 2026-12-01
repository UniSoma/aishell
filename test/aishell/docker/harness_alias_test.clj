(ns aishell.docker.harness-alias-test
  "The in-Sandbox harness aliases against the container launch argv: both come
   from the registry's one interpreter, so they must match byte for byte for
   the same inputs. Where a test compares the two, both sides are production
   paths, docker.run's alias builder and aishell.run's launch argv, not two
   calls into the interpreter."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.string :as str]
            [aishell.docker.run :as run]
            [aishell.harness :as harness]
            [aishell.run]))

(def ^:private alias-env-args #'run/build-harness-alias-env-args)
(def ^:private container-command #'aishell.run/container-command)

(def ^:private all-enabled
  {:with-claude true :with-opencode true :with-codex true
   :with-copilot true :with-gemini true :with-pi true :with-omp true})

(defn- alias-value
  "The value of HARNESS_ALIAS_<NAME> in a -e flag vector, or nil when absent."
  [env-args harness-name]
  (let [prefix (str "HARNESS_ALIAS_" (str/upper-case harness-name) "=")]
    (some #(when (str/starts-with? % prefix) (subs % (count prefix))) env-args)))

(defn- alias-names [env-args]
  (->> env-args
       (keep #(second (re-find #"^HARNESS_ALIAS_([A-Z]+)=" %)))
       (mapv str/lower-case)))

(def ^:private every-harness-args
  {:claude ["--model" "opus"]
   :opencode ["-m" "gpt"]
   :codex ["--full-auto"]
   :copilot ["--model" "gpt-5"]
   :gemini ["-d"]
   :pi ["-y"]
   :omp ["--model" "sonnet"]})

(deftest alias-argv-is-byte-identical-to-container-launch-argv
  (doseq [skip? [true false]
          [label harness-args] [["no config defaults" {}]
                                ["config defaults for every harness" every-harness-args]]]
    (testing (str "skip-permissions " skip? " with " label)
      (with-redefs [harness/skip-permissions? (constantly skip?)]
        (let [env-args (alias-env-args {:harness_args harness-args} all-enabled nil)
              emitted (alias-names env-args)]
          (is (seq emitted))
          (doseq [harness-name emitted]
            (is (= (str/join " " (container-command harness-name
                                                    (get harness-args (keyword harness-name) [])
                                                    []
                                                    skip?
                                                    nil
                                                    false))
                   (alias-value env-args harness-name))
                (str harness-name " alias must match its launch argv"))))))))

(deftest alias-emission-rules-come-from-descriptor-capabilities
  (with-redefs [harness/skip-permissions? (constantly true)]
    (testing "claude, codex and copilot always emit; the rest only when they carry args"
      (is (= ["claude" "codex" "copilot"] (alias-names (alias-env-args {} all-enabled nil)))))
    (testing "config defaults make the remaining harnesses emit"
      (is (= ["claude" "opencode" "codex" "copilot" "gemini" "pi" "omp"]
             (alias-names (alias-env-args {:harness_args every-harness-args} all-enabled nil)))))
    (testing "a disabled harness emits nothing"
      (is (empty? (alias-names (alias-env-args {:harness_args every-harness-args} {} nil)))))))

(deftest copilot-alias-never-carries-a-permissions-bypass
  (testing "the in-Sandbox alias is bare even with skip-permissions on"
    (with-redefs [harness/skip-permissions? (constantly true)]
      (let [value (alias-value (alias-env-args {} all-enabled nil) "copilot")]
        (is (= "copilot" value))
        (is (not-any? #{"--allow-all" "--yolo"} (str/split value #" ")))))))

(deftest skip-permissions-affects-both-paths-identically
  (testing "claude's alias carries the flag exactly when the launch argv does"
    (doseq [skip? [true false]]
      (with-redefs [harness/skip-permissions? (constantly skip?)]
        (let [v (alias-value (alias-env-args {} all-enabled nil) "claude")]
          (is (= skip? (str/includes? v "--dangerously-skip-permissions")))
          (is (= (str/join " " (container-command "claude" [] [] skip? nil false)) v)))))))

(deftest shell-mode-has-no-harness-descriptor
  (testing "no harness command falls back to bash"
    (is (= ["/bin/bash"] (container-command nil [] [] true nil false)))
    (is (= ["/bin/bash"] (container-command "bash" [] [] true nil false)))))


(deftest playbook-skills-add-the-claude-add-dir-on-both-paths
  (doseq [skip? [true false]]
    (with-redefs [harness/skip-permissions? (constantly skip?)]
      (let [dir "/aishell/claude-playbooks"
            env-args (alias-env-args {:harness_args every-harness-args} all-enabled dir)
            claude (alias-value env-args "claude")]
        (testing "claude's alias carries --add-dir and matches its launch argv"
          (is (str/includes? claude (str "--add-dir=" dir)))
          (is (= (str/join " " (container-command "claude" ["--model" "opus"] [] skip? dir false)) claude)))
        (testing "--add-dir comes before the config defaults"
          (is (< (str/index-of claude "--add-dir") (str/index-of claude "--model"))))
        (testing "no other harness gets --add-dir"
          (doseq [harness-name (remove #{"claude"} (alias-names env-args))]
            (is (not (str/includes? (alias-value env-args harness-name) "--add-dir")) harness-name)
            (is (= (str/join " " (container-command harness-name
                                                    (get every-harness-args (keyword harness-name) [])
                                                    []
                                                    skip?
                                                    dir
                                                    false))
                   (alias-value env-args harness-name)))))))))

(deftest subprocess-env-scrub-on-adds-codex-flag-on-both-paths
  (doseq [skip? [true false]]
    (with-redefs [harness/skip-permissions? (constantly skip?)]
      (let [flag "shell_environment_policy.ignore_default_excludes=false"
            env-args (alias-env-args {:subprocess_env_scrub true :harness_args every-harness-args}
                                     all-enabled nil)
            codex (alias-value env-args "codex")
            launch (container-command "codex" ["--full-auto"] [] skip? nil true)]
        (testing "the container argv carries the flag"
          (is (some #{flag} launch)))
        (testing "the alias argv is byte-identical to the container argv"
          (is (= (str/join " " launch) codex)))
        (testing "no other alias carries it"
          (doseq [h (remove #{"codex"} (alias-names env-args))]
            (is (not (str/includes? (alias-value env-args h) flag)) h)))))))
