(ns aishell.check
  "Pre-flight validation checks without container execution.
   Runs the same checks that happen before harness/shell launch,
   reporting status for each without starting any container."
  (:require [clojure.string :as str]
            [babashka.fs :as fs]
            [aishell.docker :as docker]
            [aishell.docker.base :as base]
            [aishell.docker.build :as build]
            [aishell.docker.naming :as naming]
            [aishell.docker.run :as docker-run]
            [aishell.docker.extension :as ext]
            [aishell.harness :as harness]
            [aishell.config :as config]
            [aishell.state :as state]
            [aishell.validation :as validation]
            [aishell.detection.core :as detection]
            [aishell.detection.gitignore :as gitignore]
            [aishell.detection.formatters :as formatters]
            [aishell.output :as output]
            [aishell.playbook :as playbook]
            [aishell.util :as util]))

(def GREEN (if (output/colors-enabled?) "\u001b[0;32m" ""))

(defn- check-mark [] (str GREEN (if (output/utf8-output?) "✓" "+") output/NC))
(defn- cross-mark [] (str output/RED (if (output/utf8-output?) "✗" "x") output/NC))
(defn- warn-mark [] (str output/YELLOW "!" output/NC))

(defn- print-status
  "Print a status line: ✓/✗/!/- label"
  [status label]
  (let [mark (case status
               :ok   (check-mark)
               :fail (cross-mark)
               :warn (warn-mark)
               :info "-")]
    (println (str "  " mark " " label))))

(defn- check-docker
  "Check Docker availability and daemon status."
  []
  (cond
    (not (docker/docker-available?))
    (do (print-status :fail "Docker is not installed")
        :fail)

    (not (docker/docker-running?))
    (do (print-status :fail "Docker daemon is not running")
        :fail)

    :else
    (do (print-status :ok "Docker is available")
        :ok)))

(defn- check-setup-state
  "Check if setup state exists. Returns state map or nil."
  []
  (if-let [s (state/read-state)]
    (do (print-status :ok (str "Setup state found (built: "
                               (or (:build-time s) "unknown") ")"))
        s)
    (do (print-status :fail (str "No setup found. Run: " output/CYAN "aishell setup" output/NC))
        nil)))

(defn- check-base-image
  "Print whether the Base image exists. Returns its tag, or nil when it is
   missing."
  []
  (if (docker/image-exists? base/base-image-tag)
    (do (print-status :ok (str "Base image exists: " base/base-image-tag))
        base/base-image-tag)
    (do (print-status :fail (str "Base image not found: " base/base-image-tag))
        nil)))

(defn- check-base-dockerfile
  "Print whether ~/.aishell/Dockerfile exists and, when it does, whether
   the Base image needs a rebuild from it."
  []
  (if (base/base-dockerfile-exists?)
    (if (base/needs-base-rebuild?)
      (print-status :warn "Base image: built from ~/.aishell/Dockerfile — needs rebuild")
      (print-status :ok "Base image: built from ~/.aishell/Dockerfile"))
    (print-status :ok "Base image: default (alias of the Foundation image)")))

(defn- check-foundation-staleness
  "Report whether the hash recorded in `state` marks the Foundation image
   stale (`build/foundation-stale?`). Warns when `state` holds no hash."
  [state]
  (if-let [stored-hash (state/foundation-hash state)]
    (if (build/foundation-stale? stored-hash)
      (print-status :warn (str "Image may be stale. Run " output/CYAN "aishell update" output/NC " to rebuild"))
      (print-status :ok "Foundation image matches its embedded Dockerfile"))
    (print-status :warn "No Dockerfile hash stored (old build format)")))

(defn- check-harnesses
  "Report which harnesses are installed."
  [state]
  (doseq [{:keys [label state-key version-key]} harness/registry]
    (if (get state state-key)
      (let [ver (get state version-key)]
        (print-status :ok (str label " installed" (when ver (str " (" ver ")")))))
      (print-status :warn (str label " not installed")))))

(defn- check-extension
  "Print whether the project has a Project extension and whether its
   Extended image needs a rebuild."
  [project-dir base-tag]
  (if (ext/project-extension-path project-dir)
    (let [extended-tag (ext/compute-extended-tag project-dir)]
      (if (ext/needs-extended-rebuild? extended-tag base-tag project-dir)
        (print-status :warn "Project extension needs rebuild")
        (print-status :ok (str "Project extension is up to date: " extended-tag))))
    (print-status :ok (str "No Project extension ("
                           (util/resolve-project-config-dir project-dir)
                           "/Dockerfile)"))))

(defn- check-images
  "Report the Base image, Foundation image staleness, whether
   ~/.aishell/Dockerfile exists and the Base image needs a rebuild from it,
   and, when the Base image exists, the Project extension. Returns the Base image tag, or nil when
   the Base image is missing."
  [state project-dir]
  (let [base-tag (check-base-image)]
    (check-foundation-staleness state)
    (check-base-dockerfile)
    (when base-tag
      (check-extension project-dir base-tag))
    base-tag))

