(ns aishell.playbook
  "Playbooks: folders of Skills a config declares under `playbooks`.

   `resolve` turns a merged config into a delivery plan: the Skills to mount,
   the layout errors that stop the start, and the host folders aishell creates
   first so Docker does not create them as root (ADR 0014). It reads the
   filesystem and writes nothing."
  (:refer-clojure :exclude [resolve])
  (:require [babashka.fs :as fs]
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
  "True for a string entry with no #, which names a folder. `resolve` does
   not deliver other entries yet; git Playbooks (url#sha) are aix-01m8q499wkem."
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

(defn- folder-playbook
  "Skills and errors of one folder Playbook. Skill folders are the
   directories directly under skills/, by name; dot-folders are skipped."
  [entry project-dir]
  (let [path (entry-path entry project-dir)]
    (if-not (fs/directory? path)
      {:skills [] :errors [(str "Playbook " entry " not found: " path)]}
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
             :errors (vec (keep :error results))}))))))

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

   With no Skills, :host-dirs is empty."
  [config project-dir home]
  (let [results (map #(folder-playbook % project-dir)
                     (filter folder-entry? (:playbooks config)))
        skills (vec (mapcat :skills results))]
    {:skills skills
     :errors (vec (mapcat :errors results))
     :host-dirs (if (seq skills) (host-dirs (:mounts config) home) [])}))

(defn claude-add-dir
  "The folder Claude Code gets with --add-dir for `plan`, or nil when the
   plan has no Skills."
  [plan]
  (when (seq (:skills plan)) claude-playbook-dir))
