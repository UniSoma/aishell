(ns aishell.playbook
  "Playbooks a config declares under `playbooks`: git repositories held at a
   Playbook pin, or local folders, each holding Skills under skills/.

   `resolve` turns a merged config into a delivery plan: the Skills to mount,
   the layout errors that stop the start, the host folders aishell creates
   first so Docker does not create them as root (ADR 0014), and the git pins
   the cache lacks. It reads the filesystem and writes nothing. `fetch!` runs
   git on the host to fill the pin cache, and `prepare!` resolves, fetches and
   resolves again; those two are the only public functions here that write."
  (:refer-clojure :exclude [resolve])
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [aishell.util :as util]))

(def claude-playbook-dir
  "Container-only folder passed to Claude Code with --add-dir. The entrypoint
   creates it with a .claude/skills link to ~/.agents/skills."
  "/aishell/claude-playbooks")

(defn skills-target
  "Container path of the aishell-owned ~/.agents/skills."
  [home]
  (str (util/container-home home) "/.agents/skills"))

(defn folder-entry?
  "True for a string entry with no #, which names a folder. A string entry
   with a # is a git Playbook, url#sha."
  [entry]
  (and (string? entry) (not (str/includes? entry "#"))))

(defn anchor-global-entries
  "Read each relative folder entry of the global config's `playbooks`
   against `config-dir` (~/.aishell), so it keeps its meaning after the merge
   with a project config, whose relative entries `resolve` reads against the
   project folder. An entry that is absolute once ~ and variables are
   expanded, and any entry that is not a folder entry, is left as written."
  [entries config-dir]
  (if (sequential? entries)
    (mapv (fn [entry]
            (if (and (folder-entry? entry)
                     (not (fs/absolute? (util/expand-path entry))))
              (str (fs/normalize (fs/path config-dir entry)))
              entry))
          entries)
    entries))

(defn- entry-path
  "Absolute host path of a folder entry: ~ expanded, a relative path read
   against the project folder. Global config entries arrive already absolute
   (see `anchor-global-entries`)."
  [entry project-dir]
  (let [expanded (util/expand-path entry)]
    (str (fs/normalize (if (fs/absolute? expanded)
                         (fs/path expanded)
                         (fs/path project-dir expanded))))))

