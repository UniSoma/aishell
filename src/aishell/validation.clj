(ns aishell.validation
  "Security validation for Sandbox config: refuses docker_args, mounts and
   env entries that weaken the Sandbox's isolation or reach what the
   entrypoint does as root, invalid claude_shared_paths and project dirs at
   or above home, and warns on dangerous mount paths."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [aishell.output :as output]
            [aishell.util :as util]))

(def refused-docker-flags
  "docker run flags a docker_args entry may not carry, written with `=` or
   as two tokens: each grants privilege, changes capabilities or security
   options, joins a host namespace or another network or runtime, exposes a
   device, replaces the entrypoint, reads an env file, or runs a command as
   root outside the entrypoint. Hardcoded and additive (ADR 0006): config
   cannot relax them."
  #{"--privileged" "--cap-add" "--cap-drop" "--security-opt" "--network" "--net"
    "--runtime" "--pid" "--userns" "--ipc" "--uts" "--cgroupns" "--device"
    "--device-cgroup-rule" "--volumes-from" "--entrypoint" "--env-file" "--health-cmd"})

(def ^:private no-value-docker-flags
  "docker run's flags that take no value, so the token after one is not its
   value (https://docs.docker.com/reference/cli/docker/container/run/). Every
   other flag takes one. A bool flag Docker adds later and this set lacks
   makes the next token read as its value."
  #{"--detach" "--interactive" "--tty" "--publish-all" "--quiet" "--init" "--rm"
    "--privileged" "--read-only" "--sig-proxy" "--oom-kill-disable" "--no-healthcheck"
    "--use-api-socket" "--help" "--disable-content-trust"})

(def ^:private docker-short-flags
  "docker run's one-letter flags and the long flag each stands for."
  {\a "--attach" \c "--cpu-shares" \d "--detach" \e "--env" \h "--hostname"
   \i "--interactive" \l "--label" \m "--memory" \p "--publish" \P "--publish-all"
   \q "--quiet" \t "--tty" \u "--user" \v "--volume" \w "--workdir"})

(defn- takes-value?
  "Whether a docker run flag, by its long name, takes a value."
  [flag]
  (not (contains? no-value-docker-flags flag)))

