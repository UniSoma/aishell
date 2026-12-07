(ns aishell.docker.run
  "Docker run argument construction.
   Builds the full docker run command vector from config and runtime info."
  (:require [babashka.process :as p]
            [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [aishell.util :as util]
            [aishell.output :as output]
            [aishell.docker.naming :as naming]
            [aishell.validation :as validation]
            [aishell.config :as cfg]
            [aishell.harness :as harness]
            [aishell.playbook :as playbook]
            [aishell.docker.volume :as vol])
  (:import [java.nio ByteBuffer]
           [java.nio.channels FileChannel]
           [java.nio.file Files OpenOption StandardOpenOption]
           [java.io StringReader]
           [java.util Arrays]))

(defn read-git-identity
  "Read git identity from host configuration.
   Returns {:name \"...\" :email \"...\"} with nil values if not set."
  [project-dir]
  (letfn [(git-config [key]
            (try
              (let [{:keys [exit out]}
                    (p/shell {:out :string :err :string :continue true :dir project-dir}
                             "git" "config" key)]
                (when (zero? exit)
                  (let [val (str/trim out)]
                    (when-not (str/blank? val) val))))
              (catch Exception _ nil)))]
    {:name (git-config "user.name")
     :email (git-config "user.email")}))

(defn- detect-worktree-git-dir
  "Detect if project-dir is inside a git worktree.
   Returns the git common directory path that needs mounting, or nil
   if not a worktree, not a git repository, or on Windows.

   In a worktree, .git is a file pointing to <main>/.git/worktrees/<name>.
   Git needs access to the main repo's .git directory for objects, refs, etc.
   We use 'git rev-parse --git-common-dir' to reliably find the shared .git path."
  [project-dir]
  ;; Windows worktrees in Linux containers have fundamental path incompatibilities
  (when-not (fs/windows?)
    (try
      (let [{:keys [exit out]}
            (p/shell {:out :string :err :string :continue true :dir project-dir}
                     "git" "rev-parse" "--git-common-dir")]
        (when (zero? exit)
          (let [common-dir (str/trim out)
                ;; Make absolute without resolving symlinks (for mounting)
                common-dir-abs (str (fs/normalize
                                     (if (fs/relative? common-dir)
                                       (fs/path project-dir common-dir)
                                       common-dir)))
                ;; Canonicalize both for accurate comparison only
                common-dir-real (str (fs/canonicalize common-dir-abs))
                project-dir-real (str (fs/canonicalize project-dir))]
            ;; Path-segment-aware check: is the git common dir outside the project mount?
            ;; fs/starts-with? delegates to java.nio.file.Path#startsWith (segment-aware),
            ;; so /repo2 does NOT match /repo — unlike string prefix checks.
            (when-not (fs/starts-with? common-dir-real project-dir-real)
              ;; Return the non-canonical absolute path for mounting.
              ;; This preserves symlinks so git's gitdir pointer resolves correctly.
              common-dir-abs))))
      (catch Exception _ nil))))

(defn- get-uid []
  (if (fs/windows?)
    "1000"
    (-> (p/shell {:out :string} "id" "-u") :out str/trim)))

(defn- get-gid []
  (if (fs/windows?)
    "1000"
    (-> (p/shell {:out :string} "id" "-g") :out str/trim)))

(defn- normalize-mount-source
  "Normalize mount source path for Docker Desktop.
   On Windows: converts backslashes to forward slashes.
   On Unix: no-op."
  [source-path]
  (if (fs/windows?)
    (fs/unixify source-path)
    source-path))

(defn- build-mount-args
  "Build -v flags from mounts config.
   Supports:
   - source-only: ~/.ssh (same path on Unix, /home/developer/<name> on Windows)
   - source:dest: /host/path:/container/path (trust user's dest)
   Expands ~ and $HOME in source paths, and a ~ alone or before / or : in
   dest to the container home. Warns if source doesn't exist.
   Normalizes source paths for Docker Desktop on Windows."
  [mounts]
  (when (seq mounts)
    (->> mounts
         (mapcat
          (fn [mount]
            (let [mount-str (str mount)
                  [source dest] (util/parse-mount-string mount-str)
                  source (util/expand-path source)
                  dest (util/mount-dest source dest)]
              (if (fs/exists? source)
                ["-v" (str (normalize-mount-source source) ":" dest)]
                (do
                  (output/warn (str "Mount source does not exist: " source))
                  []))))))))

(defn- parse-env-string
  "Parse env string 'KEY=value' or 'KEY' (passthrough).
   Returns [key value] where value is nil for passthrough."
  [s]
  (let [s (str s)]
    (if-let [idx (str/index-of s "=")]
      [(subs s 0 idx) (subs s (inc idx))]
      [s nil])))

(defn- build-env-args
  "Build -e flags from env config.

   Supports two YAML formats:
   1. Map format:
      env:
        FOO: bar        # literal
        BAR:            # passthrough from host
   2. Array format:
      env:
        - FOO=bar       # literal
        - BAR           # passthrough from host

   Skips passthrough vars not set on host with warning."
  [env]
  (when (seq env)
    (let [entries (if (map? env)
                    ;; Map format: {:FOO "bar" :BAR nil}
                    (map (fn [[k v]] [(name k) v]) env)
                    ;; Array format: ["FOO=bar" "BAR"]
                    (map parse-env-string env))]
      (->> entries
           (mapcat
            (fn [[key-name value]]
              (if (nil? value)
                 ;; Passthrough: only add if set on host
                (if (System/getenv key-name)
                  ["-e" key-name]
                  (do
                    (output/warn (str "Skipping unset host variable: " key-name))
                    []))
                 ;; Literal value (expand $HOME, $UID, $GID, $USER)
                ["-e" (str key-name "=" (util/expand-vars value))])))))))

(def port-pattern
  "Valid port format: [IP:]HOST:CONTAINER[/PROTOCOL]"
  #"^((\d{1,3}\.){3}\d{1,3}:)?\d+:\d+(/[a-z]+)?$")

(defn- unresolved-port-var-message
  [entry {:keys [var reason]}]
  (str "Port mapping \"" entry "\" uses "
       (case reason
         :unset (str "${" var "}, which is not set")
         :empty (str "${" var "}, which is empty")
         :empty-default (str "${" var ":-}, an empty default, and " var " is not set or empty"))))

(defn- build-port-args
  "Build -p flags from ports config.

   Expands ${VAR} and ${VAR:-default} in each entry from env (the host
   environment by default), then validates the format:
   HOST:CONTAINER or IP:HOST:CONTAINER
   Examples: 8080:80, 127.0.0.1:8080:80, 8080:80/udp"
  ([ports] (build-port-args ports (System/getenv)))
  ([ports env]
   (when (seq ports)
     (->> ports
          (mapcat
           (fn [port]
             (let [entry (str port)
                   {:keys [value error]} (util/expand-env-refs entry env)]
               (cond
                 error
                 (output/error (unresolved-port-var-message entry error))

                 (re-matches port-pattern value)
                 ["-p" value]

                 :else
                 (output/error (str "Invalid port mapping: " value
                                    (when (not= value entry)
                                      (str "\n  (from \"" entry "\")"))
                                    "\nExpected format: HOST_PORT:CONTAINER_PORT or IP:HOST_PORT:CONTAINER_PORT"
                                    "\nExamples: 8080:80, 127.0.0.1:8080:80, 8080:80/udp"
                                    (when (integer? port)
                                      (str "\nNote: " cfg/unquoted-port-hint))))))))))))

(def ^:private memory-pattern
  "The memory sizes aishell accepts, a subset of Docker's client grammar
   (go-units RAMInBytes): digits with an optional decimal part, an optional
   space, then either `b` or one of `k m g t p` followed by nothing, `b` or
   `ib`, in any case. A bare number is bytes. Every suffix go-units refuses
   is refused here too; forms such as `.5g` that it also takes are not."
  #"^(\d+(?:\.\d+)?) ?(?i:(b)|([kmgtp])(?:i?b)?)?$")

(def ^:private memory-multipliers
  {"k" 1024 "m" (* 1024 1024) "g" (* 1024 1024 1024)
   "t" (* 1024 1024 1024 1024) "p" (* 1024 1024 1024 1024 1024)})

(def ^:private cpus-pattern
  "A decimal number with at most 9 fractional digits, the precision Docker
   accepts for --cpus."
  #"^\d+(\.\d{1,9})?$")

(defn- resource-error [k value expected]
  (output/error (str "Invalid resources." (name k) ": " (pr-str value)
                     "\nExpected " expected)))

(defn- check-memory [value]
  (let [s (when (or (string? value) (integer? value)) (str value))
        [_ number _ unit] (when s (re-matches memory-pattern s))
        multiplier (get memory-multipliers (some-> unit str/lower-case) 1)]
    ;; Docker truncates the size to whole bytes, and reads 0 as no limit.
    (if (and number (>= (* (bigdec number) multiplier) 1))
      s
      (resource-error :memory value
                      "a size above zero such as 512m, 8g, 1.5G or 8GiB, or a byte count"))))

(defn- check-cpus [value]
  (let [s (cond
            (string? value) value
            (integer? value) (str value)
            (number? value) (.toPlainString (bigdec value)))]
    (if (and s (re-matches cpus-pattern s) (pos? (bigdec s)))
      s
      (resource-error :cpus value
                      "a number above zero with at most 9 decimal places, such as 4 or 1.5"))))

(defn build-resource-args
  "Build --memory and --cpus flags from the resources config map.

   Each key is optional and an absent key adds no flag: aishell sets no cap of
   its own (ADR 0006). The value goes to docker as written, numbers
   stringified. A value Docker's client would refuse exits 1 through
   output/error, naming the key; limits that depend on the host, such as the
   daemon's memory floor, are left to Docker.
   Example: {:memory \"8g\" :cpus 4} => [\"--memory\" \"8g\" \"--cpus\" \"4\"]"
  [resources]
  (cond
    (nil? resources) []

    (not (map? resources))
    (output/error (str "Invalid resources: " (pr-str resources)
                       "\nExpected a map with memory and/or cpus"))

    :else
    (cond-> []
      (some? (:memory resources)) (into ["--memory" (check-memory (:memory resources))])
      (some? (:cpus resources)) (into ["--cpus" (check-cpus (:cpus resources))]))))

(def ^:private strict-capabilities
  "The capabilities the entrypoint's root-then-gosu sequence needs (usermod,
   chown, gosu), the only ones strict keeps (ADR 0006)."
  ["CHOWN" "SETUID" "SETGID" "FOWNER" "DAC_OVERRIDE"])

(defn build-security-args
  "Build the docker run flags a Security profile adds: both profiles cap the
   process count; :strict also turns off privilege escalation and drops every
   capability except strict-capabilities."
  [profile]
  (cond-> ["--pids-limit" "4096"]
    (= :strict profile)
    (into (concat ["--security-opt" "no-new-privileges" "--cap-drop" "ALL"]
                  (mapcat (fn [cap] ["--cap-add" cap]) strict-capabilities)))))

(defn- tokenize-docker-args
  "Tokenize docker_args into individual args.
   Accepts string (splits on whitespace) or vector (returns as-is).
   Complex quoting in strings not supported (documented limitation)."
  [docker-args]
  (cond
    (sequential? docker-args) (vec docker-args)
    (and docker-args (not (str/blank? docker-args)))
    (str/split (str/trim docker-args) #"\s+")
    :else nil))

(defn- docker-arg-tokens
  "The config's docker_args as docker run receives them: tokenized, with
   variables expanded."
  [config]
  (mapv util/expand-vars (tokenize-docker-args (:docker_args config))))

(defn- config-env-names
  "The variable name of each config env entry, in map, list or single-string
   form, as Docker reads it."
  [env]
  (cond
    (map? env) (map (comp validation/env-name name) (keys env))
    (string? env) [(validation/env-name env)]
    :else (map validation/env-name env)))

(defn refused-entries
  "The config's docker_args, mounts and env entries a Sandbox may not start
   with (see validation/refused-entries), read as a launch reads them:
   docker_args tokenized and expanded, mounts reduced to their expanded host
   source and their container destination, env to its variable names."
  [config]
  (let [mounts (map str (:mounts config))]
    (validation/refused-entries
     {:docker-args (docker-arg-tokens config)
      :mount-sources (map #(util/expand-path (first (util/parse-mount-string %))) mounts)
      :mount-destinations (map (fn [entry]
                                 (let [[source dest] (util/parse-mount-string entry)
                                       dest (util/mount-dest (util/expand-path source) dest)]
                                   [entry (first (str/split dest #":"))]))
                               mounts)
      :env-names (config-env-names (:env config))})))

(defn- build-harness-volume-args
  "Build -v flag for harness volume mount.
   Mounts volume read-only at /tools (immutable toolchain) unless pi_packages
   are configured, in which case RW is needed for pi's runtime package manager.
   Returns empty vector if volume-name is nil."
  [volume-name config]
  (if volume-name
    (let [has-pi-packages? (seq (:pi_packages config))
          suffix (if has-pi-packages? "" ":ro")]
      ["-v" (str volume-name ":/tools" suffix)])
    []))

(defn- build-harness-env-args
  "Build -e flags for harness tool PATH/NODE_PATH configuration.
   These are always added when a harness volume is mounted.
   The entrypoint also handles PATH setup, but these ensure
   the environment is correct even for non-bash entry points."
  [volume-name]
  (if volume-name
    ["-e" "HARNESS_VOLUME=true"
     "-e" "NPM_CONFIG_PREFIX=/tools/npm"]
    []))

(defn- build-harness-alias-env-args
  "Build -e flags for harness aliases inside the container.
   Passes full command strings so the entrypoint can create shell aliases.
   The argv comes from the registry's interpreter, the same one the container
   launch path uses, so an alias cannot drift from `aishell <harness>`.
   `playbook-dir` is the Claude --add-dir folder, or nil without Playbook
   Skills."
  [config state playbook-dir]
  (let [harness-args (get config :harness_args {})
        skip-perms? (harness/skip-permissions?
                     (System/getenv harness/skip-permissions-env-var))]
    (->> (harness/alias-emitters)
         (keep (fn [{:keys [id subcommand state-key] :as descriptor}]
                 (when (get state state-key)
                   (let [argv (harness/launch-argv descriptor
                                                   {:skip-permissions? skip-perms?
                                                    :playbook-dir playbook-dir
                                                    :default-args (get harness-args id [])})]
                     (when (or (get-in descriptor [:alias :always?]) (next argv))
                       ["-e" (str "HARNESS_ALIAS_" (str/upper-case subcommand)
                                  "=" (str/join " " argv))])))))
         (apply concat)
         vec)))

(def harness-config-dirs
  "Config directories required by each harness, keyed by setup-state flag and
   derived from the registry's descriptors. For lookup only: past eight entries
   a map stops keeping insertion order, so build-harness-config-mounts walks
   the registry instead."
  (into {}
        (keep (fn [{:keys [state-key config-paths]}]
                (when (seq config-paths)
                  [state-key (mapv :path config-paths)])))
        harness/registry))

(def ^:private harness-config-files
  "Entries in harness-config-dirs that are files, not directories.
   Created as seeded files (not directories) when absent on the host."
  (into #{}
        (comp (mapcat :config-paths)
              (filter #(= :file (:type %)))
              (map :path))
        harness/registry))

(defn- ensure-harness-config-paths!
  "Create harness config directories and files on host if they don't exist.
   Ensures bind mounts work for first-time harness users — without a host
   path to mount, a harness would write config (e.g. login credentials) only
   inside the container, losing it when the container is removed.
   File entries (e.g. .claude.json) are seeded with an empty JSON object so
   the harness doesn't choke on a zero-byte file."
  [config-entries home]
  (doseq [components config-entries]
    (let [path (str (apply fs/path home components))]
      (if (harness-config-files components)
        (when-not (fs/exists? path)
          (util/ensure-dir (str (fs/parent path)))
          (spit path "{}\n"))
        (util/ensure-dir path)))))

(def claude-share-allowlist
  "Built-in share allowlist mounted on top of the per-project dot-claude dir in
   Claude project-isolation mode. Each entry:
     :rel  path components relative to ~/.claude
     :type :dir or :file
     :seed how a missing host source should be created. Core only mounts
           sources that already exist and ignores :seed; it is the contract the
           bootstrapping ticket reads:
             :dir   -> create the directory
             \"{}\"   -> seed a JSON object file
             :empty -> seed an empty file
             :never -> never create (mount only when present)
   Config dirs and files are shared so config stays identical across sandboxes;
   projects/ and history.jsonl are Claude project data, shared so sessions
   started before the flip stay resumable."
  [{:rel ["skills"] :type :dir :seed :dir}
   {:rel ["agents"] :type :dir :seed :dir}
   {:rel ["commands"] :type :dir :seed :dir}
   {:rel ["hooks"] :type :dir :seed :dir}
   {:rel ["plugins"] :type :dir :seed :dir}
   {:rel ["projects"] :type :dir :seed :dir}
   {:rel ["CLAUDE.md"] :type :file :seed :empty}
   {:rel ["settings.json"] :type :file :seed "{}"}
   {:rel ["history.jsonl"] :type :file :seed :never}
   {:rel [".credentials.json"] :type :file :seed :never}])

(defn allowlist-entry->mount
  "Build a -v arg pair mounting one allowlist entry from the host ~/.claude onto
   the same relative path under the container ~/.claude. Preserves the Windows
   unixify mapping used by build-harness-config-mounts. Returns
   [\"-v\" \"src:dst\"] or nil when the host source is absent."
  [entry host-claude-dir container-claude-dir]
  (let [src (str (apply fs/path host-claude-dir (:rel entry)))]
    (when (fs/exists? src)
      (let [dst (if (fs/windows?)
                  (fs/unixify (str (apply fs/path container-claude-dir (:rel entry))))
                  (str (apply fs/path container-claude-dir (:rel entry))))]
        ["-v" (str (normalize-mount-source src) ":" dst)]))))

(defn- ensure-allowlist-source!
  "Pre-create a missing host source for one allowlist entry so Docker binds an
   existing path of the correct kind. Without this a missing single-file mount
   (settings.json, CLAUDE.md) would be manufactured by Docker as a directory.
   Extends the ensure-harness-config-paths! discipline; existing sources are
   left untouched. Reads the entry :seed contract:
     :dir   -> create the directory
     \"{}\"   -> ensure parent, seed a JSON object file
     :empty -> ensure parent, seed an empty file
     :never -> do nothing (mount only when present; e.g. .credentials.json)"
  [entry host-claude-dir]
  (let [path (str (apply fs/path host-claude-dir (:rel entry)))]
    (when-not (fs/exists? path)
      (case (:seed entry)
        :dir (util/ensure-dir path)
        "{}" (do (util/ensure-dir (str (fs/parent path)))
                 (spit path "{}\n"))
        :empty (do (util/ensure-dir (str (fs/parent path)))
                   (spit path ""))
        nil))))

(defn- promote-credentials!
  "Promote a project-local Claude login up to the host so it is shared across
   sandboxes. Copies dot-claude/.credentials.json to host ~/.claude/.credentials.json
   only when the host file is absent; idempotent, and never clobbers an existing
   host login. Copy direction is project-state -> host."
  [project-dir]
  (let [host-creds (str (fs/path (util/get-home) ".claude" ".credentials.json"))
        proj-creds (str (fs/path (naming/claude-dot-claude-dir project-dir) ".credentials.json"))]
    (when (and (not (fs/exists? host-creds))
               (fs/exists? proj-creds))
      (util/ensure-dir (str (fs/parent host-creds)))
      (fs/copy proj-creds host-creds))))

(defn- shared-path->rel
  "Split a claude_shared_paths entry into path components relative to ~/.claude.
   Accepts either separator; drops blank segments."
  [entry]
  (->> (str/split (str/replace (str entry) "\\" "/") #"/")
       (remove str/blank?)
       vec))

(defn- infer-shared-entry-type
  "Infer whether a user share entry is a :dir or :file. Prefers the host source
   kind when it exists; otherwise falls back to the documented rule — a final
   segment containing '.' is treated as a file, everything else as a directory.
   Getting this right keeps Docker from manufacturing a directory at a file path."
  [rel host-claude-dir]
  (let [src (str (apply fs/path host-claude-dir rel))]
    (cond
      (fs/directory? src) :dir
      (fs/exists? src) :file
      (str/includes? (last rel) ".") :file
      :else :dir)))

(defn- user-share-entries
  "Turn config :claude_shared_paths into allowlist entry maps of the same shape
   as claude-share-allowlist so they flow through the identical mount pipeline.
   First hard-rejects unsafe entries (machine-state collisions, absolute paths,
   '..' escapes) via validation/check-claude-shared-paths, then drops entries
   already covered by the built-in allowlist with a warning. :seed lets missing
   sources be pre-created (dirs as dirs, files as empty files) so Docker binds a
   path of the correct kind."
  [config host-claude-dir]
  (let [paths (:claude_shared_paths config)]
    (when (seq paths)
      (validation/check-claude-shared-paths paths)
      (let [builtin-rels (set (map :rel claude-share-allowlist))]
        (->> paths
             (map (fn [entry]
                    (let [rel (shared-path->rel entry)
                          type (infer-shared-entry-type rel host-claude-dir)]
                      {:rel rel
                       :type type
                       :seed (if (= :dir type) :dir :empty)})))
             (remove (fn [{:keys [rel]}]
                       (when (contains? builtin-rels rel)
                         (output/warn (str "claude_shared_paths entry '"
                                           (str/join "/" rel)
                                           "' is already shared by default; ignoring."))
                         true)))
             vec)))))

(defn- build-claude-isolation-mounts
  "Build mount args for project-isolated Claude machine state.
   Emits the base dot-claude mount first (docker applies -v in argv order, so
   the base must precede its overlay children), then overlays each built-in
   share-allowlist source. Ensures the dot-claude dir and writes meta.edn once
   on first run. Pre-creates missing allowlist sources on host before mounting,
   promotes a project-local credential file up to the host, and mounts the
   credentials only when present (printing a notice when starting without them).
   User-supplied claude_shared_paths entries are validated, then mounted as
   overlays after the built-ins, going through the same pre-creation + mount
   helpers."
  [project-dir config]
  (let [home (util/get-home)
        host-claude-dir (str (fs/path home ".claude"))
        container-claude-dir (if (fs/windows?)
                               "/home/developer/.claude"
                               host-claude-dir)
        dot-claude (naming/claude-dot-claude-dir project-dir)
        meta-file (naming/claude-meta-file project-dir)
        ;; Validate + resolve user entries first, so an unsafe claude_shared_paths
        ;; entry hard-rejects before any state dir is touched.
        user-entries (user-share-entries config host-claude-dir)]
    (util/ensure-dir dot-claude)
    (when-not (fs/exists? meta-file)
      (spit meta-file (pr-str {:project-path (str (fs/canonicalize project-dir))
                               :created-at (str (java.time.Instant/now))})))
    ;; Pre-create missing allowlist sources before mounting so Docker never
    ;; manufactures a directory where a single-file mount belongs.
    (doseq [entry claude-share-allowlist]
      (ensure-allowlist-source! entry host-claude-dir))
    ;; Pre-create missing user-share sources the same way, so a user file entry
    ;; is bound as a file and a user dir entry as a directory.
    (doseq [entry user-entries]
      (ensure-allowlist-source! entry host-claude-dir))
    ;; Credentials: promote a project-local login up to the host first, then
    ;; re-check host presence. When still absent, start without the mount; first
    ;; login inside the sandbox writes creds into the per-project state dir (via
    ;; the base mount) and is promoted on a later start.
    (promote-credentials! project-dir)
    (when-not (fs/exists? (str (fs/path host-claude-dir ".credentials.json")))
      (output/warn (str "No Claude credentials on host; starting without them. "
                        "Log in inside the sandbox — credentials persist in the "
                        "per-project state dir and are promoted to the host on a "
                        "later start.")))
    (let [base ["-v" (str (normalize-mount-source dot-claude) ":" container-claude-dir)]
          overlays (mapcat #(allowlist-entry->mount % host-claude-dir container-claude-dir)
                           claude-share-allowlist)
          user-overlays (mapcat #(allowlist-entry->mount % host-claude-dir container-claude-dir)
                                user-entries)]
      (into (into base overlays) user-overlays))))

(defn- build-harness-config-mounts
  "Build mount args for harness config directories and files.
   Only mounts entries for enabled harnesses that exist on host, in registry
   order.
   On Windows: maps destinations under /home/developer (container home).
   On Unix: mounts at same path as source.
   In Claude project-isolation mode, the wholesale ~/.claude mount is replaced
   by a per-project dot-claude dir with the built-in share allowlist on top;
   ~/.claude.json and all non-Claude harness mounts are unchanged."
  [state project-dir config]
  (let [home (util/get-home)
        container-home "/home/developer"
        project-isolation? (and (:with-claude state)
                                (= :project (cfg/resolve-claude-isolation config)))
        config-entries (cond->> (->> (harness/enabled-harnesses state)
                                     (mapcat :config-paths)
                                     (map :path)
                                     distinct)
                         project-isolation? (remove #(= % [".claude"])))
        base-mounts (do
                      (ensure-harness-config-paths! config-entries home)
                      (->> config-entries
                           (map (fn [components]
                                  (let [src (str (apply fs/path home components))
                                        dst (if (fs/windows?)
                                              (fs/unixify (str (apply fs/path container-home components)))
                                              src)]
                                    [src dst])))
                           (filter (fn [[src _]] (fs/exists? src)))
                           (mapcat (fn [[src dst]] ["-v" (str (normalize-mount-source src) ":" dst)]))))]
    (if project-isolation?
      (into (vec base-mounts) (build-claude-isolation-mounts project-dir config))
      base-mounts)))

(def harness-api-keys
  "API key environment variables required by each harness, keyed by setup-state
   flag and derived from the registry's descriptors. For lookup only: past
   eight entries a map stops keeping insertion order, so build-api-env-args
   walks the registry instead.
   Cross-cutting keys (GITHUB_TOKEN, AWS_*) must be added explicitly
   via config.yaml env: section."
  (into {}
        (keep (fn [{:keys [state-key env-passthrough]}]
                (when (seq env-passthrough)
                  [state-key (vec env-passthrough)])))
        harness/registry))

(defn host-env
  "Read one host environment variable. The seam tests rebind to control
   which passthrough variables look set."
  [var]
  (System/getenv var))

(defn- build-api-env-args
  "Build -e flags for the passthrough variables of enabled harnesses, in
   registry order, skipping any unset on the host. Each flag names the
   variable only: docker reads the value from the environment it inherits,
   so no value sits in the docker argv."
  [state]
  (let [enabled-keys (->> (harness/enabled-harnesses state)
                          (mapcat :env-passthrough)
                          distinct)]
    (->> enabled-keys
         (keep (fn [var] (when (host-env var) ["-e" var])))
         (apply concat))))

(defn- build-harness-runtime-env-args
  "Build fixed -e flags declared by enabled harnesses. Applied after ordinary
   config env so aishell-owned runtime policy wins unless the user deliberately
   overrides it through the low-level docker_args escape hatch."
  [state]
  (into []
        (comp (mapcat :runtime-env)
              (mapcat (fn [[var value]] ["-e" (str var "=" value)])))
        (harness/enabled-harnesses state)))

(def ^:private harness-credential-files
  "Setup-state flag -> env var naming a host credentials file the harness reads.
   Derived from descriptors carrying :credentials-file-env (today: Gemini)."
  (into {}
        (keep (fn [{:keys [state-key credentials-file-env]}]
                (when credentials-file-env [state-key credentials-file-env])))
        harness/registry))

(defn build-gcp-credentials-mount
  "Mount, read-only, the credentials file named by an enabled harness's
   credentials env var (Gemini's GOOGLE_APPLICATION_CREDENTIALS).
   The env var is passed through separately; this mounts the file it references.
   Returns nil when there is nothing to mount."
  [state]
  (seq (into []
             (comp (filter (fn [[state-key _]] (get state state-key)))
                   (keep (fn [[_ env-var]]
                           (when-let [path (System/getenv env-var)]
                             (when (fs/exists? path) path))))
                   (distinct)
                   (mapcat (fn [path] ["-v" (str path ":" path ":ro")])))
             harness-credential-files)))

(defn- mount-field
  "`field` as one field of a --mount value, which Docker reads as CSV: in
   double quotes, each quote doubled, when it holds a comma, a quote or a
   line break."
  [field]
  (if (re-find #"[,\"\r\n]" field)
    (str "\"" (str/replace field "\"" "\"\"") "\"")
    field))

(defn- build-playbook-args
  "Build the docker run mounts for a Playbook plan: a container-only tmpfs at
   ~/.agents/skills, a read-only bind of each folder Playbook's root under
   playbook/folder-root-dir, whose Skills the entrypoint links into the
   tmpfs, and a read-only mount of each git Playbook Skill inside the tmpfs.
   A git Skill uses --mount, not -v, so a pin that prune removed after the
   plan was made fails the start instead of coming back as a root-owned
   folder Docker creates in the Playbook cache.
   The tmpfs sets tmpfs-mode=1777 so the Sandbox user can link new Skills
   into it.
   Without a mode, runc gives the tmpfs the mode of an existing mountpoint,
   such as the skills/ folder made under a host bind of ~/.agents (0755 under
   the usual umask), which the Sandbox user cannot write.
   Empty when the plan has no Skills."
  [plan home]
  (if (seq (:skills plan))
    (let [target (playbook/skills-target home)]
      (-> ["--mount" (str "type=tmpfs,destination=" target ",tmpfs-mode=1777")]
          (into (mapcat (fn [{:keys [name host-path]}]
                          ["-v" (str (normalize-mount-source host-path) ":"
                                     playbook/folder-root-dir "/" name ":ro")])
                        (:folder-roots plan)))
          (into (mapcat (fn [{:keys [name host-path]}]
                          ["--mount" (str "type=bind,"
                                          (mount-field (str "source=" (normalize-mount-source host-path))) ","
                                          (mount-field (str "target=" target "/" name)) ",readonly")])
                        (:skill-mounts plan)))))
    []))

(defn- harness-add-dir
  "The plan's --add-dir folder when an enabled Harness takes an extra
   directory flag, else nil."
  [plan state]
  (when (some :add-dir-flag (harness/enabled-harnesses state))
    (playbook/claude-add-dir plan)))

(defn- build-playbook-env-args
  "Build the env vars for the entrypoint: AISHELL_PLAYBOOK_LINKS, the
   space-separated <name>/<skill> pairs of the folder Playbook Skills to link
   into ~/.agents/skills, and AISHELL_CLAUDE_ADD_DIR, the --add-dir folder,
   when the plan has Skills and an enabled Harness reads them only through an
   extra directory. The Agent Skills name rule keeps spaces and / out of
   each part of a pair; the entrypoint skips a pair whose parts hold any
   character outside a-z, 0-9 and -.
   Empty when neither applies."
  [plan state]
  (let [links (for [{:keys [name skills]} (:folder-roots plan)
                    skill skills]
                (str name "/" skill))
        add-dir (harness-add-dir plan state)]
    (cond-> []
      (seq links)
      (into ["-e" (str "AISHELL_PLAYBOOK_LINKS=" (str/join " " links))])

      add-dir
      (into ["-e" (str "AISHELL_CLAUDE_ADD_DIR=" add-dir)]))))

(defn- ensure-playbook-host-dirs!
  "Create the plan's missing host folders under a bind covering
   ~/.agents/skills, as the user, so Docker does not create them as root.
   A folder that cannot be created exits 1 through output/error naming it."
  [plan]
  (doseq [dir (:host-dirs plan)]
    (try
      (fs/create-dirs dir)
      (catch Exception e
        (output/error (str "Cannot create " dir " for Playbook Skills: " (.getMessage e)))))))

(defn- write-contents!
  "Write `contents` over the existing file at `path` without truncating it
   first, then cut the file to their length and sync it. Keeps the file's
   inode, owner, mode and any symlink to it."
  [path ^bytes contents]
  (with-open [ch (FileChannel/open (fs/path path) (into-array OpenOption [StandardOpenOption/WRITE]))]
    (let [buf (ByteBuffer/wrap contents)]
      (while (.hasRemaining buf)
        (.write ch buf)))
    (.truncate ch (long (alength contents)))
    (.force ch true)))

(defn- save-copy!
  "Write `contents` to a new file at `path`, synced, readable only by the
   user where the filesystem has POSIX modes."
  [path ^bytes contents]
  (fs/create-dirs (fs/parent path))
  (fs/delete-if-exists path)
  (if (fs/windows?)
    (fs/create-file path)
    (fs/create-file path {:posix-file-permissions "rw-------"}))
  (Files/write (fs/path path) contents
               (into-array OpenOption [StandardOpenOption/WRITE StandardOpenOption/SYNC])))

(defn- holds?
  "True when the file at `path` reads back as exactly `contents`."
  [path ^bytes contents]
  (try
    (Arrays/equals contents (Files/readAllBytes (fs/path path)))
    (catch Exception _ false)))

(defn- rewrite-in-place!
  "Replace the file at `path`, which holds `old`, with `new`, keeping its
   inode. Saves `old` to `backup` first, so a write killed midway leaves a
   copy; a failure there leaves `path` untouched. A failed write puts `old`
   back and throws, with a message saying so; when that fails too, `backup`
   is kept and the message names it."
  [path old new backup]
  (save-copy! backup old)
  (when-let [error (try (write-contents! path new) nil (catch Exception e e))]
    (if (holds? path old)
      (do (fs/delete-if-exists backup)
          (throw error))
      (if-let [restore-error (try (write-contents! path old) nil (catch Exception e e))]
        (throw (ex-info (str (.getMessage error) ", and writing its previous contents back failed: "
                             (.getMessage restore-error))
                        {:backup backup}))
        (do (fs/delete-if-exists backup)
            (throw (ex-info (str (.getMessage error) "; its previous contents are back") {}))))))
  ;; The file is written; a copy left behind costs nothing
  (try (fs/delete-if-exists backup) (catch Exception _ nil)))

(defn- trust-claude-add-dir!
  "Mark `add-dir` trusted in the host ~/.claude.json, so Claude Code adds it
   without asking on every start: --add-dir only trusts a folder for one
   session, and the projects entry is where Claude saves trust.
   Writes only when the key is not already true, keeping every other key:
   every Claude Code session rewrites this file, so each read and write can
   lose one of their saves. Writes in place: each running Sandbox binds this
   file by its inode, so replacing the file would cut them off from the host
   copy (ADR 0014).
   A file that is not exactly one JSON object, or whose projects entry is not
   shaped as expected, warns and is left as it was. A missing file gets
   seeded with {} by ensure-harness-config-paths! before this runs, so it
   ends up trusted. A write that fails puts the previous contents back and
   warns; when that fails too, the warning names the copy under the state
   folder that holds them. The start goes on either way."
  [home add-dir]
  (let [path (str (fs/path home ".claude.json"))
        trust-key ["projects" add-dir "hasTrustDialogAccepted"]]
    (try
      (let [old (Files/readAllBytes (fs/path path))
            ;; parse-string reads the first value and drops the rest, so a
            ;; torn tail would be cut off and the file marked trusted
            values (take 2 (json/parsed-seq (StringReader. (String. old "UTF-8"))))
            data (first values)]
        ;; An empty or null file reads as no value or nil, which assoc-in
        ;; would replace with a map holding only the trust key
        (when-not (and (= 1 (count values)) (map? data))
          (throw (ex-info "not exactly one JSON object" {})))
        (when-not (true? (get-in data trust-key))
          (rewrite-in-place! path old
                             (.getBytes (json/generate-string (assoc-in data trust-key true) {:pretty true}) "UTF-8")
                             (str (fs/path (util/state-dir) "claude.json.backup")))))
      (catch Exception e
        (output/warn (str "Cannot mark " add-dir " trusted in " path ": " (.getMessage e)
                          (if-let [backup (:backup (ex-data e))]
                            (str ". Claude Code may refuse to start until the file is valid JSON again;"
                                 " its previous contents are in " backup)
                            ". Claude Code will ask to trust it on start.")))))))

(defn- report-fetch
  "Say on stderr which Playbook pin is being fetched. Silent in JSON mode."
  [{:keys [playbook]}]
  (when-not output/*json-output*
    (binding [*out* *err*]
      (println (str "Fetching Playbook " playbook)))))

(defn- build-docker-args-internal
  "Build the docker run argument vector shared by build-docker-args and
   build-docker-args-for-exec. Exits through output/error on a refused entry,
   an error in the Playbook plan, a Playbook pin it cannot fetch, a host
   folder it cannot create, or an invalid security_profile, ports or
   resources value. Fetches missing Playbook pins into the Playbook cache,
   prints the Playbook plan's warnings, creates its missing host folders and
   stamps the last use of its cached pins before building, and leaves out
   the `mounts` entries the plan drops. Once the argv is built, marks the
   --add-dir folder trusted in the host ~/.claude.json, except with
   skip-interactive."
  [{:keys [project-dir image-tag config state git-identity skip-pre-start skip-interactive container-name tty-flags harness-volume-name unsafe-docker-args]}]
  ;; Refuse before anything below creates host config paths
  (validation/check-refused-entries! (refused-entries config) unsafe-docker-args)
  (let [home (util/get-home)
        plan (playbook/prepare! config project-dir home state report-fetch)
        _ (when-let [error (first (:errors plan))]
            (output/error error))
        _ (run! output/warn (:warnings plan))
        _ (ensure-playbook-host-dirs! plan)
        _ (playbook/record-use! plan)
        mounts (seq (remove (set (:dropped-mounts plan)) (:mounts config)))
        security-args (build-security-args (cfg/resolve-security-profile config))
        uid (get-uid)
        gid (get-gid)
        container-home (util/container-home home)
        argv (-> ["docker" "run" "--rm" "--init"]
                 (into tty-flags)
                 (cond-> container-name (into ["--name" container-name]))
                 (into (let [mount-source (normalize-mount-source project-dir)
                             mount-dest (if (fs/windows?) "/workspace" project-dir)]
                         [;; Project mount
                          "-v" (str mount-source ":" mount-dest)
                          "-w" mount-dest
                          ;; Terminal settings
                          "-e" (str "TERM=" (or (System/getenv "TERM") "xterm-256color"))
                          "-e" (str "COLORTERM=" (or (System/getenv "COLORTERM") "truecolor"))]))

                 ;; Git worktree support: mount the shared .git directory if in a worktree
                 ;; Without this, git inside the container can't follow the gitdir pointer
                 (into (if-let [git-common-dir (detect-worktree-git-dir project-dir)]
                         ["-v" (str (normalize-mount-source git-common-dir) ":"
                                    (if (fs/windows?) (fs/unixify git-common-dir) git-common-dir))]
                         []))

                 ;; Git identity
                 (cond-> (:name git-identity)
                   (into ["-e" (str "GIT_AUTHOR_NAME=" (:name git-identity))
                          "-e" (str "GIT_COMMITTER_NAME=" (:name git-identity))]))
                 (cond-> (:email git-identity)
                   (into ["-e" (str "GIT_AUTHOR_EMAIL=" (:email git-identity))
                          "-e" (str "GIT_COMMITTER_EMAIL=" (:email git-identity))]))

                 ;; Harness config mounts (only enabled harnesses)
                 (into (build-harness-config-mounts state project-dir config))

                 ;; GCP credentials file mount (only when Gemini enabled)
                 (into (or (build-gcp-credentials-mount state) []))

                 ;; API keys (only enabled harnesses)
                 (into (build-api-env-args state))

                 ;; Harness volume mount (volume-mounted harness tools)
                 (into (build-harness-volume-args harness-volume-name config))
                 (into (build-harness-env-args harness-volume-name))

                 ;; VSCode server volume: every Sandbox when VSCode is enabled, never exec
                 (cond-> (and (:with-vscode state) (not skip-interactive))
                   (into ["-v" (str vol/vscode-server-volume ":" container-home "/.vscode-server")]))

                 ;; Harness aliases for interactive shell use
                 ;; Skipped for non-interactive launches such as exec
                 (cond-> (not skip-interactive)
                   (into (build-harness-alias-env-args config state (playbook/claude-add-dir plan))))

                 ;; Config: mounts, less those the Playbook plan leaves out
                 (cond-> mounts
                   (into (build-mount-args mounts)))

                 ;; Playbook Skills: after mounts, so they sit over a host ~/.agents
                 (into (build-playbook-args plan home))

                 ;; Config: env
                 (cond-> (:env config)
                   (into (build-env-args (:env config))))

                 ;; Harness-owned runtime environment overrides ordinary config env
                 (into (build-harness-runtime-env-args state))

                 ;; Config: ports
                 (cond-> (:ports config)
                   (into (build-port-args (:ports config))))

                 ;; Config: pre_start (passed to entrypoint via env var)
                 ;; Entrypoint handles execution: sh -c "$PRE_START" > /tmp/pre-start.log 2>&1 &
                 (cond-> (and (:pre_start config) (not skip-pre-start))
                   (into ["-e" (str "PRE_START=" (:pre_start config))]))

                 ;; Unset PRE_START if skip-pre-start is true
                 (cond-> skip-pre-start
                   (into ["-e" "PRE_START="]))

                 ;; Security profile, then resources: both before docker_args, so a
                 ;; flag there wins
                 (into security-args)
                 (into (build-resource-args (:resources config)))

                 ;; Config: docker_args (must be before image)
                 (into (docker-arg-tokens config))

                 ;; The entrypoint's inputs, after config env and docker_args, so
                 ;; the value Docker keeps for each is aishell's
                 (into ["-e" (str "LOCAL_UID=" uid)
                        "-e" (str "LOCAL_GID=" gid)
                        "-e" (str "LOCAL_HOME=" container-home)])
                 (into (build-playbook-env-args plan state))

                 ;; Image tag (must be last before command)
                 (conj image-tag))]
    ;; Last, so a start that stops on its config never writes the file.
    ;; Not on exec, which never passes --add-dir.
    (when-let [add-dir (and (not skip-interactive) (harness-add-dir plan state))]
      (trust-claude-add-dir! home add-dir))
    argv))

(defn build-docker-args
  "Build complete docker run argument vector.

   Arguments:
   - project-dir: Absolute path to project
   - image-tag: Docker image to run
   - config: Parsed config map from config.clj (or nil)
   - state: Setup state map
   - git-identity: {:name \"...\" :email \"...\"} from read-git-identity
   - skip-pre-start: When true, disable pre_start hooks
   - container-name: Value for --name, or nil
   - harness-volume-name: Harness volume to mount, or nil
   - unsafe-docker-args: When true, let refused docker_args, mounts and env entries
     through with a warning each; otherwise exit 1 through output/error on
     them (see validation/check-refused-entries!). An invalid security_profile
     exits 1 either way.

   Returns vector starting with [\"docker\" \"run\" ...] ready for p/exec.

   PRE_START is passed as -e PRE_START=command. The entrypoint script runs it
   in the background and logs to /tmp/pre-start.log."
  [{:keys [project-dir image-tag config state git-identity skip-pre-start container-name harness-volume-name unsafe-docker-args]}]
  (build-docker-args-internal
   {:project-dir project-dir
    :image-tag image-tag
    :config config
    :state state
    :git-identity git-identity
    :skip-pre-start skip-pre-start
    :container-name container-name
    :harness-volume-name harness-volume-name
    :unsafe-docker-args unsafe-docker-args
    :tty-flags ["-it"]}))

(defn build-docker-args-for-exec
  "Build docker run arguments for one-off command execution.

   Key differences from build-docker-args:
   - Conditionally allocates TTY based on :tty? parameter
   - Always includes -i for stdin (required for piping)
   - Skips pre_start hooks (one-off commands shouldn't start sidecars)
   - Skips interactive features (harness aliases)
   - Leaves the host ~/.claude.json alone: exec never passes --add-dir

   Arguments:
   - project-dir: Absolute path to project
   - image-tag: Docker image to run
   - config: Parsed config map from config.clj (or nil)
   - git-identity: {:name \"...\" :email \"...\"} from read-git-identity
   - tty?: When true, allocate TTY (-it); when false, stdin only (-i)
   - unsafe-docker-args: When true, let refused docker_args, mounts and env entries
     through with a warning each; otherwise exit 1 through output/error on
     them (see validation/check-refused-entries!). An invalid security_profile
     exits 1 either way.

   Returns vector starting with [\"docker\" \"run\" ...] ready for p/shell."
  [{:keys [project-dir image-tag config state git-identity tty? harness-volume-name unsafe-docker-args]}]
  (build-docker-args-internal
   {:project-dir project-dir
    :image-tag image-tag
    :config config
    :state state
    :git-identity git-identity
    :skip-pre-start true  ; Always skip pre_start for exec
    :skip-interactive true  ; Skip interactive features for exec
    :harness-volume-name harness-volume-name
    :unsafe-docker-args unsafe-docker-args
    :tty-flags (if tty? ["-it"] ["-i"])}))