(defn- check-config
  "Validate the config files, list each one found, and return the loaded
   config. The Local config is listed only when it exists, with a warning
   when git tracks it or does not ignore it."
  [project-dir]
  (let [project-path (config/project-config-path project-dir)
        global-path (config/global-config-path)
        local-path (config/local-config-path project-dir)
        project-exists? (fs/exists? project-path)
        global-exists? (fs/exists? global-path)]
    (when global-exists?
      (print-status :ok (str "Global config: " global-path)))
    (when-not global-exists?
      (print-status :ok "No global config (optional)"))
    (when project-exists?
      (print-status :ok (str "Project config: " project-path)))
    (when-not project-exists?
      (print-status :ok "No project config (optional)"))
    (when (fs/exists? local-path)
      (print-status :ok (str "Local config: " local-path))
      (let [rel (str (util/resolve-project-config-dir project-dir) "/config.local.yaml")]
        (cond
          (gitignore/tracked? project-dir local-path)
          (print-status :warn (str "Local config is tracked by git; run: git rm --cached " rel))

          (false? (gitignore/gitignored? project-dir local-path))
          (print-status :warn (str "Local config is not gitignored; add " rel
                                   " to the .gitignore in the project directory")))))
    ;; Load config (this validates YAML and warns on unknown keys)
    (config/load-config project-dir)))

