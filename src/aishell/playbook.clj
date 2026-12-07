(ns aishell.playbook
  "Playbooks a config declares under `playbooks`: git repositories held at a
   Playbook pin, or local folders, each holding Skills under skills/.

   `resolve` turns a merged config into a delivery plan: the Skills to
   deliver, the folder Playbook roots to bind, the errors that stop the
   start, the warnings to print, the `mounts` entries to leave out, the host folders aishell creates first so Docker
   does not create them as root (ADR 0014), and the git pins the Playbook
   cache lacks. It reads the filesystem and writes nothing. `fetch!` runs git
   on the host to fill the Playbook cache, and `prepare!` resolves, fetches
   and resolves again. `record-use!` stamps each cached pin a start uses, and
   `prune-candidates` and `prune!` pick and remove the pins left unused;
   `pin` resolves a tag or branch to the entry that pins it. Of the public
   functions, only `fetch!`, `prepare!`, `record-use!` and `prune!` write."
  (:refer-clojure :exclude [resolve])
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [aishell.harness :as harness]
            [aishell.util :as util]))

(def claude-playbook-dir
  "Container-only folder passed to Claude Code with --add-dir. The entrypoint
   creates it with a .claude/skills link to ~/.agents/skills."
  "/aishell/claude-playbooks")

(def folder-root-dir
  "Container-only folder holding the read-only root bind of each folder
   Playbook, as <folder-root-dir>/<name>. The entrypoint links each selected
   Skill of the Playbook from ~/.agents/skills into its skills/ (ADR 0014)."
  "/aishell/playbooks")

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
   project folder. A map entry without a pin has its source read the same
   way. An entry that is absolute once ~ and variables are expanded, and any
   entry that is not a folder entry, is left as written."
  [entries config-dir]
  (let [anchor (fn [entry]
                 (if (and (folder-entry? entry)
                          (not (fs/absolute? (util/expand-path entry))))
                   (str (fs/normalize (fs/path config-dir entry)))
                   entry))]
    (if (sequential? entries)
      (mapv (fn [entry]
              (if (and (map? entry) (not (contains? entry :pin)))
                (update entry :source anchor)
                (anchor entry)))
            entries)
      entries)))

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

