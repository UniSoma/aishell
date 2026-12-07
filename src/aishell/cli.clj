(ns aishell.cli
  (:require [babashka.cli :as cli]
            [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [clojure.pprint :as pp]
            [aishell.docker :as docker]
            [aishell.docker.base :as base]
            [aishell.docker.bootstrap :as bootstrap]
            [aishell.docker.build :as build]
            [aishell.docker.naming :as naming]
            [aishell.docker.volume :as vol]
            [aishell.output :as output]
            [aishell.harness :as harness]
            [aishell.run :as run]
            [aishell.check :as check]
            [aishell.state :as state]
            [aishell.config :as config]
            [aishell.attach :as attach]
            [aishell.attach.parse :as attach-parse]
            [aishell.vscode :as vscode]
            [aishell.upgrade :as upgrade]
            [aishell.info :as info]
            [aishell.pi :as pi]
            [aishell.playbook :as playbook]
            [aishell.util :as util]
            [aishell.update-check :as update-check]))

(def version "5.0.0")

(defn print-version []
  (println (str "aishell " version)))

(def global-spec
  {:help    {:alias :h :coerce :boolean :desc "Show help"}
   :version {:alias :v :coerce :boolean :desc "Show version"}
   :json    {:coerce :boolean
             :desc "Emit JSON for: ps, --version"}
   :verbose {:coerce :boolean
             :desc "Show image build and install output (run commands)"}
   :base-image {:coerce :boolean
                :desc "Run on the Base image, skipping the Project extension and pre_start"}
   :unsafe  {:coerce :boolean
             :desc "Skip the sensitive-file confirmation (run commands)"}
   :unsafe-docker-args {:coerce :boolean
                        :desc "Let refused docker_args and mounts entries through (commands that start a Sandbox)"}
   :name    {:ref "<name>"
             :desc "Name the container instead of using the harness name"}})

;; Version validation patterns
(def semver-pattern
  #"^\d+\.\d+\.\d+(-[a-zA-Z0-9.-]+)?(\+[a-zA-Z0-9.-]+)?$")

(def dangerous-chars #"[;&|`$(){}\[\]<>!\\]")

(defn version-error-message
  "Return a version validation error string, or nil when valid."
  [version harness-name]
  (when (and version (not= version "true") (not= version "latest"))
    (cond
      (re-find dangerous-chars version)
      (str "Invalid " harness-name " version: contains shell metacharacters")

      (not (re-matches semver-pattern version))
      (str "Invalid " harness-name " version format: " version
           "\nExpected: X.Y.Z or X.Y.Z-prerelease (e.g., 2.0.22, 1.0.0-beta.1)"))))

(defn validate-version
  "Validate version string. Returns nil on success, exits with error on failure."
  [version harness-name]
  (when-let [msg (version-error-message version harness-name)]
    (output/error msg)))

(defn parse-with-flag
  "Parse --with-X flag value.
   nil -> {:enabled? false}
   true or 'true' -> {:enabled? true} (flag without value)
   'latest' -> {:enabled? true}
   version -> {:enabled? true :version version}"
  [value]
  (cond
    (nil? value) {:enabled? false}
    (true? value) {:enabled? true}  ; boolean true from CLI
    (= value "true") {:enabled? true}
    (= value "latest") {:enabled? true}
    :else {:enabled? true :version (str value)}))

(def unisoma-models
  "Hard-coded whitelist of model names for UniSoma OpenCode provider."
  ["minimax-m3"
   "glm-5.2"
   "kimi-k2.6"
   "qwen3.7-max"
   "deepseek-v4-pro"
   "deepseek-v4-flash"
   "claude-opus-5"
   "claude-sonnet-5"
   "claude-haiku-4-5"
   "gemini-3.6-flash"
   "gemini-3.1-pro"
   "grok-4.5"
   "gpt-5.6-sol"
   "gpt-5.6-terra"
   "gpt-5.6-luna"
   "gpt-5.4-mini"
   "gpt-5.4-nano"])

(defn- opencode-config-path
  "Path to OpenCode config: ~/.config/opencode/opencode.json"
  []
  (str (fs/path (fs/home) ".config" "opencode" "opencode.json")))

(defn- manage-opencode-whitelist!
  "Manage the OpenCode model whitelist for UniSoma users.
   - If :unisoma is true in new-state: upsert provider.opencode.whitelist
   - If :unisoma was true in prev-state but false in new-state: remove whitelist
   - Otherwise: no-op"
  [new-state prev-state]
  (let [new-unisoma? (:unisoma new-state false)
        prev-unisoma? (:unisoma prev-state false)
        config-path (opencode-config-path)]
    (cond
      ;; Upsert whitelist
      new-unisoma?
      (let [config-dir (str (fs/parent config-path))
            existing (when (fs/exists? config-path)
                       (json/parse-string (slurp config-path)))
            config (assoc-in (or existing {"$schema" "https://opencode.ai/config.json"})
                             ["provider" "opencode" "whitelist"] unisoma-models)]
        (fs/create-dirs config-dir)
        (spit config-path (json/generate-string config {:pretty true})))

      ;; Remove whitelist (was UniSoma, now isn't)
      (and prev-unisoma? (not new-unisoma?))
      (when (fs/exists? config-path)
        (let [config (json/parse-string (slurp config-path))
              config (update-in config ["provider" "opencode"] dissoc "whitelist")]
          (spit config-path (json/generate-string config {:pretty true})))))))

;; Setup subcommand spec
;; The --with-<harness> flags skip :coerce: babashka.cli returns boolean true
;; for a flag without a value, which can't be coerced to string.
;; parse-with-flag accepts both true and a version string.
(def harness-setup-spec
  "The `--with-<harness>` half of the setup spec, one entry per registry row.
   Each takes an optional =VERSION."
  (into {}
        (map (fn [{:keys [state-key] :as descriptor}]
               [state-key {:desc (harness/setup-flag-desc descriptor)}]))
        harness/registry))

(def setup-spec
  (merge
   harness-setup-spec
   {:unisoma      {:coerce :boolean :desc "Enable UniSoma OpenCode model whitelist (requires --with-opencode)"}
    :with-vscode  {:desc "Enable aishell vscode and the VSCode server volume in every Sandbox"}
    :dir          {:coerce :string :desc "Scaffold project config dir: .aishell (default) or .sandbox"}
    :reuse-config {:coerce :boolean :desc "Seed omitted options from the saved setup config"}
    :force        {:coerce :boolean :desc "Force rebuild (bypass Docker cache)"}
    :verbose      {:alias :v :coerce :boolean :desc "Show full Docker build output"}
    :help         {:alias :h :coerce :boolean :desc "Show setup help"}}))

(def setup-option-order
  "Setup help order: harness flags in registry display order, then the rest."
  (into (mapv :state-key harness/registry)
        [:unisoma :with-vscode :dir :reuse-config :force :verbose :help]))

(def setup-harness-options
  "The harness setup options, each carrying an optional version, with the
   label their validation errors and summaries print."
  (mapv (fn [{:keys [state-key version-key label]}]
          {:opt state-key :state state-key :version version-key :label label})
        harness/registry))

(def setup-boolean-options
  "Setup options that are a plain on/off and not a harness: the UniSoma
   whitelist and VSCode."
  [{:opt :unisoma :state :unisoma}
   {:opt :with-vscode :state :with-vscode}])

(def empty-setup-state
  "Every setup-state key, all disabled: a boolean and a version per harness,
   plus the UniSoma and VSCode flags."
  (into {:unisoma false :with-vscode false}
        (mapcat (fn [{:keys [state-key version-key]}]
                  [[state-key false] [version-key nil]]))
        harness/registry))

(defn explicit-setup-state
  "Build declarative setup intent from CLI opts only. Omitted flags stay disabled."
  [opts]
  (as-> empty-setup-state state-map
    (reduce (fn [state-map {:keys [opt state version]}]
              (let [parsed (parse-with-flag (get opts opt))]
                (assoc state-map
                       state (:enabled? parsed)
                       version (:version parsed))))
            state-map
            setup-harness-options)
    (reduce (fn [state-map {:keys [opt state]}]
              (assoc state-map state (boolean (get opts opt))))
            state-map
            setup-boolean-options)))

(defn saved-setup-state
  "Extract the persisted setup intent, excluding derived build metadata."
  [saved-state]
  (merge empty-setup-state
         (select-keys saved-state (keys empty-setup-state))))

(defn resolve-setup-state
  "Resolve effective setup intent.

   Plain setup is fully declarative: omitted flags stay disabled.
   With --reuse-config, omitted flags inherit from the saved setup intent,
   while explicit CLI flags override the inherited values."
  [opts saved-state]
  (let [reuse-config? (boolean (:reuse-config opts))]
    (cond
      ;; No :coerce here: :boolean reads --with-vscode=1.2 or =latest as true.
      ;; A bare flag parses to true, so any other value came with =
      (and (contains? opts :with-vscode)
           (not (true? (:with-vscode opts))))
      {:reuse-config? reuse-config?
       :error "--with-vscode takes no value"}

      (not reuse-config?)
      {:reuse-config? false
       :state-map (explicit-setup-state opts)}

      (nil? saved-state)
      {:reuse-config? true
       :error "--reuse-config requires an existing saved setup. Run plain 'aishell setup --with-...' to write a new configuration."}

      :else
      (let [state-map (saved-setup-state saved-state)
            state-map (reduce (fn [state-map {:keys [opt state version]}]
                                (if (contains? opts opt)
                                  (let [parsed (parse-with-flag (get opts opt))]
                                    (assoc state-map
                                           state (:enabled? parsed)
                                           version (:version parsed)))
                                  state-map))
                              state-map
                              setup-harness-options)
            state-map (reduce (fn [state-map {:keys [opt state]}]
                                (if (contains? opts opt)
                                  (assoc state-map state (boolean (get opts opt)))
                                  state-map))
                              state-map
                              setup-boolean-options)]
        {:reuse-config? true
         :state-map state-map}))))

(defn setup-validation-error
  "Return setup validation error string, or nil when the effective config is valid."
  [{:keys [state-map reuse-config?]}]
  (let [recovery-hint "Run plain 'aishell setup --with-...' to write a new configuration."]
    (cond
      (and (:unisoma state-map) (not (:with-opencode state-map)))
      (if reuse-config?
        (str "Saved setup config is invalid: --unisoma requires --with-opencode.\n" recovery-hint)
        "--unisoma requires --with-opencode")

      :else
      (some (fn [{:keys [version label]}]
              (when-let [msg (version-error-message (get state-map version) label)]
                (if reuse-config?
                  (str "Saved setup config is invalid: " msg "\n" recovery-hint)
                  msg)))
            setup-harness-options))))

(defn validate-setup-state
  "Exit with an error if the effective setup state is invalid."
  [resolution]
  (when-let [msg (setup-validation-error resolution)]
    (output/error msg)))

(defn enabled-harness-list
  "Return the enabled harnesses, in display order, as the comma-separated
   value of the volume's `aishell.harnesses` label."
  [state-map]
  (->> harness/registry
       (keep (fn [{:keys [subcommand state-key]}]
               (when (get state-map state-key) subcommand)))
       (str/join ",")))

(defn setup-summary-lines
  "Lines describing what a setup state enables, in registry display order:
   each harness shows its pinned version, and the UniSoma whitelist follows
   the harnesses."
  [state-map]
  (cond-> (vec (keep (fn [{:keys [label state-key version-key]}]
                       (when (get state-map state-key)
                         (str "  " label ": " (or (get state-map version-key) "latest"))))
                     harness/registry))
    (:unisoma state-map) (conj "  UniSoma: enabled")
    (:with-vscode state-map) (conj "  VSCode: enabled")))

(defn print-effective-reused-setup
  "Print the merged effective config when --reuse-config is active."
  [state-map]
  (println "Reusing saved setup configuration:")
  (let [lines (setup-summary-lines state-map)]
    (if (seq lines)
      (run! println lines)
      (println "  No harnesses or optional tools enabled"))))

(defn installed-harnesses
  "Return set of installed harness names based on state.
   If no state file exists (no build yet), returns all harnesses
   to aid discoverability."
  []
  (if-let [state (state/read-state)]
    (into #{}
          (comp (filter #(get state (:state-key %)))
                (map :subcommand))
          harness/registry)
    ;; No state = no build yet, show all for discoverability
    (set (harness/subcommands))))

(defn print-help []
  (println (str output/BOLD "Usage:" output/NC " aishell [OPTIONS] COMMAND [ARGS...]"))
  (println)
  (println "Set up and run ephemeral containers for AI harnesses.")
  (println)
  (println (str output/BOLD "Commands:" output/NC))
  (println (str "  " output/CYAN "setup" output/NC "      Set up the container image and select harnesses"))
  (println (str "  " output/CYAN "update" output/NC "     Refresh harness tools to latest versions"))
  (println (str "  " output/CYAN "check" output/NC "      Validate setup and configuration"))
  (println (str "  " output/CYAN "exec" output/NC "       Run one-off command in container"))
  (println (str "  " output/CYAN "ps" output/NC "         List project containers"))
  (println (str "  " output/CYAN "volumes" output/NC "    Manage harness and VSCode server volumes"))
  (println (str "  " output/CYAN "playbooks" output/NC "  Pin a Playbook by sha, prune the Playbook cache"))
  (println (str "  " output/CYAN "attach, a" output/NC "  Attach to running container"))
  (println (str "  " output/CYAN "vscode" output/NC "     Open VSCode in a running or new Sandbox"))
  (println (str "  " output/CYAN "info" output/NC "       Show image stack and installed tools"))
  (println (str "  " output/CYAN "upgrade" output/NC "    Upgrade aishell to latest version"))
  ;; Conditionally show harness commands based on installation
  (let [installed (installed-harnesses)]
    (doseq [{:keys [subcommand label]} harness/registry
            :when (contains? installed subcommand)]
      (println (str "  " output/CYAN subcommand output/NC
                    (str/join (repeat (- 11 (count subcommand)) \space))
                    "Run " label))))
  (println (str "  " output/CYAN "(none)" output/NC "     Enter interactive shell"))
  (println)
  (println (str output/BOLD "Global Options:" output/NC))
  (println (cli/format-opts {:spec global-spec
                             :order [:help :version :json :verbose :base-image :unsafe :unsafe-docker-args :name]}))
  (println)
  (println (str output/BOLD "Examples:" output/NC))
  (println (str "  " output/CYAN "aishell setup --with-claude" output/NC "     Set up with Claude Code"))
  (println (str "  " output/CYAN "aishell check" output/NC "                    Validate setup"))
  (println (str "  " output/CYAN "aishell exec ls -la" output/NC "             Run command in container"))
  (println (str "  " output/CYAN "aishell ps" output/NC "                       List containers"))
  (println (str "  " output/CYAN "aishell claude" output/NC "                  Run Claude Code"))
  (println (str "  " output/CYAN "aishell --verbose claude" output/NC "        Run Claude Code, showing build output"))
  (println (str "  " output/CYAN "aishell --base-image claude" output/NC "     Run Claude Code without .aishell/Dockerfile"))
  (println (str "  " output/CYAN "aishell codex" output/NC "                   Run Codex CLI"))
  (println (str "  " output/CYAN "aishell" output/NC "                         Enter shell")))

(defn print-setup-help []
  (println (str output/BOLD "Usage:" output/NC " aishell setup [OPTIONS]"))
  (println)
  (println "Set up the container image and select harnesses.")
  (println)
  (println (str output/BOLD "Options:" output/NC))
  (println (cli/format-opts {:spec setup-spec
                             :order setup-option-order}))
  (println)
  (println (str output/BOLD "Examples:" output/NC))
  (println (str "  " output/CYAN "aishell setup" output/NC "                      Set up the Foundation and Base images"))
  (println (str "  " output/CYAN "aishell setup --with-claude" output/NC "        Include Claude Code (latest)"))
  (println (str "  " output/CYAN "aishell setup --with-claude=2.0.22" output/NC " Pin Claude Code version"))
  (println (str "  " output/CYAN "aishell setup --with-claude --with-opencode" output/NC " Include both"))
  (println (str "  " output/CYAN "aishell setup --with-codex --with-gemini" output/NC " Include Codex and Gemini"))
  (println (str "  " output/CYAN "aishell setup --with-pi" output/NC "               Include Pi coding agent"))
  (println (str "  " output/CYAN "aishell setup --with-omp=18.12.1" output/NC "      Pin oh-my-pi (omp) release"))
  (println (str "  " output/CYAN "aishell setup --with-opencode --unisoma" output/NC " OpenCode with UniSoma whitelist"))
  (println (str "  " output/CYAN "aishell setup --reuse-config --with-vscode" output/NC " Enable aishell vscode"))
  (println (str "  " output/CYAN "aishell setup --dir .sandbox" output/NC "           Scaffold a .sandbox/ project config dir"))
  (println (str "  " output/CYAN "aishell setup --reuse-config" output/NC "           Reuse saved setup defaults"))
  (println (str "  " output/CYAN "aishell setup --reuse-config --with-opencode" output/NC " Reuse config, reset OpenCode to latest"))
  (println (str "  " output/CYAN "aishell setup --force" output/NC "                  Force rebuild"))
  (println)
  (println (str output/BOLD "Reuse mode:" output/NC))
  (println "  - --reuse-config starts from the last saved setup intent")
  (println "  - Omitted setup flags inherit from the saved config")
  (println "  - A bare --with-... flag resets that tool to latest")
  (println "  - To disable saved tools or write a brand-new config, use plain 'aishell setup'"))

(def starter-config-yaml
  "# aishell project configuration.
# Inherit from global ~/.aishell/config.yaml (default), or 'none' to disable.
# extends: global
#
# mounts:
#   - /path/to/data
# env:
#   MY_VAR: literal_value
# ports:
#   - \"3000:3000\"
")

(defn normalize-config-dir-name
  "Normalize a `--dir` value to a canonical project config dir name
   (.aishell or .sandbox), or nil when invalid. Accepts the literal
   names with or without the leading dot."
  [v]
  (when (string? v)
    (let [name (if (str/starts-with? v ".") v (str "." v))]
      (when (some #{name} util/project-config-dir-names)
        name))))

(defn scaffold-config-dir!
  "Scaffold the chosen project config dir under project-dir.
   Exits with an error on an invalid `--dir` value or when the other
   alias dir already exists. Creates the dir and a starter config.yaml
   when none is present."
  [dir-value project-dir]
  (let [dir-name (normalize-config-dir-name dir-value)]
    (when-not dir-name
      (output/error (str "Invalid --dir value: " (pr-str dir-value)
                         ". Use .aishell or .sandbox.")))
    (let [other (first (remove #{dir-name} util/project-config-dir-names))]
      (when (fs/exists? (fs/path project-dir other))
        (output/error (str "Cannot scaffold " dir-name "/: " other
                           "/ already exists. Use only one project config directory."))))
    (let [dir-path (fs/path project-dir dir-name)
          config-path (fs/path dir-path "config.yaml")]
      (fs/create-dirs dir-path)
      (if (fs/exists? config-path)
        (println (str "Project config dir already present: " dir-name "/"))
        (do
          (spit (str config-path) starter-config-yaml)
          (println (str "Scaffolded " dir-name "/config.yaml")))))))

(defn handle-setup
  "Build the Foundation and Base images for the setup the opts declare,
   populate the harness volume when a harness is enabled and the volume is
   missing or stale, and write the setup to state."
  [{:keys [opts]}]
  (if (:help opts)
    (print-setup-help)
    (let [_ (state/warn-removed-harnesses!)
          _ (when (contains? opts :dir)
              (scaffold-config-dir! (:dir opts) (System/getProperty "user.dir")))
          prev-state (state/read-state)
          resolution (resolve-setup-state opts prev-state)
          _ (when-let [msg (:error resolution)]
              (output/error msg))
          _ (validate-setup-state resolution)
          state-map (:state-map resolution)
          _ (when (:reuse-config? resolution)
              (print-effective-reused-setup state-map))

          _ (when (docker/image-exists? build/foundation-image-tag)
              (println "Replacing existing image..."))

          _ (build/build-foundation-image
              {:verbose (:verbose opts)
               :force (:force opts)})

          _ (base/ensure-base-image {:force (:force opts) :verbose (:verbose opts)})

          project-dir (System/getProperty "user.dir")
          cfg (config/load-config project-dir)
          harness-hash (vol/compute-harness-hash state-map)
          volume-name (vol/volume-name harness-hash)

          _ (when (harness/volume-harnesses-enabled? state-map)
              (let [vol-missing? (not (vol/volume-exists? volume-name))
                    vol-stale? (and (not vol-missing?)
                                    (not= (vol/get-volume-label volume-name "aishell.harness.hash")
                                          harness-hash))
                    harness-list (enabled-harness-list state-map)]
                (when (or vol-missing? vol-stale?)
                  (when vol-missing?
                    (vol/create-volume volume-name {"aishell.harness.hash" harness-hash
                                                    "aishell.harness.version" vol/volume-schema-version
                                                    "aishell.harnesses" harness-list}))
                  (let [pop-result (vol/populate-volume volume-name state-map {:verbose (:verbose opts) :config cfg})]
                    (when-not (:success pop-result)
                      (when vol-missing? (vol/remove-volume volume-name))
                      (output/error "Failed to populate harness volume"))))))]

      (manage-opencode-whitelist! state-map prev-state)

      ;; Reached only on success: every failure above exits.
      (state/write-state
       (-> state-map
           (assoc :build-time (str (java.time.Instant/now)))
           (state/assoc-foundation-hash (build/foundation-content-hash))
           (assoc :harness-volume-hash harness-hash
                  :harness-volume-name volume-name))))))

(defn handle-default
  "Run the default dispatch entry: print the version or help, or report an
   unknown command. With no command at all it returns ::start-shell and
   launches nothing, since the launch options from aishell's leading flags
   live in do-dispatch*, which starts the shell."
  [{:keys [opts args]}]
  (cond
    (:version opts)
    (if output/*json-output*
      (output/emit-json {:name "aishell" :version version})
      (print-version))

    (:help opts)
    (print-help)

    (seq args)
    (output/error-unknown-command (first args))

    :else
    ::start-shell))

(def update-spec
  {:force   {:coerce :boolean :desc "Force-rebuild the Foundation image, and the Base image when ~/.aishell/Dockerfile exists"}
   :verbose {:alias :v :coerce :boolean :desc "Show full build and install output"}
   :help    {:alias :h :coerce :boolean :desc "Show update help"}})

(def volumes-prune-spec
  {:yes {:alias :y :coerce :boolean :desc "Skip confirmation prompt"}})

(defn print-update-help []
  (println (str output/BOLD "Usage:" output/NC " aishell update [OPTIONS]"))
  (println)
  (println "Refresh harness tools to latest versions using existing configuration.")
  (println)
  (println (str output/BOLD "Options:" output/NC))
  (println (cli/format-opts {:spec update-spec
                             :order [:force :verbose :help]}))
  (println)
  (println (str output/BOLD "Notes:" output/NC))
  (println "  - Refreshes harnesses from last build configuration")
  (println "  - With a harness enabled, deletes and recreates the harness volume")
  (println "  - Rebuilds the Foundation image when it is missing or stale")
  (println "  - Use 'aishell setup --reuse-config' when you want setup semantics")
  (println "    (inherit saved config, override selected flags, avoid unconditional")
  (println "    harness-volume repopulation when the effective config is unchanged)")
  (println)
  (println (str output/BOLD "Examples:" output/NC))
  (println (str "  " output/CYAN "aishell update" output/NC "                       Refresh harness tools"))
  (println (str "  " output/CYAN "aishell update --force" output/NC "               Also force-rebuild the images"))
  (println (str "  " output/CYAN "aishell setup --reuse-config --force" output/NC " Rebuild setup layers from saved config")))

(defn handle-update
  "Refresh harness tools to their latest versions with the saved setup.
   Rebuilds the Foundation image only when it is missing or stale,
   refreshes the Base image, and, when a harness is enabled, deletes and
   recreates the harness volume. With --force, rebuilds the Foundation
   image with --no-cache and, when ~/.aishell/Dockerfile exists, rebuilds
   the Base image even when it is current."
  [{:keys [opts]}]
  (if (:help opts)
    (print-update-help)
    (let [_ (state/warn-removed-harnesses!)
          state (state/read-state)]
      (when-not state
        (output/error "No previous setup found. Run: aishell setup"))

      (println "Updating with preserved configuration...")
      (run! println (setup-summary-lines state))

      (let [project-dir (System/getProperty "user.dir")
            cfg (config/load-config project-dir)
            _ (build/build-foundation-image
                {:verbose (:verbose opts)
                 :force (:force opts)
                 :quiet (not (:force opts))})

            _ (if (:force opts)
                (base/ensure-base-image {:force true :verbose (:verbose opts)})
                (base/ensure-base-image {:verbose (:verbose opts) :quiet true}))

            harness-hash (vol/compute-harness-hash state)
            volume-name (or (:harness-volume-name state)
                            (vol/volume-name harness-hash))

            harnesses-enabled? (harness/volume-harnesses-enabled? state)

            _ (if harnesses-enabled?
                ;; Unlike setup, delete and recreate even when the hash matches
                (let [harness-list (enabled-harness-list state)]
                  (println "Repopulating harness volume...")
                  (let [rm-result (vol/remove-volume volume-name)]
                    (when-not (:removed? rm-result)
                      (output/error
                       (case (:reason rm-result)
                         :in-use (str "Cannot repopulate harness volume " volume-name
                                      " — it is in use by container(s): "
                                      (str/join ", " (vol/containers-using-volume volume-name))
                                      ". Stop and remove them, then re-run 'aishell update'.")
                         (str "Failed to remove harness volume " volume-name
                              ": " (:stderr rm-result))))))
                  (vol/create-volume volume-name {"aishell.harness.hash" harness-hash
                                                  "aishell.harness.version" vol/volume-schema-version
                                                  "aishell.harnesses" harness-list})
                  (let [pop-result (vol/populate-volume volume-name state {:verbose (:verbose opts) :config cfg})]
                    (when-not (:success pop-result)
                      (vol/remove-volume volume-name)
                      (output/error "Failed to populate harness volume")))
                  ;; Clear Pi packages hash so they get reinstalled on next run
                  (pi/clear-hash!))
                (println "No harnesses enabled. Nothing to update."))]

        ;; The same map as new and previous state: upserts the UniSoma whitelist,
        ;; never removes it
        (manage-opencode-whitelist! state state)

        (state/write-state
         (-> state
             (assoc :build-time (str (java.time.Instant/now)))
             (state/assoc-foundation-hash (build/foundation-content-hash))))))))

(defn- prompt-yn
  "Prompt user for yes/no confirmation."
  [message]
  (print (str message " (y/n): "))
  (flush)
  (= "y" (str/trim (read-line))))

(defn- vscode-server-volume-row
  "The VSCode server volume's `volumes list` row, or nil when it does not
   exist. Its status is active while VSCode is enabled at setup, unused
   otherwise."
  [state]
  (when-let [status (vol/vscode-server-volume-status state)]
    {:NAME vol/vscode-server-volume
     :STATUS (name status)
     :SIZE (vol/get-volume-size vol/vscode-server-volume)
     :HARNESSES "(VSCode server)"}))

(defn handle-volumes-list
  "List the harness volumes with active/orphaned status, and the VSCode
   server volume with active/unused status."
  []
  (let [state (state/read-state)
        current-vol (:harness-volume-name state)
        vscode-row (vscode-server-volume-row state)
        rows (cond-> (mapv (fn [{:keys [name harnesses]}]
                             {:NAME name
                              :STATUS (if (= name current-vol) "active" "orphaned")
                              :SIZE (vol/get-volume-size name)
                              :HARNESSES (or harnesses "unknown")})
                           (vol/list-harness-volumes))
               vscode-row (conj vscode-row))]
    (if (empty? rows)
      (println "No harness or VSCode server volumes found.\n\nVolumes are created automatically during 'aishell setup' when harnesses are enabled.")
      (do
        (pp/print-table [:NAME :STATUS :SIZE :HARNESSES] rows)
        (println "\nTo remove orphaned and unused volumes: aishell volumes prune")))))

(defn handle-volumes-prune
  "Remove orphaned harness volumes, and the VSCode server volume when VSCode
   is disabled, after a confirmation prompt. Reset a Base image built from a
   since-removed ~/.aishell/Dockerfile to an alias of the Foundation image
   without prompting."
  [opts]
  (let [state (state/read-state)
        current-vol (:harness-volume-name state)
        all-volumes (vol/list-harness-volumes)
        prunable (cond-> (filterv #(and (not= (:name %) current-vol)
                                        (str/starts-with? (:name %) "aishell-harness-"))
                                  all-volumes)
                   (= :unused (vol/vscode-server-volume-status state))
                   (conj {:name vol/vscode-server-volume}))]
    (if (empty? prunable)
      (println "No orphaned or unused volumes to prune.")
      (do
        (println "The following volumes will be removed:")
        (doseq [{:keys [name]} prunable]
          (println (str "  - " name)))
        (when (or (:yes opts) (prompt-yn "Remove these volumes?"))
          (doseq [{:keys [name]} prunable]
            (if (vol/volume-in-use? name)
              (println (str "Skipping " name " (in use by container)"))
              (do
                (vol/remove-volume name)
                (println (str "Removed " name)))))
          (println "Prune complete."))))

    ;; A Base image with the Dockerfile hash label but no ~/.aishell/Dockerfile
    ;; is orphaned: it was built from a Dockerfile the user has since removed.
    (when (and (docker/image-exists? base/base-image-tag)
               (docker/get-image-label base/base-image-tag base/base-dockerfile-hash-label)
               (not (base/base-dockerfile-exists?)))
      (println "Base image built from a removed ~/.aishell/Dockerfile found — resetting it to an alias of the Foundation image.")
      (base/tag-foundation-as-base)
      (println "Base image reset to an alias of the Foundation image."))))

(defn print-volumes-help
  "Print help for volumes command."
  []
  (println (str output/BOLD "Usage:" output/NC " aishell volumes [SUBCOMMAND]"))
  (println)
  (println "Manage harness volumes and the VSCode server volume.")
  (println)
  (println (str output/BOLD "Subcommands:" output/NC))
  (println "  list     List all harness volumes (default)")
  (println "  prune    Remove orphaned harness volumes, and the VSCode server volume when VSCode is disabled")
  (println)
  (println (str output/BOLD "Prune Options:" output/NC))
  (println (cli/format-opts {:spec volumes-prune-spec
                             :order [:yes]}))
  (println)
  (println (str output/BOLD "Examples:" output/NC))
  (println (str "  " output/CYAN "aishell volumes" output/NC "              List volumes"))
  (println (str "  " output/CYAN "aishell volumes list" output/NC "        List volumes"))
  (println (str "  " output/CYAN "aishell volumes prune" output/NC "       Remove orphaned volumes"))
  (println (str "  " output/CYAN "aishell volumes prune --yes" output/NC " Skip confirmation")))

(defn handle-volumes
  "Dispatcher for volumes subcommands."
  [args]
  (let [subcommand (first args)]
    (cond
      (or (= subcommand "--help") (= subcommand "-h"))
      (print-volumes-help)

      (or (nil? subcommand) (= subcommand "list"))
      (handle-volumes-list)

      (= subcommand "prune")
      (let [opts (cli/parse-opts (vec (rest args)) {:spec volumes-prune-spec})]
        (handle-volumes-prune opts))

      :else
      (output/error (str "Unknown volumes subcommand: " subcommand
                         "\n\nValid subcommands: list, prune"
                         "\n\nTry: aishell volumes --help")))))

(def playbooks-prune-spec
  {:all {:coerce :boolean :desc "Drop the 30-day limit; pins in use are still kept"}
   :yes {:alias :y :coerce :boolean :desc "Skip confirmation prompt"}})

(defn print-playbooks-help
  "Print help for the playbooks command."
  []
  (println (str output/BOLD "Usage:" output/NC " aishell playbooks SUBCOMMAND"))
  (println)
  (println "Pin git Playbooks by commit sha and prune the Playbook cache.")
  (println)
  (println (str output/BOLD "Subcommands:" output/NC))
  (println "  pin <url> <ref>  Print a playbooks entry pinning the tag or branch <ref> to its commit sha")
  (println "  prune            Remove cached pins unused for 30 days, except pins in use")
  (println)
  (println (str output/BOLD "Prune Options:" output/NC))
  (println (cli/format-opts {:spec playbooks-prune-spec
                             :order [:all :yes]}))
  (println)
  (println "Pins in use are the ones the project or global config declares and the")
  (println "ones a running container has mounted.")
  (println)
  (println (str output/BOLD "Examples:" output/NC))
  (println (str "  " output/CYAN "aishell playbooks pin https://github.com/team/playbook.git v1.4.0" output/NC))
  (println (str "  " output/CYAN "aishell playbooks prune" output/NC "        Remove pins unused for 30 days"))
  (println (str "  " output/CYAN "aishell playbooks prune --all" output/NC "  Remove every pin not in use")))

(defn handle-playbooks-pin
  "Print the playbooks entry for a tag or branch of a git repository, on
   stdout and alone, so it can be pasted or piped. Writes no config and
   fetches nothing."
  [args]
  (when-not (= 2 (count args))
    (output/error "Usage: aishell playbooks pin <url> <ref>"))
  (let [[url ref] args
        {:keys [entry warning error]} (playbook/pin url ref)]
    (when error (output/error error))
    (when warning (output/warn warning))
    (println entry)))

(defn handle-playbooks-prune
  "Remove cached Playbook pins after listing them and asking: those unused
   for 30 days, or with --all every one, sparing the pins the project or
   global config declares and those a running container mounts, along with
   the .tmp- and .prune- folders a killed fetch or prune left more than a
   day ago. Exits 1,
   removing nothing, when Docker's mounts cannot be read, and exits 1 after
   the run when a pin could not be removed."
  [opts]
  (let [home (util/get-home)
        project-dir (System/getProperty "user.dir")
        {:keys [sources error]} (docker/running-mount-sources)
        _ (when error
            (output/error (str "Cannot read the running containers' mounts from Docker: " error
                               "\nNothing was pruned.")))
        declared (playbook/declared-pin-dirs
                  [(config/load-config project-dir)
                   (config/load-yaml-config (config/global-config-path))]
                  project-dir home)
        candidates (playbook/prune-candidates {:home home
                                               :now (java.time.Instant/now)
                                               :declared declared
                                               :mounted sources
                                               :all? (:all opts)})]
    (if (empty? candidates)
      (println "No Playbook pins to prune.")
      (do
        (println "The following Playbook pins will be removed:")
        (doseq [{:keys [dir last-used leftover]} candidates
                :let [date (.toLocalDate (.atZone ^java.time.Instant last-used (java.time.ZoneId/systemDefault)))]]
          (println (str "  - " (playbook/pin-label dir) "  "
                        (cond
                          (not leftover) "last used "
                          (str/starts-with? (str (fs/file-name dir)) ".tmp-") "left by an interrupted fetch, "
                          :else "left by an interrupted prune, ")
                        date)))
        (when (or (:yes opts) (prompt-yn "Remove these pins?"))
          (let [results (playbook/prune! candidates)]
            (doseq [{:keys [dir result error]} results]
              (case result
                :removed (println (str "Removed " (playbook/pin-label dir)))
                :skipped (println (str "Skipping " (playbook/pin-label dir) " (used since it was listed)"))
                :gone nil
                :error (binding [*out* *err*]
                         (println (str "Cannot remove " (playbook/pin-label dir) ": " error)))))
            (println "Prune complete.")
            (when (some #(= :error (:result %)) results)
              (output/exit! 1))))))))

(defn handle-playbooks
  "Dispatcher for playbooks subcommands."
  [args]
  (let [subcommand (first args)]
    (cond
      (or (nil? subcommand) (= subcommand "--help") (= subcommand "-h"))
      (print-playbooks-help)

      (= subcommand "pin")
      (handle-playbooks-pin (vec (rest args)))

      (= subcommand "prune")
      (handle-playbooks-prune (cli/parse-opts (vec (rest args)) {:spec playbooks-prune-spec}))

      :else
      (output/error (str "Unknown playbooks subcommand: " subcommand
                         "\n\nValid subcommands: pin, prune"
                         "\n\nTry: aishell playbooks --help")))))

(defn- ps-row
  "Pure: build the canonical row for one docker container.
   Used by both the JSON path (`format-ps-data`) and the human table
   (`format-container`) so the two stay in lockstep.

   `:bootstrap` is attached upstream by `bootstrap/attach-bootstrap!`
   (one of `:none :pending :ready :failed`); a missing key surfaces as
   `:none` so the JSON shape stays stable when the upstream attach is
   skipped.

   `:ready` is the derived single-signal answer to \"is this container
   running and ready to use?\" — true iff the container is `Up` and
   either has no pre_start (`:none`) or finalized it (`:ready`). The
   `:none`/`:ready` collapse is intentional: from the caller's view,
   both mean \"no readiness work left.\""
  [c]
  (let [status (:status c)
        bootstrap (or (:bootstrap c) :none)]
    {:name (naming/extract-short-name (:name c))
     :fullName (:name c)
     :status status
     :created (:created c)
     :bootstrap bootstrap
     :ready (and (bootstrap/running? status)
                 (contains? #{:none :ready} bootstrap))}))

(defn- bootstrap-cell
  "Render the BOOTSTRAP cell for one human-table row.
   Bare `name` for `:none|:pending|:ready`; capitalized FAILED for emphasis.
   No ANSI color (would break clojure.pprint/print-table width math)."
  [bootstrap]
  (case bootstrap
    :failed "FAILED"
    (name (or bootstrap :none))))

(defn- format-container
  "Format a container row for the human table (uppercase column headers)."
  [c]
  (let [{:keys [name status created bootstrap]} (ps-row c)]
    {:NAME name :STATUS status :CREATED created
     :BOOTSTRAP (bootstrap-cell bootstrap)}))

(defn format-ps-data
  "Build the JSON-shaped data for `aishell ps`.
   Pure: takes the docker container list (vector of maps with
   :name/:status/:created/:bootstrap) and returns a vector of maps
   with :name/:fullName/:status/:created/:bootstrap/:ready keys.
   Empty input yields []."
  [containers]
  (mapv ps-row containers))

(defn handle-ps
  "List all containers for the current project.
   In JSON mode, emits a compact JSON array of
   {name,fullName,status,created,bootstrap,ready}."
  [_]
  (let [project-dir (System/getProperty "user.dir")
        containers (-> (naming/list-project-containers project-dir)
                       bootstrap/attach-bootstrap!)]
    (if output/*json-output*
      (output/emit-json (format-ps-data containers))
      (if (empty? containers)
        (println "No containers found for this project.\n\nTo start a container:\n  aishell claude\n  aishell --name my-session opencode\n\nContainers are project-specific (based on current directory).")
        (do
          (println "Containers for this project:\n")
          (pp/print-table [:NAME :STATUS :CREATED :BOOTSTRAP]
                          (map format-container containers))
          (when (some #(= :failed (:bootstrap %)) containers)
            (println "\nOne or more containers failed pre_start. Run aishell exec <name> cat /tmp/pre-start.log for details."))
          (println "\nTo attach: aishell attach <name>"))))))

(def json-supported-subcommands
  "Subcommands whose JSON path is wired today. Add to this set as
   `volumes list`, `info`, and `check` JSON paths land in their
   respective follow-up tickets (aix-01kr1qpwqxg9, aix-01kr1qqhakrv,
   aix-01kr1qr59100), and update the --json description in `global-spec`
   in lockstep."
  #{"ps"})

(def known-subcommands
  "All recognised aishell subcommands. Used for unknown_command detection.
   The same surface typo suggestions draw from, so a name aishell dispatches
   is a name it can suggest."
  output/known-commands)

(defn classify-json-command
  "Classify the cleaned argv (after --json stripping) for JSON-mode dispatch.

   Returns one of:
     :help        — args contain --help/-h (human help wins over --json)
     :supported   — first token is in Group A, or args request --version
     :unsupported — recognised but non-Group-A command, or no subcommand
     :unknown     — first token is not a known subcommand or flag

   :unknown wins over :unsupported when both could apply."
  [args]
  (let [args (vec args)
        first-arg (first args)]
    (cond
      (some #{"--help" "-h"} args) :help
      (some #{"--version" "-v"} args) :supported
      (nil? first-arg) :unsupported
      (contains? json-supported-subcommands first-arg) :supported
      (contains? known-subcommands first-arg) :unsupported
      :else :unknown)))

(def dispatch-table
  [{:cmds ["setup"] :fn #'handle-setup :spec setup-spec :restrict true}
   {:cmds ["update"] :fn #'handle-update :spec update-spec :restrict true}
   {:cmds [] :spec global-spec :fn handle-default}])

(defn handle-error
  "Handle CLI parsing errors with helpful messages."
  [{:keys [cause option msg]}]
  (case cause
    :restrict
    (do
      (binding [*out* *err*]
        (println (str output/RED "Error:" output/NC " Unknown option: " option))
        (println (str "Try: " output/CYAN "aishell --help" output/NC)))
      (System/exit 1))

    ;; Default
    (output/error msg)))

(def pass-through-harnesses
  "Harness subcommands whose argv (including --json) is forwarded verbatim."
  (set (harness/subcommands)))

(defn- json-error-message [args]
  (if (empty? args)
    "--json requires a supported command (ps, volumes list, info, check, --version)"
    (str "--json is not supported for: " (first args))))

(def ^:private base-image-commands
  "aishell's own subcommands that start a container and so accept
   --base-image. Harness subcommands and the bare default accept it too."
  #{"exec"})

(def ^:private unsafe-docker-args-commands
  "aishell's own subcommands that can start a Sandbox and so accept
   --unsafe-docker-args. Harness subcommands and the bare default accept it
   too."
  #{"exec" "vscode"})

(defn- split-at-separator
  "Split args at the first `--` into [before, from the `--` on]."
  [args]
  (mapv vec (split-with #(not= "--" %) args)))

(defn- do-dispatch* [{:keys [verbose? base-image? unsafe? unsafe-docker-args? args] container-name :name}]
  (let [first-arg (first args)
        own-subcommand? (contains? output/non-harness-commands first-arg)
        launch-opts {:unsafe unsafe? :container-name container-name
                     :base-image base-image? :unsafe-docker-args unsafe-docker-args?}]
    (when (and unsafe-docker-args?
               own-subcommand?
               (not (contains? unsafe-docker-args-commands first-arg)))
      (output/error (str "--unsafe-docker-args only applies to commands that start a Sandbox"
                         " (harness launches, bare aishell, exec, vscode), not '"
                         first-arg "'. Try: aishell --unsafe-docker-args <harness>")))
    (when (and base-image?
               own-subcommand?
               (not (contains? base-image-commands first-arg)))
      (output/error (str "--base-image only applies to harness launches, bare aishell and exec, not '"
                         first-arg "'. Try: aishell --base-image <harness>")))
    ;; Only harness launches and bare aishell read --unsafe and --name; the
    ;; containers exec and vscode start get no --name and skip the
    ;; sensitive-file checks.
    (when own-subcommand?
      (when unsafe?
        (output/error (str "--unsafe only applies to commands that start a harness or shell, not '"
                           first-arg "'. Try: aishell --unsafe <harness>")))
      (when container-name
        (output/error (str "--name only applies to commands that start a harness or shell, not '"
                           first-arg "'. Try: aishell --name " container-name " <harness>"))))
    ;; Check for a newer version, except on help, version and upgrade, which
    ;; would pay the startup delay for nothing. -v means verbose on aishell's
    ;; own subcommands (setup -v, update -v), so -v/--version skips the check
    ;; only when no such subcommand comes first.
    (let [skip? (or (some #{"--help" "-h"} args)
                    (and (not own-subcommand?)
                         (some #{"-v" "--version"} args))
                    (= "upgrade" first-arg))]
      (when-not (or skip? output/*json-output*)
        (update-check/maybe-check-for-update version)))
    ;; Harness pass-through: a harness subcommand launches its Sandbox with
    ;; every remaining arg (including --help, --version) forwarded verbatim.
    (if-let [descriptor (harness/for-subcommand first-arg)]
      (run/run-container (:subcommand descriptor) (vec (rest args)) launch-opts)
      (case first-arg
        "info" (info/run-info (vec (rest args)))
        "check" (check/run-check)
        "exec" (run/run-exec (vec (rest args))
                             (cond-> {:base-image base-image?}
                               unsafe-docker-args? (assoc :unsafe-docker-args true)))
        "ps" (handle-ps nil)
        "volumes" (handle-volumes (vec (rest args)))
        "playbooks" (handle-playbooks (vec (rest args)))
        ("attach" "a") (let [rest-args (vec (rest args))
                             [before-separator _] (split-at-separator rest-args)]
                         (cond
                           (some #{"-h" "--help"} before-separator)
                           (do
                             (println (str output/BOLD "Usage:" output/NC " aishell attach [name] [-- <command> [args...]]"))
                             (println)
                             (println "Attach to a running container (opens bash shell).")
                             (println "The name is optional: with exactly one running container, it is used.")
                             (println "If a command follows '--', it runs first; on exit you drop into the container shell.")
                             (println)
                             (println (str output/BOLD "Options:" output/NC))
                             (println "  -h, --help    Show this help")
                             (println)
                             (println (str output/BOLD "Examples:" output/NC))
                             (println (str "  " output/CYAN "aishell attach" output/NC))
                             (println "      Open bash shell in the only running container")
                             (println)
                             (println (str "  " output/CYAN "aishell attach claude" output/NC))
                             (println "      Open bash shell in the 'claude' container")
                             (println)
                             (println (str "  " output/CYAN "aishell attach shell" output/NC))
                             (println "      Open bash shell in the 'shell' container")
                             (println)
                             (println (str "  " output/CYAN "aishell attach session -- btm" output/NC))
                             (println "      Run 'btm' first; on exit, drop into the container shell")
                             (println)
                             (println (str "  " output/CYAN "aishell attach session -- bash -c \"btm | tee log\"" output/NC))
                             (println "      Use bash -c to opt into shell pipelines")
                             (println)
                             (println (str output/BOLD "Notes:" output/NC))
                             (println "  Use 'aishell ps' to list running containers.")
                             (println "  Without a name, attach errors if zero or several containers are running.")
                             (println "  The container must be running. Start one in another terminal: aishell <harness>"))

                           :else
                           (let [parsed (attach-parse/parse-attach-args rest-args)]
                             (if-let [err (:error parsed)]
                               (output/error err)
                               (attach/attach-to-container (:name parsed)
                                                           :command-argv (:command-argv parsed))))))
        "vscode" (let [{:keys [help? stop?] :as parsed} (vscode/parse-args (rest args))]
                   (cond
                     help? (vscode/print-help)
                     stop? (vscode/stop-vscode)
                     :else (vscode/open-vscode
                            (cond-> (dissoc parsed :help? :stop?)
                              unsafe-docker-args? (assoc :unsafe-docker-args true)))))
        "upgrade" (let [rest-args (vec (rest args))]
                    (cond
                      (some #{"-h" "--help"} rest-args)
                      (do
                        (println (str output/BOLD "Usage:" output/NC " aishell upgrade [VERSION]"))
                        (println)
                        (println "Upgrade aishell to the latest version (or a specific version).")
                        (println)
                        (println (str output/BOLD "Arguments:" output/NC))
                        (println "  VERSION    Target version (e.g., 3.4.0). Defaults to latest.")
                        (println)
                        (println (str output/BOLD "Options:" output/NC))
                        (println "  -h, --help    Show this help")
                        (println)
                        (println (str output/BOLD "Examples:" output/NC))
                        (println (str "  " output/CYAN "aishell upgrade" output/NC "          Upgrade to latest version"))
                        (println (str "  " output/CYAN "aishell upgrade 3.4.0" output/NC "   Upgrade to specific version"))
                        (println (str "  " output/CYAN "aishell upgrade 3.2.0" output/NC "   Downgrade to older version")))

                      :else
                      (let [target-version (first rest-args)]
                        (when target-version
                          (validate-version target-version "aishell"))
                        (upgrade/do-upgrade version target-version))))
        ;; Everything else (setup, update, --help, a typo, no command) goes
        ;; to normal dispatch, where a leading --verbose becomes the
        ;; command's own --verbose. handle-default reports no command as
        ;; ::start-shell, and the shell starts here with the leading flags.
        (when (= ::start-shell
                 (cli/dispatch dispatch-table args
                               (cond-> {:error-fn handle-error :restrict true}
                                 verbose? (assoc :exec-args {:verbose true}))))
          (run/run-container nil [] launch-opts))))))

(defn parse-global-flags
  "Read aishell's global flags from the front of argv, before the subcommand.
   Only that position counts: `aishell --unsafe claude` is aishell's flag,
   `aishell claude --unsafe` belongs to the harness and is forwarded, since
   harnesses own their argv and share flag names with aishell (`--verbose`).

   Returns {:verbose? :base-image? :unsafe? :unsafe-docker-args? :name :args},
   :name nil when absent. :args is the other leading flags (`--json`, `--help`), which
   dispatch reads later, then the subcommand and the rest of argv. A
   pass-through harness moves in front of those flags, so `--json claude`
   forwards --json the way `claude --json` does. Exits 1 through
   output/error when --name has no value or its value starts with `-`."
  [argv]
  (loop [[a & more :as argv] (vec argv)
         flags {:verbose? false :base-image? false :unsafe? false
                :unsafe-docker-args? false :name nil}
         later-flags []]
    (case a
      "--verbose"    (recur more (assoc flags :verbose? true) later-flags)
      "--base-image" (recur more (assoc flags :base-image? true) later-flags)
      "--unsafe"     (recur more (assoc flags :unsafe? true) later-flags)
      "--unsafe-docker-args" (recur more (assoc flags :unsafe-docker-args? true) later-flags)
      "--name"       (if (and (seq more) (not (str/starts-with? (first more) "-")))
                       (recur (rest more) (assoc flags :name (first more)) later-flags)
                       (output/error "--name requires a container name. Try: aishell --name <name> <harness>"))
      (if (and a (str/starts-with? a "-"))
        (recur more flags (conj later-flags a))
        (assoc flags :args (vec (if (contains? pass-through-harnesses a)
                                  (concat [a] later-flags more)
                                  (concat later-flags argv))))))))

(defn- do-dispatch [parsed]
  (binding [output/*verbose* (or (:verbose? parsed) output/*verbose*)]
    (do-dispatch* parsed)))

(def ^:private argv-owning-subcommands
  "Subcommands whose argv belongs to the harness or container command, so
   aishell reads --json only from the flags before them."
  (conj pass-through-harnesses "exec"))

(def ^:private separator-subcommands
  "Subcommands whose argv after `--` belongs to the attached command or the
   `code` CLI."
  #{"attach" "a" "vscode"})

(defn- split-json-scope
  "Split args into [aishell's part, forwarded part] for reading --json.
   When the subcommand is in argv-owning-subcommands, only the flags before
   it are aishell's and the rest is forwarded untouched. When it is in
   separator-subcommands, the args from the first `--` on are forwarded
   untouched. After any other subcommand, or none, all of args is aishell's."
  [args]
  (let [[leading [subcommand & _ :as from-subcommand]] (split-with #(str/starts-with? % "-") args)]
    (cond
      (contains? argv-owning-subcommands subcommand) [(vec leading) (vec from-subcommand)]
      (contains? separator-subcommands subcommand) (split-at-separator args)
      :else [(vec args) []])))

(defn dispatch
  "Parse aishell's global flags and gate --json, then delegate to do-dispatch.

   --json is read here rather than in parse-global-flags because it is also
   valid after aishell's own subcommands (`aishell ps --json`), so it cannot
   be a leading-only flag.

   --json semantics:
   - After a pass-through harness (claude, opencode, etc.) or `exec`, and
     after `--` for `attach` and `vscode`, the flag is forwarded verbatim,
     never consumed. A --json before `exec` or before that `--` is aishell's
     and is refused as unsupported, unless a --help there wins.
   - Otherwise --json is stripped here, and the command is classified:
       :unknown     -> emit unknown_command error and exit 1
       :unsupported -> emit unsupported_json error and exit 1
       :help        -> normal flow with colors (--help wins)
       :supported   -> bind *json-output* and zero out ANSI vars, normal flow"
  [argv]
  (let [{:keys [args] :as parsed} (parse-global-flags argv)
        [own forwarded] (split-json-scope args)
        json-mode? (boolean (some #{"--json"} own))
        own (vec (remove #{"--json"} own))
        args (if json-mode? (into own forwarded) args)
        parsed (assoc parsed :args args)]
    (if json-mode?
      ;; A --help or --version in the forwarded part is the command's, so
      ;; classify on aishell's part plus the first forwarded arg: the `exec`
      ;; that owns the rest, or the `--`.
      (case (classify-json-command (into own (take 1 forwarded)))
        :unknown     (output/emit-error-json
                      (str "Unknown command: " (first args))
                      "unknown_command")
        :unsupported (output/emit-error-json
                      (json-error-message args)
                      "unsupported_json")
        :help        (do-dispatch parsed)
        :supported   (binding [output/*json-output* true
                               output/RED ""
                               output/YELLOW ""
                               output/CYAN ""
                               output/BOLD ""
                               output/NC ""]
                       (do-dispatch parsed)))
      (do-dispatch parsed))))