(defn- short-flag-items
  "The flags in one group of short flags such as -it or -eFOO=1, read as
   Docker's flag parser reads it: a flag that takes a value takes the rest of
   the group, without a leading =, or else the next token. Returns
   [items tokens-left]."
  [token more]
  (loop [chars (seq (subs token 1))
         items []]
    (if-let [[c & rest-chars] chars]
      (let [flag (get docker-short-flags c (str "-" c))
            rest-str (apply str rest-chars)]
        (cond
          (not (takes-value? flag))
          (if (str/starts-with? rest-str "=")
            [(conj items {:flag flag :value (subs rest-str 1) :entry token}) more]
            (recur rest-chars (conj items {:flag flag :entry token})))

          (seq rest-str)
          [(conj items {:flag flag :value (str/replace rest-str #"^=" "") :entry token}) more]

          (seq more)
          [(conj items {:flag flag :value (first more) :entry (str token " " (first more))}) (rest more)]

          :else
          [(conj items {:flag flag :dangling true :entry token}) more]))
      [items more])))

(defn docker-arg-items
  "docker_args tokens read as docker run reads them, in order: {:flag long-name
   :value v :entry written} for each flag, value nil when it has none and
   :dangling true when it takes one but none follows, and {:positional t
   :entry t} for each token Docker would read as the image or its command. --
   and every token after it are positional."
  [tokens]
  (loop [[t & more] (map str tokens)
         items []]
    (cond
      (nil? t) items

      (= "--" t)
      (into items (map (fn [p] {:positional p :entry p})) (cons t more))

      (str/starts-with? t "--")
      (let [[flag value] (str/split t #"=" 2)]
        (cond
          value (recur more (conj items {:flag flag :value value :entry t}))
          (not (takes-value? flag)) (recur more (conj items {:flag flag :entry t}))
          (seq more)
          (recur (rest more) (conj items {:flag flag :value (first more) :entry (str t " " (first more))}))
          :else (recur more (conj items {:flag flag :dangling true :entry t}))))

      (and (str/starts-with? t "-") (not= "-" t))
      (let [[group left] (short-flag-items t more)]
        (recur left (into items group)))

      :else
      (recur more (conj items {:positional t :entry t})))))

(defn- docker-sock? [s]
  (str/includes? s "docker.sock"))

(def system-paths
  "Image folders a mount destination may not be, lie under or lie above: the
   entrypoint, gosu, the shell and the dynamic loader's files live there.
   system-path-destination? lets /usr/local/share through."
  ["/etc" "/usr" "/bin" "/sbin" "/lib" "/lib32" "/lib64" "/libx32"])

(defn- clean-path
  "`path` with repeated slashes, . and .. folded lexically and no trailing
   slash, as Docker cleans a mount destination. .. at the root stays at /."
  [path]
  (let [parts (reduce (fn [acc part]
                        (case part
                          ("" ".") acc
                          ".." (if (seq acc) (pop acc) acc)
                          (conj acc part)))
                      [] (str/split path #"/"))]
    (str "/" (str/join "/" parts))))

(defn- at-or-under? [path prefix]
  (or (= prefix path) (str/starts-with? path (str prefix "/"))))

(defn system-path-destination?
  "True when the container path `dest` is /, a system path, or under one.
   /usr/local/share and what lies under it, where the Foundation image keeps
   its caches, are not system paths. `dest` is cleaned lexically, as Docker
   cleans it; a symlink in it is not followed."
  [dest]
  (let [d (clean-path (str dest))]
    (boolean
     (or (= "/" d)
         (and (not (at-or-under? d "/usr/local/share"))
              (some #(at-or-under? d %) system-paths))))))

(defn- csv-fields
  "The comma-separated fields of a --mount value, read as CSV: a field in
   double quotes may hold a comma, and a doubled quote stands for one."
  [s]
  (loop [[c & more :as cs] (seq s) field (StringBuilder.) quoted? false fields []]
    (cond
      (nil? cs) (conj fields (str field))
      (and quoted? (= \" c) (= \" (first more))) (recur (rest more) (.append field \") true fields)
      (= \" c) (recur more field (not quoted?) fields)
      (and (= \, c) (not quoted?)) (recur more (StringBuilder.) false (conj fields (str field)))
      :else (recur more (.append field c) quoted? fields))))

(defn- docker-arg-destinations
  "The container paths a --volume, --mount or --tmpfs value may mount at. A
   --volume value gives each part after its first, and its only part when it
   has one, since a drive letter makes the split ambiguous. A --mount value
   gives the last dst, destination or target field, keys read in any case, as
   Docker reads them; a value with a line break gives /, so it is refused."
  [{:keys [flag value]}]
  (when value
    (case flag
      "--volume" (let [parts (str/split value #":")]
                   (if (next parts) (rest parts) parts))
      "--tmpfs" [(first (str/split value #":"))]
      "--mount" (if (re-find #"[\r\n]" value)
                  ["/"]
                  (some->> (csv-fields value)
                           (keep (fn [field]
                                   (let [[k v] (str/split field #"=" 2)]
                                     (when (#{"dst" "destination" "target"} (str/lower-case (str/trim k))) v))))
                           last
                           vector))
      nil)))

(defn env-name
  "The variable name Docker sets for an env entry: the text before its first
   =, trimmed."
  [entry]
  (str/trim (first (str/split (str entry) #"=" 2))))

(defn refused-env-name?
  "True for a variable name the root entrypoint or bash reads at startup:
   aishell's own AISHELL_ inputs, the dynamic loader's LD_ names, and the
   names bash reads before the first line of a script."
  [env-name]
  (boolean (or (re-find #"^(AISHELL_|LD_|BASH_FUNC_)" env-name)
               (#{"BASH_ENV" "ENV" "SHELLOPTS" "BASHOPTS"} env-name))))

(defn- refused-docker-arg-entries
  "The docker_args entries a Sandbox may not start with, in order, each once.
   A flag written as two tokens is reported with its value."
  [tokens]
  (distinct
   (for [{:keys [flag value positional dangling entry] :as item} (docker-arg-items tokens)
         :when (or positional
                   dangling
                   (contains? refused-docker-flags flag)
                   (docker-sock? entry)
                   (and (= "--env" flag) value (refused-env-name? (env-name value)))
                   (some system-path-destination? (docker-arg-destinations item)))]
     entry)))

(defn refused-entries
  "Every docker_args, mounts and env entry that weakens the Sandbox's
   isolation or reaches what the entrypoint does as root, in order, as
   {:key \"docker_args\"|\"mounts\"|\"env\" :entry s}. docker-args are the tokens
   after variable expansion, as docker run receives them; mount-sources the
   host side of each mounts entry, expanded; mount-destinations [entry dest]
   for each mounts entry, dest the container path it mounts at; env-names the
   variable name of each config env entry. A mount source is refused when it
   names docker.sock, a destination when it is /, a system path or under one,
   an env name when refused-env-name? holds."
  [{:keys [docker-args mount-sources mount-destinations env-names]}]
  (-> (mapv (fn [e] {:key "docker_args" :entry e})
            (refused-docker-arg-entries docker-args))
      (into (comp (map str)
                  (filter docker-sock?)
                  (map (fn [s] {:key "mounts" :entry s})))
            mount-sources)
      (into (comp (filter (fn [[_ dest]] (system-path-destination? dest)))
                  (map (fn [[entry _]] {:key "mounts" :entry (str entry)})))
            mount-destinations)
      (into (comp (filter refused-env-name?)
                  (map (fn [n] {:key "env" :entry n})))
            env-names)))

(defn check-refused-entries!
  "Refuse to start a Sandbox with refused entries (see refused-entries): exits
   1 through output/error naming every entry. With unsafe?, the
   --unsafe-docker-args override, each entry is let through and named in a
   warning instead. --unsafe does not apply."
  [entries unsafe?]
  (when (seq entries)
    (if unsafe?
      (doseq [{:keys [key entry]} entries]
        (output/warn (str "--unsafe-docker-args let through " key " entry: " entry)))
      (output/error
       (str "Refusing to start: these entries weaken the Sandbox's isolation or reach what its entrypoint does as root:\n"
            (str/join (map (fn [{:keys [key entry]}] (str "  - " key ": " entry "\n")) entries))
            "Remove them, or put --unsafe-docker-args before the command to let them through.\n"
            "--unsafe does not override this.")))))

(def dangerous-mount-paths
  "Potentially dangerous mount paths that expose sensitive host data.
   These are advisory warnings - users may have legitimate reasons."
  [{:pattern #"^/$"
    :message "/: Root filesystem mount gives full host access"}
   {:pattern #"/etc/passwd"
    :message "/etc/passwd: System user database"}
   {:pattern #"/etc/shadow"
    :message "/etc/shadow: System password hashes"}
   {:pattern #"\.aws/credentials|\.aws$"
    :message "~/.aws: AWS credentials exposure"}
   {:pattern #"\.azure"
    :message "~/.azure: Azure credentials exposure"}
   {:pattern #"\.gnupg"
    :message "~/.gnupg: GPG private keys exposure"}
   {:pattern #"\.kube"
    :message "~/.kube: Kubernetes credentials exposure"}
   {:pattern #"\.password-store"
    :message "~/.password-store: Password manager data"}
   {:pattern #"\.ssh/id_"
    :message "~/.ssh private keys: SSH key exposure"}])

(def claude-machine-state-paths
  "Top-level ~/.claude entries that hold Claude machine state: PID/socket
   runtime data (daemon registry/lock, background jobs, tasks, session locks,
   session env, shell snapshots, file history, the internal store db).
   Sharing any of these across sandboxes corrupts the supervisor, so a
   user claude_shared_paths entry colliding with one is hard-rejected.
   Patterns match a path relative to ~/.claude (forward-slash separated)."
  [{:pattern #"(?i)^daemon(\.lock)?(/|$)"
    :message "daemon lock/registry (per-container supervisor state)"}
   {:pattern #"(?i)^roster(\.json)?(/|$)"
    :message "daemon roster (per-container supervisor state)"}
   {:pattern #"(?i)^jobs(/|$)"
    :message "background jobs registry (per-container runtime state)"}
   {:pattern #"(?i)^tasks(/|$)"
    :message "tasks registry (per-container runtime state)"}
   {:pattern #"(?i)^sessions(/|$)"
    :message "session locks (per-container runtime state)"}
   {:pattern #"(?i)^session-env(/|$)"
    :message "session environment (per-container runtime state)"}
   {:pattern #"(?i)^shell-snapshots(/|$)"
    :message "shell snapshots (per-container runtime state)"}
   {:pattern #"(?i)^file-history(/|$)"
    :message "file history (per-container runtime state)"}
   {:pattern #"(?i)^__store\.db(/|$)"
    :message "internal store db (per-container runtime state)"}])

(defn- claude-shared-path-machine-state
  "Return the blocklist message when a ~/.claude-relative path (forward-slash
   separated) collides with a Claude machine-state path, else nil."
  [rel-path]
  (some (fn [{:keys [pattern message]}]
          (when (re-find pattern rel-path) message))
        claude-machine-state-paths))

(defn- claude-shared-path-absolute?
  "True when the entry is an absolute path (unix root, home, or Windows drive)
   rather than a path relative to ~/.claude."
  [entry]
  (boolean (re-find #"^(/|~|[A-Za-z]:)" entry)))

(defn- claude-shared-path-escapes?
  "True when a forward-slash-separated relative path escapes above ~/.claude via
   '..' segments. Resolves segments against a virtual root without touching the
   filesystem, so it is platform-independent."
  [rel-path]
  (loop [comps (str/split rel-path #"/")
         depth 0]
    (if (empty? comps)
      false
      (let [c (first comps)]
        (cond
          (or (str/blank? c) (= "." c)) (recur (rest comps) depth)
          (= ".." c) (if (zero? depth) true (recur (rest comps) (dec depth)))
          :else (recur (rest comps) (inc depth)))))))

(defn check-claude-shared-paths
  "Hard-reject unsafe claude_shared_paths entries. Unlike the
   warn-only mount checkers in this namespace, a violation calls output/error
   (which exits 1) so an unsafe share never reaches Docker. Rejects, naming the
   offending entry:
     - absolute paths (must be relative to ~/.claude),
     - entries escaping ~/.claude via '..',
     - entries colliding with a Claude machine-state path.
   No-ops for a nil/empty list and for safe entries."
  [paths]
  (doseq [entry paths
          :when (string? entry)
          :let [rel-path (str/replace entry "\\" "/")]]
    (cond
      (claude-shared-path-absolute? entry)
      (output/error (str "Invalid claude_shared_paths entry '" entry
                         "': must be a path relative to ~/.claude, not absolute."))

      (claude-shared-path-escapes? rel-path)
      (output/error (str "Invalid claude_shared_paths entry '" entry
                         "': path escapes ~/.claude via '..'."))

      :else
      (when-let [msg (claude-shared-path-machine-state rel-path)]
        (output/error (str "Refusing claude_shared_paths entry '" entry
                           "': collides with Claude machine state — " msg
                           ". Machine state must not be shared across sandboxes."))))))

(defn check-dangerous-mounts
  "Check mount paths for dangerous patterns.
   Accepts a seq of mount strings (source or source:dest format).
   Returns seq of warning messages, or nil if none found."
  [mounts]
  (when (seq mounts)
    (seq
     (for [mount mounts
           :let [mount-str (str mount)
                  ;; Extract source path (before : if present)
                 source (first (str/split mount-str #":" 2))]
           {:keys [pattern message]} dangerous-mount-paths
           :when (re-find pattern source)]
       message))))

(defn warn-dangerous-mounts
  "Warn about dangerous mount paths if any found.
   Advisory only - does not block execution."
  [mounts]
  (when-let [warnings (check-dangerous-mounts mounts)]
    (println)  ; Blank line before warning block
    (output/warn "Security notice: Potentially dangerous mount paths detected")
    (doseq [msg warnings]
      (binding [*out* *err*]
        (println (str "  - " msg))))
    (binding [*out* *err*]
      (println)
      (println "These mounts may expose sensitive host data. Use only if necessary.")
      (println))))

(defn- canonical-path
  "Absolute, normalized form of `path` with symlinks resolved when the
   path exists. A missing path still normalizes, so a dangling HOME cannot
   turn the guard off."
  [path]
  (let [p (fs/absolutize path)]
    (str (if (fs/exists? p)
           (fs/canonicalize p)
           (fs/normalize p)))))

(defn home-dir-conflict
  "Why `project-dir` may not be a sandbox root given `home`, or nil when it
   may. The root must not equal or contain the user's home: sandboxing it
   would expose ~/.ssh, credentials, and every other project to the
   harness, and the container start mutates files under the mounted home.
   Both paths are canonicalized first, so symlinks and trailing slashes
   do not change the answer."
  [project-dir home]
  (let [project (canonical-path project-dir)
        home (canonical-path home)
        root? (= project (str (fs/path project "/")))
        ancestor? (or root?
                      (str/starts-with? home (str project java.io.File/separator)))]
    (cond
      (= project home)
      (str project " is your home directory")

      ancestor?
      (str project " contains your home directory (" home ")"))))

(defn check-project-dir!
  "Refuse to launch a sandbox rooted at `project-dir` when it is, or
   contains, the user's home directory. Exits 1 through output/error;
   --unsafe does not apply, and the message says so. Call it before any
   work that walks the project tree."
  [project-dir]
  (when-let [reason (home-dir-conflict project-dir (util/get-home))]
    (output/error
     (str "Refusing to sandbox: " reason ".\n"
          "A sandbox rooted there would expose your SSH keys, credentials, and\n"
          "every project to the harness, and starting it writes into your home.\n"
          "--unsafe does not override this. cd into a project directory and retry."))))