(defn- check-mounts
  "Check if configured mount sources exist."
  [cfg]
  (when-let [mounts (:mounts cfg)]
    (doseq [mount mounts]
      (let [mount-str (str mount)
            ;; Smart colon parsing: detect drive letter to avoid splitting on it
            source (if (re-matches #"^[A-Za-z]:[/\\].*" mount-str)
                     ;; Windows absolute path — extract source (before second colon, or entire string)
                     (if-let [idx (str/index-of mount-str ":" 2)]
                       (subs mount-str 0 idx)
                       mount-str)
                     ;; Unix path — extract before first colon
                     (first (str/split mount-str #":" 2)))
            source (util/expand-path source)]
        (if (fs/exists? source)
          (print-status :ok (str "Mount exists: " source))
          (print-status :warn (str "Mount not found: " source)))))))

(defn- playbook-line
  "Name a Playbook of a delivery plan as `check` shows it: its name, then its
   folder, or its URL and pin."
  [{:keys [name kind source pin]}]
  (str name ": " (if (= :git kind) (str source "#" pin) source)))

(defn- check-playbooks
  "Print the Playbooks section from the delivery plan `playbook/resolve`
   builds for `cfg`, without fetching: each Playbook with its Skills, or
   \"will fetch on start\" for a pin the Playbook cache lacks, then the plan's
   errors and warnings. Returns :fail when the plan has errors, since a start
   would stop on them. Prints nothing and returns nil when `cfg` declares no
   Playbooks."
  [cfg project-dir home state]
  (let [entries (:playbooks cfg)]
    (when (and (sequential? entries) (seq entries))
      (let [{:keys [playbooks errors warnings]} (playbook/resolve cfg project-dir home state)]
        (println (str output/BOLD "Playbooks" output/NC))
        (doseq [{:keys [cached? skills] :as pb} playbooks]
          (print-status :ok (playbook-line pb))
          (println (str "      " (cond
                                   (not cached?) "will fetch on start"
                                   (seq skills) (str "Skills: " (str/join ", " skills))
                                   :else "Skills: none"))))
        (run! #(print-status :fail %) errors)
        (run! #(print-status :warn %) warnings)
        (println)
        (when (seq errors) :fail)))))

(defn- check-security
  "Report the active Security profile, refused docker_args, mounts and env entries,
   and dangerous mount paths. Returns :fail when the profile is invalid or an
   entry is refused, since a launch would exit on either."
  [cfg]
  (let [failed? (atom false)
        fail! (fn [msg] (reset! failed? true) (print-status :fail msg))]
    (if-let [msg (config/security-profile-error cfg)]
      (fail! (str/replace msg "\n" " — "))
      (print-status :ok (str "Security profile: " (name (config/resolve-security-profile cfg)))))
    (if-let [entries (seq (docker-run/refused-entries cfg))]
      (doseq [{:keys [key entry]} entries]
        (fail! (str "Refused " key ": " entry " (aishell --unsafe-docker-args lets it through)")))
      (print-status :ok "No refused docker_args, mounts or env entries"))
    (when-let [mounts (:mounts cfg)]
      (doseq [msg (validation/check-dangerous-mounts mounts)]
        (print-status :warn msg)))
    (when @failed? :fail)))

(defn- check-sensitive-files
  "Scan for sensitive files in project directory."
  [project-dir cfg]
  (let [detection-config (get cfg :detection {})
        enabled? (get detection-config :enabled true)]
    (if-not enabled?
      (print-status :ok "Sensitive file detection disabled via config")
      (let [filtered (detection/scan-project project-dir detection-config)
            high-count (count (filter #(= :high (:severity %)) filtered))
            medium-count (count (filter #(= :medium (:severity %)) filtered))
            low-count (count (filter #(= :low (:severity %)) filtered))
            total (count filtered)]
        (if (zero? total)
          (print-status :ok "No sensitive files detected")
          (do
            (print-status (if (pos? high-count) :warn :ok)
                          (str total " sensitive file(s) detected"
                               " (" high-count " high, " medium-count " medium, " low-count " low)"))
            ;; Show details
            (let [sorted-groups (detection/group-by-severity filtered)]
              (doseq [[_severity items] sorted-groups]
                (doseq [finding items]
                  (println (str "      " (formatters/format-finding-line finding))))))))))))

(defn- check-claude-isolation
  "Report the effective Claude isolation mode. Only runs when Claude Code is
   installed. In project mode, also report the per-project state dir path and
   whether it exists, plus the effective credentials source (host-mounted vs
   project-local vs none yet)."
  [project-dir cfg state]
  (when (:with-claude state)
    (if (= :project (config/resolve-claude-isolation cfg))
      (do
        (print-status :ok "Claude isolation: project (per-project ~/.claude)")
        (let [dot-claude (naming/claude-dot-claude-dir project-dir)]
          (if (fs/exists? dot-claude)
            (print-status :ok (str "Claude project state dir: " dot-claude))
            (print-status :warn (str "Claude project state dir (created on first start): " dot-claude)))
          (let [host-creds (fs/path (util/get-home) ".claude" ".credentials.json")
                proj-creds (fs/path dot-claude ".credentials.json")]
            (cond
              (fs/exists? host-creds)
              (print-status :ok "Claude credentials: host-mounted")

              (fs/exists? proj-creds)
              (print-status :ok "Claude credentials: project-local (promoted on next start)")

              :else
              (print-status :warn "Claude credentials: none yet (login persists into project state dir)")))))
      (print-status :ok "Claude isolation: shared (host ~/.claude mounted wholesale)"))))

(defn- check-vscode
  "Report the VSCode setup option and, when it is on, the `code` CLI that
   `aishell vscode` needs."
  [state]
  (cond
    (not (:with-vscode state))
    (print-status :info "VSCode disabled (aishell setup --with-vscode)")

    (fs/which "code")
    (do
      (print-status :ok "VSCode 'code' CLI available (aishell vscode)")
      (print-status :ok (str "VSCode imageConfigs: " (util/vscode-imageconfigs-dir))))

    :else
    (print-status :warn "VSCode 'code' CLI not found (aishell vscode won't work)")))

(defn run-check
  "Run all pre-flight checks and report status. Exit the process with
   status 1 when any critical check fails."
  []
  (let [project-dir (System/getProperty "user.dir")
        critical-fail? (atom false)]

    (println)
    (println (str output/BOLD "Pre-flight checks" output/NC))
    (println (apply str (repeat 40 "-")))
    (println)

    (println (str output/BOLD "Docker" output/NC))
    (when (= :fail (check-docker))
      (reset! critical-fail? true))
    (println)

    (println (str output/BOLD "Setup" output/NC))
    (let [state (check-setup-state)]
      (if state
        (do
          (when-not (check-images state project-dir)
            (reset! critical-fail? true))

          (println)

          (println (str output/BOLD "Harnesses" output/NC))
          (check-harnesses state))
        (reset! critical-fail? true)))
    (println)

    (println (str output/BOLD "Configuration" output/NC))
    (let [cfg (check-config project-dir)]
      (println)

      (println (str output/BOLD "Mounts" output/NC))
      (if (seq (:mounts cfg))
        (check-mounts cfg)
        (print-status :ok "No mounts configured"))
      (println)

      (when (= :fail (check-playbooks cfg project-dir (util/get-home) (state/read-state)))
        (reset! critical-fail? true))

      (println (str output/BOLD "Security" output/NC))
      (when (= :fail (check-security cfg))
        (reset! critical-fail? true))
      (check-sensitive-files project-dir cfg)

      (check-claude-isolation project-dir cfg (state/read-state)))

    (println)

    (println (str output/BOLD "Tools" output/NC))
    (check-vscode (state/read-state))
    (if (fs/which "git")
      (print-status :ok "Git available")
      (print-status :warn "Git not found (git identity won't be forwarded to container)"))

    (println)
    (println (apply str (repeat 40 "-")))
    (if @critical-fail?
      (do
        (println (str (cross-mark) " Some critical checks failed"))
        (System/exit 1))
      (println (str (check-mark) " All critical checks passed")))))
