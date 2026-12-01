(ns aishell.util
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]))

(defn get-home
  "Get user home directory (cross-platform).
   Windows: USERPROFILE > HOME > fs/home
   Unix: HOME > fs/home
   Silent fallback to fs/home ensures function always succeeds."
  []
  (if (fs/windows?)
    (or (System/getenv "USERPROFILE")
        (System/getenv "HOME")
        (str (fs/home)))
    (or (System/getenv "HOME")
        (str (fs/home)))))

(def ^:private wsl2?*
  (delay
    (try
      (and (not (fs/windows?))
           (fs/exists? "/proc/version")
           (str/includes? (str/lower-case (slurp "/proc/version")) "microsoft"))
      (catch Exception _ false))))

(defn wsl2?
  "Detect if running inside WSL2 by checking /proc/version for 'microsoft'."
  []
  @wsl2?*)

(defn- wsl2-windows-appdata
  "Resolve Windows APPDATA from WSL2 via cmd.exe + wslpath. Returns nil on failure."
  []
  (try
    (let [cmd-result (p/shell {:out :string :err :string :continue true}
                              "cmd.exe" "/c" "echo" "%APPDATA%")
          _ (when-not (zero? (:exit cmd-result))
              (throw (ex-info "cmd.exe failed" {})))
          win-path (str/trim (:out cmd-result))
          ;; Use p/process to avoid bash mangling backslashes in Windows paths
          wsl-result @(p/process {:out :string :err :string}
                                 ["wslpath" "-u" win-path])
          _ (when-not (zero? (:exit wsl-result))
              (throw (ex-info "wslpath failed" {})))]
      (str/trim (:out wsl-result)))
    (catch Exception _ nil)))

(defn get-uid
  "The host user's uid as a string, \"1000\" on Windows."
  []
  (if (fs/windows?)
    "1000"
    (-> (p/shell {:out :string} "id" "-u") :out str/trim)))

(defn get-gid
  "The host user's gid as a string, \"1000\" on Windows."
  []
  (if (fs/windows?)
    "1000"
    (-> (p/shell {:out :string} "id" "-g") :out str/trim)))

(defn- get-user []
  (or (System/getenv "USER")
      (System/getenv "USERNAME")
      (try (-> (p/shell {:out :string} "id" "-un") :out str/trim)
           (catch Exception _ "unknown"))))