(defn- skill-md-name
  "The frontmatter name of SKILL.md text, or nil when it has none."
  [text]
  (when-let [[_ front] (re-find #"(?s)\A---\r?\n(.*?)\r?\n---" text)]
    (let [parsed (try (yaml/parse-string front) (catch Exception _ nil))]
      (when (map? parsed)
        (some-> (:name parsed) str)))))

(defn- check-skill
  "Either {:skill ...} or {:error msg} for Skill folder `dir` of Playbook
   `entry`."
  [entry dir]
  (let [folder (str (fs/file-name dir))
        skill-md (fs/path dir "SKILL.md")
        prefix (str "Playbook " entry ": Skill " folder)]
    (cond
      (not (fs/regular-file? skill-md))
      {:error (str prefix " has no SKILL.md")}

      :else
      (let [text (try (slurp (str skill-md)) (catch Exception e e))
            name (when (string? text) (skill-md-name text))]
        (cond
          (instance? Exception text)
          {:error (str prefix ": cannot read SKILL.md: " (.getMessage ^Exception text))}

          (nil? name)
          {:error (str prefix ": SKILL.md has no name")}

          (not= name folder)
          {:error (str prefix ": SKILL.md name \"" name "\" does not match its folder")}

          :else
          {:skill {:playbook entry :name folder :host-path (str dir)}})))))

(defn- playbook-skills
  "Skills and errors of Playbook `entry` found at folder `path`. Skill
   folders are the directories directly under skills/, by name; dot-folders
   are skipped."
  [entry path]
  (let [skills-dir (fs/path path "skills")
        dirs (when (fs/directory? skills-dir)
               (try
                 (->> (fs/list-dir skills-dir)
                      (filter fs/directory?)
                      (remove #(str/starts-with? (str (fs/file-name %)) "."))
                      (sort-by #(str (fs/file-name %)))
                      vec)
                 (catch Exception e e)))]
    (if (instance? Exception dirs)
      {:skills []
       :errors [(str "Playbook " entry ": cannot read " skills-dir ": "
                     (.getMessage ^Exception dirs))]}
      (let [results (map #(check-skill entry (fs/path path "skills" (str (fs/file-name %)))) dirs)]
        {:skills (vec (keep :skill results))
         :errors (vec (keep :error results))}))))

(defn- folder-playbook
  "Skills and errors of one folder Playbook."
  [entry project-dir]
  (let [path (entry-path entry project-dir)]
    (if-not (fs/directory? path)
      {:skills [] :errors [(str "Playbook " entry " not found: " path)]}
      (playbook-skills entry path))))

(defn cache-root
  "Host folder holding one checkout per Playbook pin, as
   <url-hash>/<sha>/."
  [home]
  (str (fs/path home ".aishell" "cache" "playbooks")))

(defn- url-hash
  "First 16 hex characters of the SHA-256 of `url` as written."
  [url]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")
        bytes (.digest md (.getBytes ^String url "UTF-8"))]
    (subs (apply str (map #(format "%02x" (bit-and % 0xff)) bytes)) 0 16)))

(defn- git-pin
  "Either {:url :sha} for git entry url#sha, the pin lowercased, or {:error
   msg} when the URL is empty or the pin is not a full 40-hex commit sha."
  [entry]
  (let [i (str/last-index-of entry "#")
        url (subs entry 0 i)
        pin (subs entry (inc i))]
    (cond
      (str/blank? url)
      {:error (str "Playbook " entry ": no URL before #;"
                   " a git Playbook is <url>#<full commit sha>")}

      (not (re-matches #"[0-9a-fA-F]{40}" pin))
      {:error (str "Playbook " entry ": pin \"" pin "\" is not a full commit sha;"
                   " a git Playbook is held at the full 40-character commit sha")}

      :else
      {:url url :sha (str/lower-case pin)})))

(defn- contained-skills
  "Keep the Skills of git Playbook `entry` whose folder, symlinks followed,
   lies inside its checkout `dir`; each other Skill becomes an error, so a
   committed symlink cannot mount a host folder."
  [entry dir {:keys [skills errors]}]
  (let [root (str (fs/real-path dir) "/")
        inside? #(str/starts-with? (str (fs/real-path (:host-path %))) root)]
    {:skills (filterv inside? skills)
     :errors (into (vec errors)
                   (for [skill skills :when (not (inside? skill))]
                     (str "Playbook " entry ": Skill " (:name skill)
                          " leads outside the pinned checkout")))}))

(defn- git-playbook
  "Skills and errors of one git Playbook from its cached checkout, or the pin
   to fetch under :fetch when the cache lacks it."
  [entry home]
  (let [{:keys [url sha error]} (git-pin entry)]
    (if error
      {:skills [] :errors [error]}
      (let [dir (str (fs/path (cache-root home) (url-hash url) sha))]
        (if (fs/directory? dir)
          (contained-skills entry dir (playbook-skills entry dir))
          {:skills [] :errors [] :fetch [{:playbook entry :url url :sha sha :dir dir}]})))))

(defn- clean-container-path
  "A container path in the form Docker compares it: . and empty segments
   dropped, .. applied, no trailing slash. The root is \"\"."
  [s]
  (->> (str/split s #"/")
       (reduce (fn [acc seg]
                 (case seg
                   ("" ".") acc
                   ".." (if (seq acc) (pop acc) acc)
                   (conj acc seg)))
               [])
       (map #(str "/" %))
       (apply str)))

(defn- covering-binds
  "Binds from `mounts` whose container path is ~/.agents/skills or one of
   its ancestors, as {:source :dest}. Read the way build-mount-args reads
   them: a missing source is skipped, and a trailing :ro or :rw option is not
   part of the container path."
  [mounts target]
  (for [m mounts
        :let [[source dest] (util/parse-mount-string (str m))
              source (util/expand-path source)]
        :when (fs/exists? source)
        :let [dest (clean-container-path (first (str/split (util/mount-dest source dest) #":")))]
        :when (or (= dest target) (str/starts-with? target (str dest "/")))]
    {:source source :dest dest}))

(defn- host-dirs
  "The host folder under the deepest bind covering ~/.agents/skills, as
   Docker would pick it, when that folder is missing."
  [mounts home]
  (let [target (skills-target home)]
    (if-let [{:keys [source dest]} (last (sort-by (comp count :dest)
                                                  (covering-binds mounts target)))]
      (let [rel (str/replace (subs target (count dest)) #"^/+" "")
            host (if (str/blank? rel) source (str (fs/path source rel)))]
        (if (fs/exists? host) [] [host]))
      [])))

(defn resolve
  "Delivery plan for merged `config`, the project folder and the host home:

     :skills     [{:playbook entry :name folder :host-path path}], in entry order
     :errors     messages naming the Playbook, and the Skill when one is at
                 fault; any one stops the start
     :host-dirs  host folders to create before the start, owned by the user
     :fetch      [{:playbook entry :url url :sha pin :dir cache-dir}], the
                 git pins the cache lacks, each once, for `fetch!`

   With no Skills, :host-dirs is empty. It reads the cache, never the
   network."
  [config project-dir home]
  (let [results (map #(if (folder-entry? %)
                        (folder-playbook % project-dir)
                        (git-playbook % home))
                     (filter string? (:playbooks config)))
        skills (vec (mapcat :skills results))]
    {:skills skills
     :errors (vec (mapcat :errors results))
     :host-dirs (if (seq skills) (host-dirs (:mounts config) home) [])
     :fetch (->> (mapcat :fetch results)
                 (reduce (fn [acc pin] (if (some #(= (:dir pin) (:dir %)) acc) acc (conj acc pin))) []))}))

(defn- host-env
  "The environment aishell was started with."
  []
  (into {} (System/getenv)))

(def ^:private git-location-vars
  "Variables that point git at a repository, index or config other than the
   folder it runs in (`git rev-parse --local-env-vars`, plus GIT_NAMESPACE and
   GIT_INTERNAL_SUPER_PREFIX). Credential and ssh variables are not among them."
  #{"GIT_DIR" "GIT_WORK_TREE" "GIT_INDEX_FILE" "GIT_OBJECT_DIRECTORY"
    "GIT_ALTERNATE_OBJECT_DIRECTORIES" "GIT_COMMON_DIR" "GIT_NAMESPACE"
    "GIT_PREFIX" "GIT_CONFIG" "GIT_CONFIG_PARAMETERS" "GIT_CONFIG_COUNT"
    "GIT_GRAFT_FILE" "GIT_IMPLICIT_WORK_TREE" "GIT_INTERNAL_SUPER_PREFIX"
    "GIT_NO_REPLACE_OBJECTS" "GIT_REPLACE_REF_BASE" "GIT_SHALLOW_FILE"})

(defn- git-env
  "The host environment without `git-location-vars`, so git works on the
   folder aishell chose."
  []
  (into {} (remove (comp git-location-vars key)) (host-env)))

(defn- shell-git
  "Run git with `args` in `dir`, capturing its output. Returns the process
   result whatever the exit code."
  [dir args]
  (try
    (apply p/shell {:dir (str dir) :env (git-env) :out :string :err :string :continue true}
           "git" args)
    (catch java.io.IOException e
      {:exit 127 :out "" :err (str "cannot run git: " (.getMessage e))})))

(defn- git!
  "Run git with `args` in `dir`. Returns nil on success, else git's error
   text, or the exit code when git printed nothing."
  [dir & args]
  (let [{:keys [exit err]} (shell-git dir args)]
    (when-not (zero? exit)
      (let [err (str/trim (str err))]
        (if (str/blank? err) (str "git " (first args) " exited " exit) err)))))

(defn- run-steps
  "Run each git argv in `steps` in `dir`, stopping at the first failure.
   Returns nil, or that failure's error."
  [dir steps]
  (some #(apply git! dir %) steps))

(defn- fetch-direct
  "Fetch commit `sha` alone from `url` into empty folder `dir` and check
   it out. Returns nil, or git's error."
  [dir url sha]
  (run-steps dir [["init" "-q"]
                  ["fetch" "-q" "--depth" "1" "--" url sha]
                  ["checkout" "-q" "--detach" "FETCH_HEAD"]]))

(defn- fetch-clone
  "Clone all of `url` into empty folder `dir` and check out `sha`.
   Returns nil, or git's error."
  [dir url sha]
  (run-steps dir [["clone" "-q" "--no-checkout" "--" url "."]
                  ["checkout" "-q" "--detach" sha]]))

(defn- head-sha
  "The commit checked out in `dir`, or nil."
  [dir]
  (let [{:keys [exit out]} (shell-git dir ["rev-parse" "HEAD"])]
    (when (zero? exit) (str/trim out))))

(defn- empty-dir!
  "Delete everything inside `dir`, keeping `dir`."
  [dir]
  (doseq [f (fs/list-dir dir)] (fs/delete-tree f)))

(defn- place!
  "Rename verified checkout `tmp` to `dir`. Another start that placed the
   same pin first wins; its copy is kept. Returns nil, or an error."
  [tmp dir]
  (try
    ;; Files/move, unlike fs/move, never moves tmp into an existing dir
    (java.nio.file.Files/move (fs/path tmp) (fs/path dir) (make-array java.nio.file.CopyOption 0))
    nil
    (catch Exception e
      (when-not (fs/directory? dir)
        (str "cannot place the checkout at " dir ": " (.getMessage e))))))

(defn- fetch-one
  "Fill the cache folder of one pin. Returns nil, or {:playbook :error}."
  [{:keys [playbook url sha dir]}]
  (let [fail (fn [msg] {:playbook playbook
                        :error (str "Playbook " playbook ": cannot fetch pin " sha ": " msg)})
        tmp (try
              (fs/create-dirs (fs/parent dir))
              (str (fs/create-temp-dir {:dir (fs/parent dir) :prefix ".tmp-"}))
              (catch Exception e e))]
    (if (instance? Exception tmp)
      (fail (str "cannot create a folder in " (fs/parent dir) ": " (.getMessage ^Exception tmp)))
      (try
        (let [failure (when (fetch-direct tmp url sha)
                        (empty-dir! tmp)
                        (fetch-clone tmp url sha))
              failure (or failure
                          (let [head (head-sha tmp)]
                            (when (not= head sha)
                              (str "checked out " (or head "no commit") ", expected " sha))))]
          (if failure
            (fail failure)
            (do (fs/delete-tree (fs/path tmp ".git"))
                (some-> (place! tmp dir) fail))))
        (finally
          (when (fs/exists? tmp) (fs/delete-tree tmp)))))))

(defn fetch!
  "Fill the cache for each pin of a plan's :fetch, on the host, with the
   user's git and credentials. Each pin tries a direct fetch of its sha, then
   a full clone; the checkout must be at the pin, and appears under its cache
   folder only then, without .git. Calls `on-fetch` with each pin before
   fetching it. Stops at the first failure and returns it as {:playbook
   entry :error msg}, naming the Playbook and git's error; returns nil when
   every pin is cached."
  ([pins] (fetch! pins nil))
  ([pins on-fetch]
   (some (fn [pin]
           (when on-fetch (on-fetch pin))
           (fetch-one pin))
         pins)))

(defn prepare!
  "The delivery plan after fetching: `resolve`, then, when it has no errors,
   `fetch!` the pins it lacks (calling `on-fetch` with each) and `resolve`
   again. A failed fetch comes back as the plan's only error."
  [config project-dir home on-fetch]
  (let [plan (resolve config project-dir home)]
    (if (or (seq (:errors plan)) (empty? (:fetch plan)))
      plan
      (if-let [{:keys [error]} (fetch! (:fetch plan) on-fetch)]
        (assoc plan :errors [error])
        (resolve config project-dir home)))))

(defn claude-add-dir
  "The folder Claude Code gets with --add-dir for `plan`, or nil when the
   plan has no Skills."
  [plan]
  (when (seq (:skills plan)) claude-playbook-dir))