(defn- agent-skills-name?
  "True when `s` follows the Agent Skills name rule
   (https://agentskills.io/specification): a-z, 0-9 and -, not starting or
   ending with -, no --, 1 to 64 characters."
  [s]
  (boolean (and (<= (count s) 64)
                (re-matches #"[a-z0-9]+(-[a-z0-9]+)*" s))))

(def ^:private name-rule-text
  " breaks the Agent Skills name rule: a-z, 0-9 and -, not starting or ending with -, no --, at most 64 characters")

(defn- printable
  "`s` quoted with pr-str, each character outside printable ASCII that
   pr-str leaves turned into a \\uXXXX escape, so no control character
   reaches the terminal raw."
  [s]
  (apply str (map #(if (<= 32 (int %) 126) % (format "\\u%04x" (int %))) (pr-str s))))

(defn- check-skill
  "Either {:skill ...} or {:error msg} for Skill folder `dir` of Playbook
   `pb`. A folder name outside the Agent Skills name rule is quoted with
   `printable` in the error."
  [{:keys [label name]} dir]
  (let [folder (str (fs/file-name dir))
        skill-md (fs/path dir "SKILL.md")
        skill-head #(str "Playbook " label ": Skill " %)
        prefix (skill-head folder)]
    (cond
      (not (agent-skills-name? folder))
      {:error (str (skill-head (printable folder)) name-rule-text)}

      (not (fs/regular-file? skill-md))
      {:error (str prefix " has no SKILL.md")}

      :else
      (let [text (try (slurp (str skill-md)) (catch Exception e e))
            skill-name (when (string? text) (skill-md-name text))]
        (cond
          (instance? Exception text)
          {:error (str prefix ": cannot read SKILL.md: " (.getMessage ^Exception text))}

          (nil? skill-name)
          {:error (str prefix ": SKILL.md has no name")}

          (not= skill-name folder)
          {:error (str prefix ": SKILL.md name \"" skill-name "\" does not match its folder")}

          :else
          {:skill {:playbook label :playbook-name name :name folder :host-path (str dir)}})))))

(defn- playbook-skills
  "Skills, errors and warnings of the Playbook `pb` found at folder `path`.
   Skill folders are the directories directly under skills/, by name;
   dot-folders are skipped. With a :filter, only the folders it names are
   taken and checked, and a name with no folder is an error."
  [{:keys [label] skill-filter :filter :as pb} path]
  (let [skills-dir (fs/path path "skills")
        dirs (when (fs/directory? skills-dir)
               (try
                 (->> (fs/list-dir skills-dir)
                      (filter fs/directory?)
                      (remove #(str/starts-with? (str (fs/file-name %)) "."))
                      (map #(str (fs/file-name %)))
                      sort
                      vec)
                 (catch Exception e e)))]
    (cond
      (instance? Exception dirs)
      {:skills []
       :errors [(str "Playbook " label ": cannot read " skills-dir ": "
                     (.getMessage ^Exception dirs))]}

      (nil? dirs)
      {:skills [] :errors []
       :warnings [(str "Playbook " label " has no skills/ folder in " path "; it delivers no Skills")]}

      :else
      (let [missing (when skill-filter (remove (set dirs) skill-filter))
            selected (if skill-filter (filter (set skill-filter) dirs) dirs)
            results (map #(check-skill pb (fs/path path "skills" %)) selected)]
        {:skills (vec (keep :skill results))
         :errors (into (vec (keep :error results))
                       (for [skill missing]
                         (str "Playbook " label ": skills filter names " skill
                              ", which is not a Skill folder under its skills/")))}))))

(defn- folder-playbook
  "Skills, errors and warnings of one folder Playbook."
  [{:keys [label path] :as pb}]
  (if-not (fs/directory? path)
    {:skills [] :errors [(str "Playbook " label " not found: " path)]}
    (playbook-skills pb path)))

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

(defn- pin-dir
  "The Playbook cache folder of git Playbook `url` at `sha`, under `home`."
  [home url sha]
  (str (fs/path (cache-root home) (url-hash url) sha)))

(defn- git-pin
  "Either {:url :sha} for git entry url#sha, the pin lowercased, or {:error
   msg} when the URL is empty or the pin is not a full 40-hex commit sha.
   Errors name the Playbook by `label`."
  [entry label]
  (let [i (str/last-index-of entry "#")
        url (subs entry 0 i)
        pin (subs entry (inc i))]
    (cond
      (str/blank? url)
      {:error (str "Playbook " label ": no URL before #;"
                   " a git Playbook is <url>#<full commit sha>")}

      (not (re-matches #"[0-9a-fA-F]{40}" pin))
      {:error (str "Playbook " label ": pin \"" pin "\" is not a full commit sha;"
                   " a # marks a git Playbook, <url>#<full commit sha>,"
                   " held at the full 40-character commit sha")}

      :else
      {:url url :sha (str/lower-case pin)})))

(defn- contained-skills
  "Keep the Skills in `found` whose folder, symlinks followed, lies inside
   the checkout `dir`; each other Skill becomes an error naming the Playbook
   by `label`, so a committed symlink cannot mount a host folder."
  [label dir {:keys [skills errors] :as found}]
  (let [root (str (fs/real-path dir) "/")
        inside? #(str/starts-with? (str (fs/real-path (:host-path %))) root)]
    (assoc found
           :skills (filterv inside? skills)
           :errors (into (vec errors)
                         (for [skill skills :when (not (inside? skill))]
                           (str "Playbook " label ": Skill " (:name skill)
                                " leads outside the pinned checkout"))))))

(defn- checkout?
  "True when pin folder `dir` holds a file. Git checks out files, while
   Docker, given a missing bind source, makes only folders, so a pin folder
   without a file is not a checkout."
  [dir]
  (and (fs/directory? dir)
       (try
         (with-open [paths (java.nio.file.Files/walk (fs/path dir) (make-array java.nio.file.FileVisitOption 0))]
           (.anyMatch paths (reify java.util.function.Predicate
                              (test [_ p] (fs/regular-file? p)))))
         (catch Exception _ false))))

(defn- git-playbook
  "Skills, errors and warnings of one git Playbook from its cached checkout,
   with the checkout's folder under :pin, or the pin to fetch under :fetch
   when the Playbook cache lacks it or its folder is not a checkout
   (`checkout?`)."
  [{:keys [label url sha] :as pb} home]
  (let [dir (pin-dir home url sha)]
    (if (checkout? dir)
      (assoc (contained-skills label dir (playbook-skills pb dir)) :pin dir)
      {:skills [] :errors [] :fetch [{:playbook label :url url :sha sha :dir dir}]})))

(def ^:private map-keys
  "The keys a map entry may carry."
  #{:source :pin :skills :name})

(defn- entry-label
  "How errors and warnings name the Playbook of `entry`: a string entry as
   written, a map entry by its source, with its name when given. A string
   entry holding a character outside printable ASCII, and a name outside the
   Agent Skills name rule, are shown through `printable`."
  [entry]
  (cond
    (map? entry) (let [n (:name entry)]
                   (str (:source entry)
                        (when (string? n)
                          (str " (" (if (agent-skills-name? n) n (printable n)) ")"))))
    (string? entry) (if (every? #(<= 32 (int %) 126) entry) entry (printable entry))
    :else (pr-str entry)))

(defn- entry-spec
  "Either {:spec string :filter names-or-nil :name name-or-nil} for a
   Playbook entry, or {:error msg}. A map entry becomes the string it stands
   for: source#pin with a pin, else source."
  [entry]
  (if (string? entry)
    {:spec entry}
    (let [label (entry-label entry)
          {:keys [source pin skills name]} entry
          unknown (when (map? entry) (sort (map clojure.core/name (remove map-keys (keys entry)))))]
      (cond
        (not (map? entry))
        {:error (str "Playbook entry " label " must be a string or a map")}

        (seq unknown)
        {:error (str "Playbook " label ": unknown key " (str/join ", " unknown)
                     "; a map entry takes source, pin, skills and name")}

        (or (not (string? source)) (str/blank? source))
        {:error (str "Playbook entry " (pr-str entry) ": source must be a non-blank string")}

        (and (some? pin) (str/includes? source "#"))
        {:error (str "Playbook " label ": source holds a # and pin is given; write the pin in one of them")}

        (and (some? skills) (not (and (sequential? skills) (every? string? skills))))
        {:error (str "Playbook " label ": skills must be a list of Skill names")}

        (and (contains? entry :name) (not (and (string? name) (not (str/blank? name)))))
        {:error (str "Playbook " label ": name must be a non-blank string")}

        :else
        {:spec (if (some? pin) (str source "#" pin) source)
         :filter (some-> skills vec)
         :name name}))))

(defn- git-basename
  "The repository name of a git URL: the last path segment, .git dropped."
  [url]
  (let [trimmed (-> url (str/replace #"/+$" "") (str/replace #"\.git$" ""))]
    (last (str/split trimmed #"[/:]"))))

(defn- playbook-of
  "The Playbook an entry declares: its label, spec, filter, explicit :name,
   :default-name, :kind (:folder or :git), :key (its identity for dedupe) and
   the folder :path or git :url and :sha. Or {:error msg}."
  [entry project-dir]
  (let [{:keys [spec error] :as parsed} (entry-spec entry)
        label (entry-label entry)]
    (cond
      error parsed

      (folder-entry? spec)
      (let [path (entry-path spec project-dir)]
        (assoc parsed :label label :kind :folder :path path :key [:folder path]
               :default-name (str (fs/file-name path))))

      :else
      (let [{:keys [url sha error]} (git-pin spec label)]
        (if error
          {:error error}
          (assoc parsed :label label :kind :git :url url :sha sha :key [:git url sha]
                 :default-name (git-basename url)))))))

(defn- union-filters
  "Union of two skills filters; nil (every Skill) wins."
  [a b]
  (when (and a b) (vec (distinct (concat a b)))))

(defn- dedupe-playbooks
  "Collapse Playbooks with the same :key into the first, unioning their
   filters. An explicit name on either one names the result; two different
   explicit names are an error. Returns {:playbooks :errors}."
  [playbooks]
  (reduce (fn [{:keys [playbooks errors] :as acc} pb]
            (if-let [i (first (keep-indexed #(when (= (:key %2) (:key pb)) %1) playbooks))]
              (let [kept (nth playbooks i)]
                (if (and (:name kept) (:name pb) (not= (:name kept) (:name pb)))
                  (assoc acc :errors (conj errors (str "Playbook " (:label kept) " is declared twice, named "
                                                       (:name kept) " and " (:name pb))))
                  (assoc acc :playbooks (assoc playbooks i (-> kept
                                                               (update :filter union-filters (:filter pb))
                                                               (update :name #(or % (:name pb))))))))
              (assoc acc :playbooks (conj playbooks pb))))
          {:playbooks [] :errors []}
          playbooks))

(defn- name-errors
  "An error for each Playbook name two Playbooks share."
  [playbooks]
  (for [[n group] (group-by :name playbooks)
        :when (next group)]
    (str "Playbooks " (str/join " and " (map :label group)) " share the name " n
         "; give each a different name")))

(defn- name-rule-errors
  "An error for each Playbook, folder or git, whose name breaks the Agent
   Skills name rule. A folder Playbook's name is the path segment of its root
   bind under `folder-root-dir`."
  [playbooks]
  (for [{:keys [label name]} playbooks
        :when (not (agent-skills-name? name))]
    (str "Playbook " label ": name " (printable name) name-rule-text
         "; give the Playbook a name that follows it")))

(defn- read-only-dest?
  "True when `dest`, a `mounts` entry's part after its source, carries a ro
   or readonly option after its container path, alone or in a comma list
   such as ro,z."
  [dest]
  (boolean (some #{"ro" "readonly"}
                 (mapcat #(str/split % #",") (rest (str/split (str dest) #":"))))))

(defn- path-forms-of
  "`path` normalized and absolute, plus its real path when it exists: the
   forms Docker may resolve a bind source to."
  [path]
  (let [p (fs/normalize (fs/absolutize path))]
    (cond-> #{(str p)}
      (fs/exists? p) (conj (str (fs/real-path p))))))

(defn- writable-parent-warnings
  "A warning for each folder Playbook in `roots` whose root lies strictly
   inside the source of a read-write `mounts` entry: a running Sandbox can
   replace that root before the next start. A mount of the root itself does
   not warn, since the root is then the mount and cannot be replaced from
   inside it."
  [roots mounts]
  (for [{:keys [label host-path]} roots
        m mounts
        :let [[source dest] (util/parse-mount-string (str m))]
        :when (not (read-only-dest? dest))
        :let [sources (path-forms-of (util/expand-path source))]
        :when (some (fn [[root src]] (and (not= root src) (fs/starts-with? root src)))
                    (for [root (path-forms-of host-path) src sources] [root src]))]
    (str "Playbook " label " lies inside the read-write mounts entry " m
         ": a running Sandbox can replace its folder before the next start;"
         " mount that folder read-only, or keep the Playbook outside it")))

(defn- skill-collision-errors
  "An error for each Skill name two Playbooks provide."
  [skills]
  (for [[n group] (group-by :name skills)
        :let [labels (distinct (map :playbook group))]
        :when (next labels)]
    (str "Skill " n " is provided by Playbook " (str/join " and Playbook " labels)
         "; pick one with a skills: filter")))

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
   its ancestors, as {:entry :source :dest}. Read the way build-mount-args reads
   them: a missing source is skipped, and a trailing :ro or :rw option is not
   part of the container path."
  [mounts target]
  (for [m mounts
        :let [[source dest] (util/parse-mount-string (str m))
              source (util/expand-path source)]
        :when (fs/exists? source)
        :let [dest (clean-container-path (first (str/split (util/mount-dest source dest) #":")))]
        :when (or (= dest target) (str/starts-with? target (str dest "/")))]
    {:entry m :source source :dest dest}))

(defn- shown-host-folder
  "{:entry :host} for the deepest bind in `mounts` covering ~/.agents/skills,
   as Docker would pick it: the `mounts` entry and the host folder it shows
   at ~/.agents/skills, which may not exist. Nil when no bind covers it."
  [mounts home]
  (let [target (skills-target home)]
    (when-let [{:keys [entry source dest]} (last (sort-by (comp count :dest)
                                                          (covering-binds mounts target)))]
      (let [rel (str/replace (subs target (count dest)) #"^/+" "")]
        {:entry entry :host (if (str/blank? rel) source (str (fs/path source rel)))}))))

(defn- harness-clash-warnings
  "A warning for each delivered Skill whose name is also a Skill folder in
   an enabled Harness's own host skills folder; `state` says which Harnesses
   are enabled."
  [skills state home]
  (for [{:keys [label skills-path]} (harness/enabled-harnesses state)
        :when skills-path
        {:keys [playbook name host-path]} skills
        :let [own (str (apply fs/path home (conj skills-path name)))]
        :when (fs/directory? own)]
    (str "Playbook " playbook " Skill " name " (" host-path ") shares its name with "
         label "'s own Skill " own)))

(defn resolve
  "Delivery plan for merged `config`, the project folder, the host home and
   the setup `state` (nil reads as no Harness enabled):

     :skills          [{:playbook label :playbook-name name :name folder
                        :host-path path}], in entry order
     :skill-mounts    the entries of :skills to mount one by one: those of git
                      Playbooks
     :folder-roots    [{:name name :host-path root :skills names}], one per
                      folder Playbook that delivers Skills, in entry order:
                      the root to bind read-only under `folder-root-dir` and
                      the Skills to link from ~/.agents/skills
     :errors          messages naming the Playbook, and the Skill when one is
                      at fault; any one stops the start
     :warnings        messages to print before the start, which goes on
     :dropped-mounts  the `mounts` entries, as written, that target exactly
                      ~/.agents/skills and stay out of the docker argv
     :host-dirs       host folders to create before the start, owned by the user
     :fetch           [{:playbook label :url url :sha pin :dir cache-dir}], the
                      git pins the Playbook cache lacks, each once, for `fetch!`
     :pins            the Playbook cache folders of the cached git
                      Playbooks, each once, for `record-use!`
     :playbooks       [{:name :label :kind (:folder or :git) :source (folder
                        path or git URL) :pin (git only) :cached? (true for
                        a folder) :skills (the names of its delivered
                        Skills)}], one per
                      Playbook after duplicates collapse, in entry order; an
                      entry that does not parse is left out

   A map entry {source, pin, skills, name} means the string source#pin (or
   source). Entries for the same Playbook (one folder, or one URL at one pin)
   collapse into one, their skills filters unioned. With no Skills,
   :dropped-mounts and :host-dirs are empty and only the no skills/ warning
   applies. It reads the Playbook cache, never the network."
  [config project-dir home state]
  (let [entries (let [p (:playbooks config)] (if (sequential? p) p []))
        parsed (map #(playbook-of % project-dir) entries)
        {:keys [playbooks] dup-errors :errors} (dedupe-playbooks (vec (remove :error parsed)))
        playbooks (mapv #(assoc % :name (or (:name %) (:default-name %))) playbooks)
        results (map #(if (= :folder (:kind %)) (folder-playbook %) (git-playbook % home)) playbooks)
        skills (vec (mapcat :skills results))
        errors (vec (concat (keep :error parsed) dup-errors (name-errors playbooks) (name-rule-errors playbooks)
                            (mapcat :errors results) (skill-collision-errors skills)))
        target (skills-target home)
        mounts (:mounts config)
        dropped (if (seq skills)
                  (vec (distinct (for [{:keys [entry dest]} (covering-binds mounts target)
                                       :when (= dest target)]
                                   entry)))
                  [])
        kept (remove (set dropped) mounts)
        shown (when (seq skills) (shown-host-folder kept home))
        folders (set (keep #(when (= :folder (:kind %)) (:path %)) playbooks))
        roots (vec (for [[pb result] (map vector playbooks results)
                         :when (and (= :folder (:kind pb)) (seq (:skills result)))]
                     {:label (:label pb) :name (:name pb) :host-path (:path pb)
                      :skills (mapv :name (:skills result))}))]
    {:skills skills
     :errors errors
     :warnings (vec (concat
                     (mapcat :warnings results)
                     (for [m dropped]
                       (str "mounts entry " m " is left out: aishell owns ~/.agents/skills while"
                            " Playbooks deliver Skills; declare the folder that holds them under"
                            " skills/ as a Playbook to keep those Skills"))
                     (when-let [{:keys [entry host]} shown]
                       (when (and (fs/directory? host)
                                  (not (folders (str (fs/normalize (fs/parent host))))))
                         [(str "mounts entry " entry ": " host " is hidden by Playbooks;"
                               " declare " (fs/parent host) " as a Playbook to keep those Skills")]))
                     (harness-clash-warnings skills state home)
                     (writable-parent-warnings roots kept)))
     :folder-roots (mapv #(dissoc % :label) roots)
     :skill-mounts (let [folder-names (set (map :name roots))]
                     (vec (remove #(folder-names (:playbook-name %)) skills)))
     :dropped-mounts dropped
     :host-dirs (if-let [{:keys [host]} shown] (if (fs/exists? host) [] [host]) [])
     :fetch (->> (mapcat :fetch results)
                 (reduce (fn [acc pin] (if (some #(= (:dir pin) (:dir %)) acc) acc (conj acc pin))) []))
     :pins (vec (distinct (keep :pin results)))
     :playbooks (mapv (fn [{:keys [kind sha] :as pb} result]
                        (cond-> {:name (:name pb)
                                 :label (:label pb)
                                 :kind kind
                                 :source (if (= :folder kind) (:path pb) (:url pb))
                                 :cached? (empty? (:fetch result))
                                 :skills (mapv :name (:skills result))}
                          (= :git kind) (assoc :pin sha)))
                      playbooks results)}))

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

(defn- git-error
  "The error text of a failed git run of `command`: git's stderr, or the
   exit code when git printed nothing."
  [command {:keys [exit err]}]
  (let [err (str/trim (str err))]
    (if (str/blank? err) (str "git " command " exited " exit) err)))

(defn- git!
  "Run git with `args` in `dir`. Returns nil on success, else git's error
   text, or the exit code when git printed nothing."
  [dir & args]
  (let [result (shell-git dir args)]
    (when-not (zero? (:exit result))
      (git-error (first args) result))))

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
   same pin first wins; its copy is kept. A folder at `dir` that is not a
   checkout (`checkout?`) is first renamed aside to a .prune- folder, which
   prune removes a day later. Returns nil, or an error."
  [tmp dir]
  (try
    (when (and (fs/directory? dir) (not (checkout? dir)))
      (java.nio.file.Files/move (fs/path dir)
                                (fs/path (fs/parent dir) (str ".prune-" (fs/file-name dir) "-" (random-uuid)))
                                (make-array java.nio.file.CopyOption 0)))
    ;; Files/move, unlike fs/move, never moves tmp into an existing dir
    (java.nio.file.Files/move (fs/path tmp) (fs/path dir) (make-array java.nio.file.CopyOption 0))
    nil
    (catch Exception e
      (when-not (checkout? dir)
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
  [config project-dir home state on-fetch]
  (let [plan (resolve config project-dir home state)]
    (if (or (seq (:errors plan)) (empty? (:fetch plan)))
      plan
      (if-let [{:keys [error]} (fetch! (:fetch plan) on-fetch)]
        (assoc plan :errors [error])
        (resolve config project-dir home state)))))

(defn claude-add-dir
  "The folder Claude Code gets with --add-dir for `plan`, or nil when the
   plan has no Skills."
  [plan]
  (when (seq (:skills plan)) claude-playbook-dir))


(defn- ls-remote-refs
  "{:refs map} of refname to commit for the refs `git ls-remote` lists for
   `ref` in `url`, a peeled annotated tag in place of its tag object, or
   {:error msg}."
  [url ref]
  (let [{:keys [exit out] :as result} (shell-git (util/get-home) ["ls-remote" "--" url ref (str ref "^{}")])]
    (if-not (zero? exit)
      {:error (str "cannot read " url ": " (git-error "ls-remote" result))}
      (let [pairs (for [line (str/split-lines (str out))
                        :let [[sha refname] (str/split line #"\t")]
                        :when (and sha refname)]
                    [refname sha])
            tags (into {} (remove #(str/ends-with? (first %) "^{}")) pairs)
            peeled (into {} (keep (fn [[refname sha]]
                                    (when (str/ends-with? refname "^{}")
                                      [(subs refname 0 (- (count refname) 3)) sha])))
                         pairs)]
        {:refs (merge tags peeled)}))))

(defn- rule-name
  "`s` made to follow the Agent Skills name rule: lowercased, each run of
   characters outside a-z and 0-9 turned into one -, cut to 64 characters,
   with no - at either end. \"playbook\" when nothing is left."
  [s]
  (let [n (-> (str/lower-case s)
              (str/replace #"[^a-z0-9]+" "-")
              (str/replace #"^-|-$" ""))
        n (str/replace (subs n 0 (min 64 (count n))) #"-$" "")]
    (if (str/blank? n) "playbook" n)))

(defn pin
  "The ready-to-paste Playbook entry for `ref` of the repository at `url`,
   resolved on the host with `git ls-remote` and the user's credentials:
   {:entry \"- <url>#<sha>  # <ref>\"}, with :warning when a tag and a branch
   named `ref` point at different commits. The exact refname wins, then
   refs/tags/<ref>, then refs/heads/<ref> (the gitrevisions order); an
   annotated tag gives its commit. When the repository name breaks the Agent
   Skills name rule, :entry is a map entry of source, pin and a name made by
   `rule-name`, since the default name would stop the start. {:error msg}
   when git fails or no ref matches. Writes nothing."
  [url ref]
  (let [{:keys [refs error]} (ls-remote-refs url ref)
        tag (get refs (str "refs/tags/" ref))
        head (get refs (str "refs/heads/" ref))
        sha (or (get refs ref) tag head)]
    (cond
      error {:error error}
      (nil? sha) {:error (str ref " does not name a tag or branch in " url)}
      :else (cond-> {:entry (let [basename (git-basename url)]
                              (if (agent-skills-name? basename)
                                (str "- " url "#" sha "  # " ref)
                                (str "- source: " url "\n  pin: " sha "  # " ref
                                     "\n  name: " (rule-name basename))))}
              (and (nil? (get refs ref)) tag head (not= tag head))
              (assoc :warning (str ref " is both a tag and a branch; using the tag's commit " tag
                                   ", not refs/heads/" ref " at " head))))))

(defn record-use!
  "Stamp now as the last use of each Playbook cache folder in the plan's
   :pins, as the folder's modification time. A folder that is missing or cannot be stamped
   is passed over: a start never fails on a stamp."
  [plan]
  (let [now (java.nio.file.attribute.FileTime/from (java.time.Instant/now))]
    (doseq [dir (:pins plan)]
      (try
        (when (fs/directory? dir) (fs/set-last-modified-time dir now))
        (catch Exception _ nil)))))

(defn declared-pin-dirs
  "The Playbook cache folders of the git Playbooks the `configs` declare (a project
   config and the global config, say; nil entries are skipped), read the way
   `resolve` reads entries. An entry that does not parse declares nothing."
  [configs project-dir home]
  (set (for [config configs
             :let [entries (:playbooks config)]
             :when (sequential? entries)
             entry entries
             :let [{:keys [kind url sha]} (playbook-of entry project-dir)]
             :when (= :git kind)]
         (pin-dir home url sha))))

(defn- visible-dirs
  "The directories directly in `dir` whose names do not start with a dot."
  [dir]
  (if (fs/directory? dir)
    (->> (fs/list-dir dir)
         (filter fs/directory?)
         (remove #(str/starts-with? (str (fs/file-name %)) "."))
         (map str))
    []))

(defn- last-used
  "The last-use stamp of pin folder `dir`, an Instant, or nil when it is gone."
  [dir]
  (try (.toInstant ^java.nio.file.attribute.FileTime (fs/last-modified-time dir))
       (catch Exception _ nil)))

(defn pin-label
  "Playbook cache folder `dir` of a pin as <url-hash>/<sha>, the name prune
   shows."
  [dir]
  (str (fs/file-name (fs/parent dir)) "/" (fs/file-name dir)))

(defn- path-forms
  "`path` as written and, when it exists, with symlinks resolved."
  [path]
  (cond-> #{(str path)}
    (fs/exists? path) (conj (str (fs/real-path path)))))

(def prune-age
  "How long a pin goes unused before `prune-candidates` selects it without
   all?."
  (java.time.Duration/ofDays 30))

(def leftover-age
  "How old a .tmp- folder of a fetch or a .prune- folder of a prune must be
   before `prune-candidates` takes it as left behind by one that was killed."
  (java.time.Duration/ofDays 1))

(defn- leftovers
  "The .tmp- and .prune- folders in each <url-hash> folder under `home`
   last modified more than `leftover-age` before `now`, as [{:dir
   :last-used :leftover true}]. A younger one may belong to a fetch or prune
   still running."
  [home now]
  (let [cutoff (.minus ^java.time.Instant now ^java.time.Duration leftover-age)]
    (for [hash-dir (visible-dirs (cache-root home))
          dir (fs/list-dir hash-dir)
          :let [name (str (fs/file-name dir))
                used (last-used dir)]
          :when (and (fs/directory? dir)
                     (or (str/starts-with? name ".tmp-") (str/starts-with? name ".prune-"))
                     used
                     (.isBefore ^java.time.Instant used cutoff))]
      {:dir (str dir) :last-used used :leftover true})))

(defn prune-candidates
  "The cached pins to prune, oldest last use first, as [{:dir :last-used}].
   Lists <cache>/<url-hash>/<sha> under `home`, skipping dot-folders such as
   a fetch's temporary folder. A pin in `declared` (cache folders, see
   `declared-pin-dirs`) is spared, and so is a pin that is a path in
   `mounted`, the mount sources of the running containers, or holds one.
   Without `all?`, only a pin last used more than `prune-age` before `now`
   is a candidate. The .tmp- and .prune- folders a killed fetch or prune
   left (see `leftovers`) are candidates too, with :leftover true, whatever
   `all?`."
  [{:keys [home now declared mounted all?]}]
  (let [cutoff (.minus ^java.time.Instant now ^java.time.Duration prune-age)
        sources (into #{} (mapcat path-forms) mounted)
        in-use? (fn [dir]
                  (let [forms (path-forms dir)]
                    (or (some (set declared) forms)
                        (some (fn [form]
                                (some #(or (= % form) (str/starts-with? % (str form "/"))) sources))
                              forms))))]
    (->> (visible-dirs (cache-root home))
         (mapcat visible-dirs)
         (keep (fn [dir]
                 (when-let [used (last-used dir)]
                   (when (and (not (in-use? dir))
                              (or all? (.isBefore used cutoff)))
                     {:dir dir :last-used used}))))
         (concat (leftovers home now))
         (sort-by :last-used)
         vec)))

(defn- remove-pin!
  "Remove one candidate pin or leftover. Returns its :result: :removed,
   :gone when it no longer exists, :skipped when its last use changed since
   it was listed, or :error with :error msg."
  [{:keys [dir leftover] :as candidate}]
  (let [used (last-used dir)]
    (cond
      (nil? used) :gone
      (not= used (:last-used candidate)) :skipped
      :else
      (let [parent (fs/parent dir)
            ;; A rename within the same folder is atomic: the pin is whole or absent
            doomed (if leftover
                     dir
                     (fs/path parent (str ".prune-" (fs/file-name dir) "-" (random-uuid))))]
        (when-not leftover
          (java.nio.file.Files/move (fs/path dir) doomed (make-array java.nio.file.CopyOption 0)))
        (fs/delete-tree doomed)
        (when (empty? (fs/list-dir parent))
          (try (fs/delete parent) (catch Exception _ nil)))
        :removed))))

(defn prune!
  "Remove each candidate `prune-candidates` returned from the Playbook
   cache. A pin whose last use changed since it was listed is skipped, so a
   start that used it meanwhile keeps it. Each pin is renamed aside before it
   is deleted, so no start reads a half-removed checkout; a leftover is
   deleted where it is. An <url-hash> folder left empty goes too. Returns
   [{:dir :result}], :result one of :removed, :skipped, :gone or :error, the
   last with :error msg."
  [candidates]
  (mapv (fn [{:keys [dir] :as candidate}]
          (try
            {:dir dir :result (remove-pin! candidate)}
            (catch java.nio.file.NoSuchFileException _
              {:dir dir :result :gone})
            (catch Exception e
              {:dir dir :result :error :error (.getMessage e)})))
        candidates))