(defn expand-vars
  "Expand known variables in a string.
   Supports $VAR and ${VAR} syntax for: HOME, UID, GID, USER."
  [s]
  (when s
    (let [home (get-home)
          uid (get-uid)
          gid (get-gid)
          user (get-user)]
      (-> s
          (str/replace #"\$\{HOME\}" home)
          (str/replace #"\$HOME(?![A-Za-z0-9_])" home)
          (str/replace #"\$\{UID\}" uid)
          (str/replace #"\$UID(?![A-Za-z0-9_])" uid)
          (str/replace #"\$\{GID\}" gid)
          (str/replace #"\$GID(?![A-Za-z0-9_])" gid)
          (str/replace #"\$\{USER\}" user)
          (str/replace #"\$USER(?![A-Za-z0-9_])" user)))))

(def ^:private env-ref-pattern
  #"\$\{([A-Za-z_][A-Za-z0-9_]*)(?::-([^}]*))?\}")

(defn expand-env-refs
  "Replace ${VAR} and ${VAR:-default} in s from the env map.
   A default replaces an unset or empty VAR. Other forms, $VAR included, are
   left as written. Returns {:value expanded}, or {:error {:var name :reason r}}
   for the first reference that would expand to an empty string, where r is
   :unset, :empty or :empty-default."
  [s env]
  (let [m (re-matcher env-ref-pattern s)
        sb (StringBuilder.)]
    (loop [pos 0]
      (if (.find m)
        (let [var-name (.group m 1)
              default (.group m 2)
              value (get env var-name)
              [result reason] (cond
                                (seq value) [value nil]
                                (nil? default) [nil (if (nil? value) :unset :empty)]
                                (seq default) [default nil]
                                :else [nil :empty-default])]
          (if reason
            {:error {:var var-name :reason reason}}
            (do (.append sb (subs s pos (.start m)))
                (.append sb result)
                (recur (.end m)))))
        (do (.append sb (subs s pos))
            {:value (str sb)})))))

(defn expand-path
  "Expand ~ and $HOME in path string, normalize separators.
   Works on both Windows and Unix."
  [path]
  (when path
    (str (fs/path
          (-> path
              (str/replace #"^~(?=[/\\]|$)" (get-home))
              expand-vars)))))

(defn parse-mount-string
  "Split mount string 'source' or 'source:dest' at its first colon, skipping
   the one in a leading Windows drive letter (X:/). Returns [source dest];
   dest is nil for a source-only mount and keeps any :ro or :rw suffix."
  [mount-str]
  (if (re-matches #"^[A-Za-z]:[/\\].*" mount-str)
    (if-let [idx (str/index-of mount-str ":" 2)]
      [(subs mount-str 0 idx) (subs mount-str (inc idx))]
      [mount-str nil])
    (if-let [idx (str/index-of mount-str ":")]
      [(subs mount-str 0 idx) (subs mount-str (inc idx))]
      [mount-str nil])))

(defn container-home
  "Home folder inside the Sandbox for host `home`: the same path on Unix,
   /home/developer on Windows."
  [home]
  (if (fs/windows?) "/home/developer" home))

(defn mount-dest
  "Container path for a `mounts` entry with host `source` (already expanded)
   and `dest` as written, which may be nil. An explicit dest is the user's
   container path and is trusted as written, except that a ~ alone or before
   / or : becomes the container home; a source-only entry mounts at the same
   path on Unix and under /home/developer on Windows."
  [source dest]
  (cond
    dest (str/replace dest #"^~(?=[/:]|$)" (str/re-quote-replacement (container-home (get-home))))
    (fs/windows?) (str (container-home (get-home)) "/" (fs/file-name source))
    :else source))

(defn config-dir
  "Get aishell config directory path (~/.aishell)."
  []
  (str (fs/path (get-home) ".aishell")))

(defn state-dir
  "Get platform-appropriate state directory for aishell.
   Windows: LOCALAPPDATA/aishell (fallback to XDG default)
   Unix: XDG_STATE_HOME/aishell or ~/.local/state/aishell"
  []
  (if (fs/windows?)
    (let [localappdata (System/getenv "LOCALAPPDATA")
          fallback (str (fs/path (get-home) ".local" "state"))]
      (str (fs/path (or localappdata fallback) "aishell")))
    (let [xdg-state (or (System/getenv "XDG_STATE_HOME")
                        (str (fs/path (get-home) ".local" "state")))]
      (str (fs/path xdg-state "aishell")))))

(defn ensure-dir
  "Create directory if it doesn't exist. Returns the path."
  [dir]
  (when-not (fs/exists? dir)
    (fs/create-dirs dir))
  dir)

(def project-config-dir-names
  "Recognized project config dir names, in filesystem-precedence order.
   .sandbox is a full alias for .aishell for repos that want no \"ai\"
   naming in their tree. Scope is the project dir only — there is no
   ~/.sandbox; the global config dir stays ~/.aishell."
  [".aishell" ".sandbox"])

(defn resolve-project-config-dir
  "Return the active project config dir name (\".aishell\" or \".sandbox\")
   for project-dir by inspecting the filesystem.

   - exactly one present → that name
   - neither present     → \".aishell\" (default)
   - both present        → throws ex-info, caught at the CLI error boundary
     so every command fails the same way.

   Matches the literal lowercase names only — no casing tolerance on the
   dir name itself."
  [project-dir]
  (let [present (filterv #(fs/exists? (fs/path project-dir %))
                         project-config-dir-names)]
    (if (= 2 (count present))
      (throw (ex-info (str "Found both .aishell/ and .sandbox/ — use only one. "
                           "Remove or rename one so aishell can pick a single "
                           "project config directory.")
                      {:project-dir (str project-dir)}))
      (or (first present) ".aishell"))))

(defn- active-config-dir-file
  "Path to file-name in project-dir's active config dir."
  [project-dir file-name]
  (str (fs/path project-dir (resolve-project-config-dir project-dir) file-name)))

(defn project-config-path
  "Get path to project config file (<active-dir>/config.yaml) relative to given dir.
   The active dir is .aishell or .sandbox per resolve-project-config-dir."
  [project-dir]
  (active-config-dir-file project-dir "config.yaml"))

(defn local-config-path
  "Get path to the Local config (<active-dir>/config.local.yaml) relative to
   given dir, in the same active dir as project-config-path."
  [project-dir]
  (active-config-dir-file project-dir "config.local.yaml"))

(defn vscode-imageconfigs-dir
  "Get platform-appropriate path to VSCode Dev Containers imageConfigs directory.
   Windows: %APPDATA%/Code/User/globalStorage/ms-vscode-remote.remote-containers/imageConfigs
   macOS: ~/Library/Application Support/Code/User/globalStorage/ms-vscode-remote.remote-containers/imageConfigs
   WSL2: /mnt/c/Users/<name>/AppData/Roaming/Code/... (resolved via cmd.exe + wslpath)
   Linux: ~/.config/Code/User/globalStorage/ms-vscode-remote.remote-containers/imageConfigs"
  []
  (let [subpath ["Code" "User" "globalStorage" "ms-vscode-remote.remote-containers" "imageConfigs"]]
    (cond
      (fs/windows?)
      (let [appdata (or (System/getenv "APPDATA")
                        (str (fs/path (get-home) "AppData" "Roaming")))]
        (str (apply fs/path appdata subpath)))

      (= "Mac OS X" (System/getProperty "os.name"))
      (str (apply fs/path (get-home) "Library" "Application Support" subpath))

      (wsl2?)
      (if-let [appdata (wsl2-windows-appdata)]
        (str (apply fs/path appdata subpath))
        ;; Fallback if cmd.exe/wslpath unavailable
        (let [config-home (or (System/getenv "XDG_CONFIG_HOME")
                              (str (fs/path (get-home) ".config")))]
          (str (apply fs/path config-home subpath))))

      :else ;; Native Linux
      (let [config-home (or (System/getenv "XDG_CONFIG_HOME")
                            (str (fs/path (get-home) ".config")))]
        (str (apply fs/path config-home subpath))))))
