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

(def known-harnesses
  "Harness names accepted under `harness_args`, derived from the registry.

   `vscode` is not a Harness and has no descriptor, but its `harness_args` are
   read by the vscode command, so it is added by hand. A known wart, left for a
   future command registry."
  (into #{"vscode"} (map :subcommand) harness/registry))

(def unquoted-port-hint
  "Appended to an error about an integer port mapping. YAML 1.1 reads an
   unquoted HOST:CONTAINER such as 22:22 as an integer."
  "an unquoted 22:22 is read as the number 1342; quote the mapping: \"22:22\"")

(def ^:private print-limits
  "How much of a value an error prints: items per list or map, nesting depth,
   and characters. A YAML alias can expand a short file into a huge value."
  {:items 10 :depth 3 :chars 200})

(defn- clip
  "v cut down to the :items of print-limits per list or map and to depth
   levels of nesting, a cut part replaced by ... (yaml-value applies :chars)."
  [v depth]
  (let [{:keys [items]} print-limits
        more? (fn [coll] (> (bounded-count (inc items) coll) items))]
    (cond
      (and (coll? v) (zero? depth)) "..."
      (map? v) (cond-> (apply array-map (mapcat (fn [[k x]] [k (clip x (dec depth))]) (take items v)))
                 (more? v) (assoc "..." "..."))
      (coll? v) (cond-> (mapv #(clip % (dec depth)) (take items v))
                  (more? v) (conj "..."))
      ;; YAML reads an unquoted date such as 2024-01-01 as a timestamp.
      (inst? v) (let [s (str (.toInstant ^java.util.Date v))]
                  (if (cstr/ends-with? s "T00:00:00Z") (subs s 0 10) s))
      :else v)))

(defn- yaml-value
  "v printed as flow-style YAML, the way a config file would write it:
   {a: b}, [[a, b]], 5, abc, \"a\\nb\". Cut to print-limits."
  [v]
  (let [{:keys [depth chars]} print-limits
        ;; Inside a list a multi-line string prints double-quoted, not as a block.
        s (cstr/trim (yaml/generate-string [(clip v depth)]
                                           :dumper-options {:flow-style :flow :width 100000}))
        s (subs s 1 (dec (count s)))]
    (if (> (count s) chars) (str (subs s 0 chars) "...") s)))

(defn- key-label
  "A config key as the user wrote it: a keyword's name, any other key as YAML."
  [k]
  (if (keyword? k) (subs (str k) 1) (yaml-value k)))

(defn- label-text
  "A key path as an error names it. The label holds keys, ::entry for a list
   entry and ::key for a map key: [:mounts ::entry] is \"mounts entry\",
   [:detection :allowlist ::entry :path] is \"path of a detection.allowlist
   entry\", [:env ::key] is \"env key\". A key with a dot in it is quoted."
  [label]
  (let [part (fn [ks] (cstr/join "." (map #(let [s (key-label %)]
                                              (if (cstr/includes? s ".") (str "'" s "'") s))
                                           ks)))
        i (.lastIndexOf ^java.util.List label ::entry)]
    (cond
      (= ::key (peek label)) (str (label-text (pop label)) " key")
      (neg? i) (part label)
      :else (let [owner (str (label-text (subvec label 0 i)) " entry")
                  after (subvec label (inc i))]
              (if (seq after) (str (part after) " of a " owner) owner)))))

;; A shape is a map whose :check, (fn [v label path]), returns
;; {:errors [...] :warnings [...]} for one value: label is the value's key
;; path, as label-text takes it, and path is the config file. check-shape
;; skips a null value, which is no value, unless the shape sets :refuse-nil.

(defn- check-shape [shape v label path]
  (if (and (nil? v) (not (:refuse-nil shape)))
    {}
    ((:check shape) v label path)))

(defn- shape-error
  "{:errors [message]} for value v at label in the file at path, which must
   be desc. hint, or for a timestamp a reminder to quote the date, is appended
   in parentheses. An empty label names the file alone."
  [label path desc v & [hint]]
  (let [hint (or hint (when (inst? v) "YAML reads an unquoted date as a timestamp; quote it"))]
    {:errors [(str (if (empty? label) path (str (label-text label) " in " path))
                   " must be " desc ", got " (yaml-value v)
                   (when hint (str " (" hint ")")))]}))

(defn- merge-problems [results]
  {:errors (vec (mapcat :errors results))
   :warnings (vec (mapcat :warnings results))})

(defn- leaf
  "A shape whose value must satisfy pred, described as desc. opts: :refuse-nil,
   and :hint, (fn [v]) returning text appended to the error or nil."
  [desc pred & {:keys [refuse-nil hint]}]
  {:refuse-nil refuse-nil
   :check (fn [v label path]
            (if (pred v)
              {}
              (shape-error label path desc v (when hint (hint v)))))})

(defn- scalar? [v]
  (or (string? v) (number? v) (boolean? v)))

(def ^:private scalar-entry
  "A list entry that counts as a string: a number or boolean passes too."
  (leaf "a string" scalar? :refuse-nil true))

(def ^:private non-empty-string-entry
  "A list entry that must name something: a number or boolean passes, a blank
   string is refused."
  (leaf "a non-empty string" #(and (scalar? %) (not (cstr/blank? (str %)))) :refuse-nil true))

(defn- entries
  "A list-valued key: a string, one entry, or a list whose every entry has
   entry-shape. A blank string passes unchecked. desc describes the whole
   value; hint is passed to leaf for a value that is not a string or a list."
  [desc entry-shape & {:keys [hint]}]
  (let [bad (leaf desc (constantly false) :hint hint)]
    {:check (fn [v label path]
              (let [entry-label (conj label ::entry)]
                (cond
                  (string? v) (if (cstr/blank? v) {} (check-shape entry-shape v entry-label path))
                  (sequential? v) (merge-problems (map #(check-shape entry-shape % entry-label path) v))
                  :else ((:check bad) v label path))))}))

(defn- keyed
  "A map with the known fields, a vector of [key shape], each checked under
   its own label. An unknown key warns; a key in required that is missing or
   null is refused with desc. unknown-name names the map in the warning."
  [desc fields & {:keys [required unknown-name refuse-nil]}]
  (let [field-map (into {} fields)]
    {:refuse-nil refuse-nil
     :check (fn [v label path]
              (if-not (map? v)
                (shape-error label path desc v)
                (let [unknown (remove #(contains? field-map %) (keys v))
                      missing (remove #(some? (get v %)) required)]
                  (merge-problems
                   (concat
                    (when (seq missing) [(shape-error label path desc v)])
                    (for [[k shape] fields :when (contains? v k)]
                      (check-shape shape (get v k) (conj label k) path))
                    (when (seq unknown)
                      [{:warnings [(str "Unknown " (or unknown-name (str (label-text label) " keys")) " in " path ": "
                                        (cstr/join ", " (map key-label unknown))
                                        "\nValid keys: " (cstr/join ", " (map (comp name first) fields)))]}]))))))}))

(defn- map-of
  "A map whose every value has val-shape. Its keys are free unless key-shape
   is given, which checks each key."
  [desc val-shape & {:keys [key-shape]}]
  {:check (fn [v label path]
            (if-not (map? v)
              (shape-error label path desc v)
              (merge-problems
               (for [[k fv] v]
                 (merge-problems
                  [(when key-shape (check-shape key-shape k (conj label ::key) path))
                   (check-shape val-shape fv (conj label k) path)])))))})

(defn- alt
  "A value checked by the shape of the first [pred shape] whose pred it
   satisfies (a nil shape accepts it), else refused with desc."
  [desc & {:keys [refuse-nil choices]}]
  {:refuse-nil refuse-nil
   :check (fn [v label path]
            (if-let [[_ shape] (first (filter #((first %) v) choices))]
              (if shape (check-shape shape v label path) {})
              (shape-error label path desc v)))})

(def ^:private string-list
  (entries "a string or a list of strings" scalar-entry))

(def ^:private config-fields
  "The shape of each top-level config key. The unknown-key warning lists the
   valid keys in this order. Only shapes are checked here: unsafe
   claude_shared_paths entries are refused at mount time by
   aishell.validation, and resources values by
   aishell.docker.run/build-resource-args."
  [[:mounts string-list]
   [:env (alt "a map, a string or a list of strings"
              :choices [[map? (map-of "a map" (leaf "a string, number, boolean or null" scalar?)
                                      :key-shape (leaf "a variable name" keyword? :refuse-nil true
                                                       :hint #(when (boolean? %)
                                                                "YAML reads an unquoted yes, no, on or off as true or false; quote it")))]
                        [#(or (string? %) (sequential? %)) string-list]])]
   [:ports (entries "a string or a list of strings" scalar-entry
                        :hint #(when (integer? %) unquoted-port-hint))]
   [:docker_args string-list]
   [:pre_start string-list]
   [:extends (leaf "global or none" #{"global" "none"})]
   [:harness_args (map-of "a map of Harness names to arguments" string-list)]
   [:detection (keyed "a map"
                      [[:enabled (leaf "true or false" boolean?)]
                       [:custom_patterns
                        (map-of "a map of glob to severity"
                                (alt "a severity string or a map"
                                     :refuse-nil true
                                     :choices [[string? nil]
                                               [map? (keyed "a map"
                                                            [[:severity (leaf "a string" string?)]
                                                             [:reason (leaf "a string" scalar?)]
                                                             [:description (leaf "a string" scalar?)]])]]))]
                       [:allowlist (entries "a list of allowlist entries"
                                                (keyed "a map with path and reason"
                                                       [[:path (leaf "a string" string?)]
                                                        [:reason (leaf "a string" scalar?)]]
                                                       :required [:path]
                                                       :refuse-nil true))]])]
   [:pi_packages (entries "a string or a list of strings" non-empty-string-entry)]
   [:update_check (alt "true, false or a map"
                       :choices [[boolean? nil]
                                 [map? (keyed "a map"
                                              [[:enabled (leaf "true or false" boolean?)]
                                               [:interval_days (leaf "a number" number?)]])]])]
   [:claude_isolation (leaf "a string" string?)]
   [:claude_shared_paths (entries "a string or a list of strings" non-empty-string-entry)]
   [:resources (keyed "a map"
                      [[:memory (leaf "a string or an integer" #(or (string? %) (integer? %)))]
                       [:cpus (leaf "a string or a number" #(or (string? %) (number? %)))]])]
   [:security_profile (leaf "a string" string?)]
   [:playbooks (leaf "a string or a list of strings" #(or (string? %) (sequential? %)))]])

(def ^:private config-shape
  (keyed "a map of settings" config-fields :unknown-name "config keys"))

(def known-keys
  "Valid top-level config keys, taken from config-fields."
  (set (map first config-fields)))

(defn- shape-problems
  "{:errors [...] :warnings [...]} for the parsed config at path checked
   against config-shape: an error for each value of the wrong shape, a warning
   for each unknown key at any level."
  [parsed path]
  (check-shape config-shape parsed [] path))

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
    (let [config-harnesses (set (map key-label (keys harness-args-map)))
          unknown (clojure.set/difference config-harnesses known-harnesses)]
      (when (seq unknown)
        (output/warn (str "Unknown harness names in " source-path
                          " harness_args: "
                          (clojure.string/join ", " (sort unknown))))))))

(defn validate-detection-config
  "Warn on a custom pattern severity other than high, medium or low, in either
   form, and on an allowlist entry without a reason. Returns config unchanged."
  [detection-config source-path]
  (when detection-config
    (doseq [[pattern opts] (:custom_patterns detection-config)
            :let [severity (if (map? opts) (:severity opts) opts)]
            :when (and (some? severity) (not (contains? #{"high" "medium" "low"} severity)))]
      (output/warn (str "Invalid severity in " source-path
                        " custom pattern '" (key-label pattern) "': " severity
                        "\nValid values: high, medium, low")))
    (doseq [entry (:allowlist detection-config)
            :when (not (:reason entry))]
      (output/warn (str "Missing 'reason' in " source-path
                        " allowlist entry for path: " (:path entry)))))
  detection-config)

(defn validate-pi-packages
  "Warn when pi_packages is set outside the Global config, since it is
   global-only. Returns pi-packages unchanged."
  [pi-packages source-path]
  (when (and pi-packages (not= source-path (global-config-path)))
    (output/warn (str "pi_packages in " source-path " will be ignored.\n"
                      "pi_packages is a global-only setting. Move it to: "
                      (global-config-path))))
  pi-packages)

(defn validate-claude-isolation
  "Validate claude_isolation value. Warns on an invalid value.
   Returns value unchanged."
  [value source-path]
  (when-not (contains? #{"shared" "project"} value)
    (output/warn (str "Invalid claude_isolation in " source-path ": " value
                      "\nValid values: shared, project")))
  value)

(defn validate-config
  "Warn on unknown keys at any level and on invalid values of some known
   keys. Returns config unchanged."
  [config source-path]
  (when config
    (run! output/warn (:warnings (shape-problems config source-path)))
    (when-let [harness-args (:harness_args config)]
      (validate-harness-names harness-args source-path))
    (when-let [detection (:detection config)]
      (validate-detection-config detection source-path))
    (when-let [pi-packages (:pi_packages config)]
      (validate-pi-packages pi-packages source-path))
    (when (some? (:claude_isolation config))
      (validate-claude-isolation (:claude_isolation config) source-path))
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
   string is one entry. A nil harness_args value becomes [], a number or
   boolean pi_packages or claude_shared_paths entry becomes a string, and a
   detection key set to null is dropped, so a null enabled leaves detection on."
  [config]
  (let [config (reduce (fn [acc k]
                         (cond-> acc (contains? acc k) (update k normalize-list)))
                       config
                       string-entry-keys)]
    (cond-> config
      (sequential? (:pi_packages config)) (update :pi_packages #(mapv str %))
      (sequential? (:claude_shared_paths config)) (update :claude_shared_paths #(mapv str %))
      (map? (:detection config))
      (update :detection #(into {} (remove (comp nil? val)) %))
      (and (map? (:detection config)) (contains? (:detection config) :allowlist))
      (update-in [:detection :allowlist] normalize-list)
      (map? (:harness_args config))
      (update :harness_args normalize-harness-args))))

(defn load-yaml-config
  "Load and parse the YAML config at path, with list-valued keys normalized.
   Returns nil when path does not exist; exits on invalid YAML, on a file that
   is not a map of settings, and on a value of the wrong shape for its key, at
   any level (see config-shape)."
  [path]
  (when (fs/exists? path)
    (let [parsed (try
                   (yaml/parse-string (slurp path))
                   (catch Exception e
                     (output/error (str "Invalid YAML in " path ": " (.getMessage e)))))]
      (when-let [errors (seq (:errors (shape-problems parsed path)))]
        (output/error (cstr/join "\n" errors)))
      (try
        (let [parsed (-> parsed
                         (validate-config path)
                         normalize-config-lists)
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
   naming only the layers that applied. The Global config is not read when
   the Project config says extends: none, so an error in it cannot stop
   that project."
  [project-dir]
  (let [project-config (load-yaml-config (project-config-path project-dir))
        global-config (when-not (= "none" (get project-config :extends "global"))
                        (load-yaml-config (global-config-path)))
        local-config (load-local-config (local-config-path project-dir))
        global? (some? global-config)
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

(defn load-start-config
  "Load the config as load-config does, for a start that applies it to a
   Sandbox. When the Local config applied, print one stderr line naming its
   path: the Sandbox can write that git-ignored file, and nothing else on a
   start would show it was read. Silent in JSON mode."
  [project-dir]
  (let [config (load-config project-dir)]
    (when (and (some #{:local} (config-layers config))
               (not output/*json-output*))
      (binding [*out* *err*]
        (println (str "Applying local config: " (local-config-path project-dir)))))
    config))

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
