(ns aishell.config
  "Per-project configuration loading from YAML.
   Layers the Global config (~/.aishell/config.yaml), the Project config
   (.aishell/config.yaml or its .sandbox/ alias) and the Local config
   (config.local.yaml in the active project config dir)."
  (:require [clj-yaml.core :as yaml]
            [clojure.set]
            [babashka.fs :as fs]
            [clojure.string :as cstr]
            [aishell.util :as util]
            [aishell.harness :as harness]
            [aishell.output :as output]
            [aishell.playbook :as playbook]))

(def known-keys
  "Valid config keys. Unknown keys trigger warning."
  #{:mounts :env :ports :docker_args :pre_start :extends :harness_args :detection :pi_packages :update_check :claude_isolation :claude_shared_paths :resources :security_profile :playbooks})

(def known-harnesses
  "Harness names accepted under `harness_args`, derived from the registry.

   `vscode` is not a Harness and has no descriptor, but its `harness_args` are
   read by the vscode command, so it is added by hand. A known wart, left for a
   future command registry."
  (into #{"vscode"} (map :subcommand) harness/registry))

(defn project-config-path
  "Path to project config: PROJECT_DIR/<active-dir>/config.yaml.
   The active dir (.aishell or .sandbox) is resolved from the filesystem."
  [project-dir]
  (util/project-config-path project-dir))

(defn local-config-path
  "Path to the Local config: PROJECT_DIR/<active-dir>/config.local.yaml."
  [project-dir]
  (util/local-config-path project-dir))

(defn global-config-path
  "Path to global config: ~/.aishell/config.yaml"
  []
  (str (fs/path (util/get-home) ".aishell" "config.yaml")))

(defn normalize-pre-start
  "Normalize pre_start: string passes through, list joins with ' && '.
   Filters empty items from lists. Returns string or nil."
  [pre-start-value]
  (cond
    (nil? pre-start-value) nil
    (string? pre-start-value) pre-start-value
    (sequential? pre-start-value)
    (let [filtered (filter (comp not clojure.string/blank?) (map str pre-start-value))]
      (when (seq filtered)
        (clojure.string/join " && " filtered)))
    :else nil))

(defn normalize-docker-args
  "Normalize docker_args to a vector at load time.
   String splits on whitespace, vector passes through, nil stays nil."
  [docker-args]
  (cond
    (nil? docker-args) nil
    (sequential? docker-args) (vec docker-args)
    (string? docker-args) (when-not (cstr/blank? docker-args)
                            (cstr/split (cstr/trim docker-args) #"\s+"))
    :else nil))

(defn normalize-list
  "Normalize the value of a list-valued key to a vector. A string is one
   entry, never split; a blank string is nil. A list becomes a vector; any
   other value, such as an env map, passes through unchanged."
  [value]
  (cond
    (string? value) (when-not (cstr/blank? value) [value])
    (sequential? value) (vec value)
    :else value))

(defn normalize-harness-arg
  "Convert string to single-element list, pass lists through."
  [arg-val]
  (cond
    (nil? arg-val) []
    (string? arg-val) [arg-val]
    (sequential? arg-val) (vec arg-val)
    :else []))

(defn normalize-harness-args
  "Normalize harness_args map: convert string values to single-element lists."
  [harness-args-map]
  (when harness-args-map
    (into {}
          (map (fn [[k v]] [k (normalize-harness-arg v)])
               harness-args-map))))

(defn validate-harness-names
  "Warn if harness_args names a harness that does not exist."
  [harness-args-map source-path]
  (when harness-args-map
    (let [config-harnesses (set (map name (keys harness-args-map)))
          unknown (clojure.set/difference config-harnesses known-harnesses)]
      (when (seq unknown)
        (output/warn (str "Unknown harness names in " source-path
                          " harness_args: "
                          (clojure.string/join ", " (sort unknown))))))))

(defn validate-detection-config
  "Validate detection config. Warns on invalid severity and missing reason.
   Returns config unchanged."
  [detection-config source-path]
  (when detection-config
    ;; Validate custom_patterns severities
    (when-let [patterns (:custom_patterns detection-config)]
      (doseq [[pattern opts] patterns]
        (when-let [severity (:severity opts)]
          (when-not (contains? #{"high" "medium" "low"} severity)
            (output/warn (str "Invalid severity in " source-path
                              " custom pattern '" pattern "': " severity
                              "\nValid values: high, medium, low"))))))
    ;; Validate allowlist entries must be maps with :path and :reason
    (when-let [allowlist (:allowlist detection-config)]
      (doseq [entry allowlist]
        (cond
          (not (map? entry))
          (output/warn (str "Invalid allowlist entry in " source-path
                            ": must be a map with 'path' and 'reason' keys, got: " (pr-str entry)))
          (not (:path entry))
          (output/warn (str "Missing 'path' in " source-path " allowlist entry: " (pr-str entry)))
          (not (:reason entry))
          (output/warn (str "Missing 'reason' in " source-path
                            " allowlist entry for path: " (:path entry)))))))
  detection-config)

(defn validate-pi-packages
  "Validate pi_packages config. Warns when source-path is not the Global
   config, since pi_packages is global-only.
   Validates entries are non-empty strings. Returns pi-packages unchanged."
  [pi-packages source-path]
  (when pi-packages
    (when (not= source-path (global-config-path))
      (output/warn (str "pi_packages in " source-path " will be ignored.\n"
                        "pi_packages is a global-only setting. Move it to: "
                        (global-config-path))))
    ;; Validate: must be sequential
    (when-not (sequential? pi-packages)
      (output/warn (str "pi_packages in " source-path " must be a list of strings")))
    ;; Validate entries are non-empty strings
    (when (sequential? pi-packages)
      (doseq [entry pi-packages]
        (when (or (not (string? entry)) (clojure.string/blank? entry))
          (output/warn (str "Invalid pi_packages entry in " source-path
                            ": must be a non-empty string, got: " (pr-str entry)))))))
  pi-packages)

(defn validate-claude-isolation
  "Validate claude_isolation value. Warns on an invalid value.
   Returns value unchanged."
  [value source-path]
  (when-not (contains? #{"shared" "project"} value)
    (output/warn (str "Invalid claude_isolation in " source-path ": " value
                      "\nValid values: shared, project")))
  value)

(defn validate-claude-shared-paths
  "Validate claude_shared_paths config. Must be a list of non-empty strings.
   Unlike pi_packages this is a legitimate per-project key, so there is no
   global-only warning. Returns value unchanged. Guard-rail rejection of unsafe
   entries (machine-state collisions, absolute paths, '..' escapes) happens at
   mount-build time in aishell.validation, not here (this checker is advisory)."
  [paths source-path]
  (when-not (sequential? paths)
    (output/warn (str "claude_shared_paths in " source-path " must be a list of strings")))
  (when (sequential? paths)
    (doseq [entry paths]
      (when (or (not (string? entry)) (clojure.string/blank? entry))
        (output/warn (str "Invalid claude_shared_paths entry in " source-path
                          ": must be a non-empty string, got: " (pr-str entry))))))
  paths)

(defn validate-resources
  "Warn on keys under resources other than memory and cpus. Returns resources
   unchanged. The values are checked by aishell.docker.run/build-resource-args,
   which exits on a bad one."
  [resources source-path]
  (when (map? resources)
    (let [unknown (remove #{:memory :cpus} (keys resources))]
      (when (seq unknown)
        (output/warn (str "Unknown resources keys in " source-path ": "
                          (clojure.string/join ", " (map name unknown))
                          "\nValid keys: memory, cpus")))))
  resources)

(defn validate-config
  "Validate config map. Warns on unknown keys and on invalid values of some
   known keys. Returns config unchanged."
  [config source-path]
  (when config
    (let [config-keys (set (keys config))
          unknown (clojure.set/difference config-keys known-keys)]
      (when (seq unknown)
        (output/warn (str "Unknown config keys in " source-path ": "
                          (clojure.string/join ", " (map name unknown))
                          "\nValid keys: mounts, env, ports, docker_args, pre_start, extends, harness_args, detection, pi_packages, update_check, claude_isolation, claude_shared_paths, resources, security_profile, playbooks"))))
    (when-let [harness-args (:harness_args config)]
      (validate-harness-names harness-args source-path))
    (when-let [detection (:detection config)]
      (validate-detection-config detection source-path))
    (when-let [pi-packages (:pi_packages config)]
      (validate-pi-packages pi-packages source-path))
    (when (contains? config :claude_isolation)
      (validate-claude-isolation (:claude_isolation config) source-path))
    (when-let [paths (:claude_shared_paths config)]
      (validate-claude-shared-paths paths source-path))
    (when-let [resources (:resources config)]
      (validate-resources resources source-path))
    (when (and (some? (:playbooks config)) (not (sequential? (:playbooks config))))
      (output/warn (str "playbooks in " source-path " must be a list")))
    (when (and (contains? config :update_check)
               (not= source-path (global-config-path)))
      (output/warn (str "update_check in " source-path " will be ignored.\n"
                        "update_check is a global-only setting. Move it to: "
                        (global-config-path)))))
  config)

(defn merge-harness-args
  "Merge two harness_args maps, concatenating each harness's lists with
   global-args first, so on the command line a project-args entry comes later
   and can override it. Expects each value to be a list already, as
   load-yaml-config leaves it after normalize-harness-args."
  [global-args project-args]
  (merge-with (fn [global-list project-list]
                (vec (concat (or global-list [])
                             (or project-list []))))
              global-args
              project-args))

(defn merge-detection
  "Custom merge for detection config.
   - enabled: project wins (scalar, use contains? for false values)
   - custom_patterns: map merge (project overrides global per-pattern)
   - allowlist: concatenate (both apply, list merge)"
  [global-detection project-detection]
  (let [enabled (cond
                  (contains? project-detection :enabled) (:enabled project-detection)
                  (contains? global-detection :enabled) (:enabled global-detection)
                  :else nil)
        patterns (merge (:custom_patterns global-detection)
                        (:custom_patterns project-detection))
        allowlist (vec (concat (:allowlist global-detection [])
                               (:allowlist project-detection [])))]
    (cond-> {}
      (some? enabled) (assoc :enabled enabled)
      (seq patterns) (assoc :custom_patterns patterns)
      (seq allowlist) (assoc :allowlist allowlist))))

(defn- normalize-env-to-map
  "Normalize env config to map format for merging.
   Array format [\"FOO=bar\" \"BAR\"] becomes {:FOO \"bar\" :BAR nil}.
   Map format passes through unchanged."
  [env]
  (if (map? env)
    env
    (into {}
          (map (fn [entry]
                 (let [s (str entry)
                       idx (cstr/index-of s "=")]
                   (if idx
                     [(keyword (subs s 0 idx)) (subs s (inc idx))]
                     [(keyword s) nil])))
               env))))

(def security-profiles
  "Security profile names, least strict first."
  ["default" "strict"])

(defn- stricter-security-profile
  "The stricter of two security_profile values, either possibly nil. An
   unknown value is returned as it is, so resolve-security-profile refuses it."
  [a b]
  (let [rank (into {} (map-indexed (fn [i p] [p i])) security-profiles)
        unknown? #(and (some? %) (not (contains? rank %)))]
    (cond
      (unknown? b) b
      (unknown? a) a
      (nil? a) b
      (nil? b) a
      :else (max-key rank a b))))

(defn merge-configs
  "Merge global-config and project-config with defined strategy.
   - Lists (mounts, ports, docker_args, pi_packages, claude_shared_paths,
     playbooks):
     concatenate (global + project)
   - Maps (env, resources): shallow merge (project overrides global)
   - Map-of-lists (harness_args): merge keys, concatenate per-key lists
   - Scalars (pre_start, claude_isolation): project replaces global
   - security_profile: the stricter of the two wins, so a project cannot
     relax a global strict; an unknown value wins so the launch refuses it
   - Detection: custom merge (enabled scalar, patterns map merge, allowlist concat)
   - Removes :extends key from result (internal-only)"
  [global-config project-config]
  (let [list-keys #{:mounts :ports :docker_args :pi_packages :claude_shared_paths :playbooks}
        map-keys #{:env}
        map-of-lists-keys #{:harness_args}
        scalar-keys #{:pre_start :claude_isolation}
        ;; Extract detection config before reduce
        global-detection (get global-config :detection)
        project-detection (get project-config :detection)
        merged (reduce
                (fn [acc k]
                  (cond
                    ;; Skip :detection - handled separately after reduce
                    (= k :detection) acc

                    ;; List keys - concatenate
                    (contains? list-keys k)
                    (let [global-val (get global-config k)
                          project-val (get project-config k)]
                      (if (or global-val project-val)
                        (assoc acc k (vec (concat (or global-val []) (or project-val []))))
                        acc))

                    ;; Map keys - normalize to map then shallow merge
                    (contains? map-keys k)
                    (let [global-val (get global-config k)
                          project-val (get project-config k)]
                      (if (or global-val project-val)
                        (assoc acc k (merge (normalize-env-to-map (or global-val {}))
                                            (normalize-env-to-map (or project-val {}))))
                        acc))

                    ;; resources - shallow merge, project keys win
                    (= k :resources)
                    (let [global-val (get global-config k)
                          project-val (get project-config k)]
                      (cond
                        (and (map? global-val) (map? project-val))
                        (assoc acc k (merge global-val project-val))
                        (some? project-val) (assoc acc k project-val)
                        (some? global-val) (assoc acc k global-val)
                        :else acc))

                    ;; Map-of-lists keys - merge keys, concatenate lists
                    (contains? map-of-lists-keys k)
                    (let [global-val (get global-config k)
                          project-val (get project-config k)]
                      (if (or global-val project-val)
                        (assoc acc k (merge-harness-args global-val project-val))
                        acc))

                    (= k :security_profile)
                    (assoc acc k (stricter-security-profile (get global-config k)
                                                            (get project-config k)))

                    ;; Scalar keys - project wins (use contains? to handle false values)
                    (contains? scalar-keys k)
                    (cond
                      (contains? project-config k) (assoc acc k (get project-config k))
                      (contains? global-config k) (assoc acc k (get global-config k))
                      :else acc)

                    :else acc))
                {}
                (clojure.set/union (set (keys global-config)) (set (keys project-config))))
        ;; Merge detection config using custom strategy
        merged-with-detection (if (or global-detection project-detection)
                                (assoc merged :detection
                                       (merge-detection (or global-detection {})
                                                        (or project-detection {})))
                                merged)]
    ;; Remove :extends key from result
    (dissoc merged-with-detection :extends)))

(def ^:private string-entry-keys
  "Top-level keys whose string value is one entry of a list."
  [:mounts :ports :pi_packages :claude_shared_paths :playbooks :env])

(defn- normalize-config-lists
  "Normalize each list-valued key config holds, nested ones included, so a
   string is one entry. A nil harness_args value becomes []."
  [config]
  (let [config (reduce (fn [acc k]
                         (cond-> acc (contains? acc k) (update k normalize-list)))
                       config
                       string-entry-keys)]
    (cond-> config
      (and (map? (:detection config)) (contains? (:detection config) :allowlist))
      (update-in [:detection :allowlist] normalize-list)
      (map? (:harness_args config))
      (update :harness_args normalize-harness-args))))

(def unquoted-port-hint
  "Appended to an error about an integer port mapping. YAML 1.1 reads an
   unquoted HOST:CONTAINER such as 22:22 as an integer."
  "an unquoted 22:22 is read as the number 1342; quote the mapping: \"22:22\"")

(defn- list-value-errors
  "Return one message for each list-valued key in the parsed config at path
   whose value is neither a string, a list nor null (nor a map, for env)."
  [parsed path]
  (let [harness-args (when (map? parsed) (:harness_args parsed))
        detection (when (map? parsed) (:detection parsed))
        entries (concat
                 (when (map? parsed)
                   (for [k (conj string-entry-keys :docker_args)
                         :when (contains? parsed k)]
                     [(name k) k (get parsed k)]))
                 (when (and (map? detection) (contains? detection :allowlist))
                   [["detection.allowlist" :allowlist (:allowlist detection)]])
                 (when (map? harness-args)
                   (for [[h v] harness-args]
                     [(str "harness_args." (if (keyword? h) (subs (str h) 1) h)) :harness_args v])))]
    (for [[label k v] entries
          :when (not (or (nil? v) (string? v) (sequential? v) (and (= k :env) (map? v))))]
      (str label " in " path " must be "
           (case k
             :env "a map, a string or a list of strings"
             :allowlist "a list of allowlist entries"
             "a string or a list of strings")
           ", got " (pr-str v)
           (when (and (= k :ports) (integer? v))
             (str " (" unquoted-port-hint ")"))))))

(defn load-yaml-config
  "Load and parse the YAML config at path, with list-valued keys normalized.
   Returns nil when path does not exist; exits on invalid YAML and on a
   list-valued key holding a number, a boolean or a map (a map is valid for
   env)."
  [path]
  (when (fs/exists? path)
    (let [parsed (try
                   (yaml/parse-string (slurp path))
                   (catch Exception e
                     (output/error (str "Invalid YAML in " path ": " (.getMessage e)))))]
      (when-let [errors (seq (list-value-errors parsed path))]
        (output/error (cstr/join "\n" errors)))
      (try
        (let [parsed (-> parsed
                         normalize-config-lists
                         (validate-config path))
              ;; Global config: relative playbooks anchor at ~/.aishell.
              ;; Project and Local config: global-only keys are dropped.
              parsed (if (= path (global-config-path))
                       (cond-> parsed
                         (contains? parsed :playbooks) (update :playbooks playbook/anchor-global-entries (util/config-dir)))
                       (dissoc parsed :pi_packages :update_check))]
          (cond-> parsed
            (contains? parsed :pre_start) (update :pre_start normalize-pre-start)
            (contains? parsed :docker_args) (update :docker_args normalize-docker-args)))
        (catch Exception e
          (output/error (str "Invalid YAML in " path ": " (.getMessage e))))))))

(defn- load-local-config
  "Load the Local config at path, or nil when it does not exist. It loads as a
   Project config does, except that an extends key is dropped with a warning:
   only the Project config decides whether the Global config applies."
  [path]
  (when-let [parsed (load-yaml-config path)]
    (when (contains? parsed :extends)
      (output/warn (str "extends in " path " will be ignored.\n"
                        "Only the project config decides whether the global config applies.")))
    (dissoc parsed :extends)))

(defn- load-layers
  "Read the three config layers for project-dir and merge them as load-config
   describes. Returns {:config merged :layers [:global :project :local]},
   naming only the layers that applied."
  [project-dir]
  (let [project-config (load-yaml-config (project-config-path project-dir))
        global-config (load-yaml-config (global-config-path))
        local-config (load-local-config (local-config-path project-dir))
        global? (and (some? global-config)
                     (or (nil? project-config)
                         (not= "none" (get project-config :extends "global"))))
        base (cond
               (and project-config global?) (merge-configs global-config project-config)
               project-config (dissoc project-config :extends)
               global? global-config)]
    {:config (if local-config (merge-configs (or base {}) local-config) base)
     :layers (cond-> []
               global? (conj :global)
               project-config (conj :project)
               local-config (conj :local))}))

(defn load-config
  "Load the merged config for project-dir from up to three layers: the Global
   config, the Project config, then the Local config (config.local.yaml in the
   active project config dir).

   - The Project config's extends decides whether the Global config applies:
     'global' (the default) merges the Project config over it with
     merge-configs; 'none' drops it.
   - The Local config merges over the result with merge-configs, so it
     follows the same per-key rules and cannot relax security_profile. It
     applies with or without a Project config.

   Returns nil when no layer exists. The applied layers are on the result's
   metadata; read them with config-layers."
  [project-dir]
  (let [{:keys [config layers]} (load-layers project-dir)]
    (when (seq layers)
      (with-meta config {::layers layers}))))

(defn config-layers
  "Return the layers load-config applied to build config, in order, such as
   [:global :project :local]. nil for a config load-config did not return."
  [config]
  (::layers (meta config)))

(defn layers-label
  "Return the layers load-config applied to build config, joined as --verbose
   prints them, such as \"global + project + local\"."
  [config]
  (cstr/join " + " (map name (config-layers config))))

(defn resolve-claude-isolation
  "Resolve the effective Claude isolation mode from a merged config.
   Returns :project when claude_isolation is \"project\", else :shared
   (the default when the key is absent, nil, or any other value).
   Single source of truth for the mode; the default lives here, not in
   merge-configs."
  [config]
  (if (= "project" (some-> (:claude_isolation config) name))
    :project
    :shared))

(defn- security-profile-name
  "A merged config's security_profile, \"default\" when the key is absent or
   null."
  [config]
  (or (get config :security_profile) "default"))

(defn security-profile-error
  "Why a merged config's security_profile is invalid, or nil when it is
   absent, default or strict."
  [config]
  (let [v (security-profile-name config)]
    (when-not (some #{v} security-profiles)
      (str "Invalid security_profile: " (pr-str v)
           "\nValid values: " (cstr/join ", " security-profiles)))))

(defn resolve-security-profile
  "The Security profile a merged config selects: :strict for strict, else
   :default when the value is default, null or absent. Any other value exits
   1 through output/error, naming the key and the valid values."
  [config]
  (if-let [msg (security-profile-error config)]
    (output/error msg)
    (keyword (security-profile-name config))))
