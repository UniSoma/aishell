(ns aishell.harness
  "The harness registry: the ordered, closed collection of harness descriptors
   from which every harness-dependent behavior in aishell derives.

   A descriptor is pure data, with no functions. It records one Harness's identity,
   canonical label, state and version keys, capabilities, install source,
   config paths, own skills folder, passthrough environment variables,
   fixed runtime environment policy and the subprocess credential scrub its
   `subprocess_env_scrub` config key turns on. Capabilities are presence-based: no `:alias` key means
   no shell alias, no `:config-paths` means nothing to mount.

   The rest of this namespace derives from the registry (lookups, setup flag
   text, the harness volume config, the alias filter, and the single argv
   interpreter that both the container launch path and the shell-alias
   builder call), apart from the skip-permissions override, which reads the
   host environment.")

;; ---------------------------------------------------------------------------
;; Descriptor schema
;;
;;   :id                       identity keyword (`:claude`), also the hash key
;;   :label                    canonical long label, used in all user-facing output
;;   :subcommand               `aishell <subcommand>` and the launch command name
;;   :state-key                setup-state boolean, always `:with-<id>`
;;   :version-key              setup-state version pin, always `:<id>-version`
;;   :fixed-args               argv flags always inserted before user args
;;   :skip-permissions-flag    flag added when skip-permissions is in effect
;;   :add-dir-flag             flag that points the harness at an extra
;;                             directory; presence = it reads Playbook Skills
;;                             only through one (ADR 0014)
;;   :alias                    presence = emits a shell alias in the sandbox;
;;                             {:always? bool}; false means "only when it has args"
;;   :install                  {:kind :npm|:github-release, …}
;;                             :github-release names :repo, :asset (with an
;;                             {arch} placeholder), :binary, :tag-prefix and
;;                             :checksums (ADR 0009)
;;   :config-paths             [{:path [".claude"] :type :dir|:file} …], home-relative
;;   :skills-path              the harness's own host skills folder, home-relative,
;;                             as path components; a Playbook Skill of the same
;;                             name there gets a warning
;;   :credentials-file-env     env var naming a host credentials file to mount
;;                             read-only; absent when the harness has none
;;   :env-passthrough          host env vars forwarded when set, in declared order
;;   :runtime-env              fixed runtime environment policy: {"VAR" "value"}
;;                             entries applied when enabled. Precedence is
;;                             config `env` < `:runtime-env` < `docker_args`
;;                             (ADR 0008), so aishell keeps update ownership
;;                             while `docker_args` stays the escape hatch
;;   :subprocess-env-scrub     what the `subprocess_env_scrub` config key adds
;;                             when on, so the harness strips credential-named
;;                             variables from its tool children:
;;                             {:runtime-env {"VAR" "value"}} or {:fixed-args […]}
;; ---------------------------------------------------------------------------

(def registry
  "Every supported harness, in user-facing display order."
  [{:id :claude
    :label "Claude Code"
    :subcommand "claude"
    :state-key :with-claude
    :version-key :claude-version
    :skip-permissions-flag "--dangerously-skip-permissions"
    :add-dir-flag "--add-dir"
    :alias {:always? true}
    :install {:kind :npm :package "@anthropic-ai/claude-code"}
    :config-paths [{:path [".claude"] :type :dir}
                   {:path [".claude.json"] :type :file}]
    :skills-path [".claude" "skills"]
    :env-passthrough ["ANTHROPIC_API_KEY"]
    :runtime-env {"DISABLE_AUTOUPDATER" "1"}
    :subprocess-env-scrub {:runtime-env {"CLAUDE_CODE_SUBPROCESS_ENV_SCRUB" "1"}}}

   {:id :opencode
    :label "OpenCode"
    :subcommand "opencode"
    :state-key :with-opencode
    :version-key :opencode-version
    :alias {:always? false}
    :install {:kind :npm :package "@opencode/cli"}
    :config-paths [{:path [".config" "opencode"] :type :dir}
                   {:path [".local" "share" "opencode"] :type :dir}]
    :skills-path [".config" "opencode" "skills"]
    :env-passthrough ["OPENAI_API_KEY" "ANTHROPIC_API_KEY" "GROQ_API_KEY"
                      "OPENCODE_API_KEY" "AZURE_OPENAI_API_KEY" "AZURE_OPENAI_ENDPOINT"]}

   {:id :codex
    :label "Codex CLI"
    :subcommand "codex"
    :state-key :with-codex
    :version-key :codex-version
    :fixed-args ["-c" "check_for_update_on_startup=false"]
    :alias {:always? true}
    :install {:kind :npm :package "@openai/codex"}
    :config-paths [{:path [".codex"] :type :dir}]
    :skills-path [".codex" "skills"]
    :env-passthrough ["OPENAI_API_KEY" "CODEX_API_KEY"]
    :subprocess-env-scrub {:fixed-args ["-c" "shell_environment_policy.ignore_default_excludes=false"]}}

   {:id :copilot
    :label "GitHub Copilot CLI"
    :subcommand "copilot"
    :state-key :with-copilot
    :version-key :copilot-version
    :alias {:always? true}
    :install {:kind :npm :package "@github/copilot"}
    :config-paths [{:path [".copilot"] :type :dir}]
    :skills-path [".copilot" "skills"]
    :env-passthrough ["COPILOT_GITHUB_TOKEN" "COPILOT_GH_HOST"]
    :runtime-env {"COPILOT_AUTO_UPDATE" "false"}}

   {:id :gemini
    :label "Gemini CLI"
    :subcommand "gemini"
    :state-key :with-gemini
    :version-key :gemini-version
    :alias {:always? false}
    :install {:kind :npm :package "@google/gemini-cli"}
    :config-paths [{:path [".gemini"] :type :dir}]
    :skills-path [".gemini" "skills"]
    :credentials-file-env "GOOGLE_APPLICATION_CREDENTIALS"
    :env-passthrough ["GEMINI_API_KEY" "GOOGLE_API_KEY" "GOOGLE_CLOUD_PROJECT"
                      "GOOGLE_CLOUD_LOCATION" "GOOGLE_APPLICATION_CREDENTIALS"]}

   {:id :pi
    :label "Pi coding agent"
    :subcommand "pi"
    :state-key :with-pi
    :version-key :pi-version
    :alias {:always? false}
    :install {:kind :npm :package "@earendil-works/pi-coding-agent"}
    :config-paths [{:path [".pi"] :type :dir}]
    :skills-path [".pi" "agent" "skills"]
    :env-passthrough ["PI_CODING_AGENT_DIR"]
    :runtime-env {"PI_SKIP_VERSION_CHECK" "true"}}

   {:id :omp
    :label "oh-my-pi (omp)"
    :subcommand "omp"
    :state-key :with-omp
    :version-key :omp-version
    :alias {:always? false}
    :install {:kind :github-release
              :repo "can1357/oh-my-pi"
              :asset "omp-linux-{arch}"
              :binary "omp"
              :tag-prefix "v"
              :checksums "SHA256SUMS.txt"}
    :config-paths [{:path [".omp"] :type :dir}]
    :skills-path [".omp" "agent" "skills"]
    ;; Leaves out PI_CODING_AGENT_DIR and PI_CONFIG_DIR: omp reads pi's names,
    ;; so a host value meant for pi would redirect omp's config.
    :env-passthrough ["OMP_PROFILE" "ANTHROPIC_API_KEY" "OPENAI_API_KEY"
                      "GEMINI_API_KEY" "OPENROUTER_API_KEY" "GROQ_API_KEY"
                      "XAI_API_KEY" "MISTRAL_API_KEY" "DEEPSEEK_API_KEY"]}])

(defn enabled-harnesses
  "The descriptors whose setup-state flag is on in `state`, in registry order."
  [state]
  (filter #(get state (:state-key %)) registry))

(defn descriptor
  "The descriptor for `id`, or nil when the registry has no such harness."
  [id]
  (first (filter #(= id (:id %)) registry)))

(defn for-subcommand
  "The descriptor a user reaches by typing `subcommand`, or nil when no harness
   answers to that name. Callers dispatching on a command-line word want this
   rather than `descriptor`, which keys on the internal id."
  [subcommand]
  (when subcommand
    (first (filter #(= subcommand (:subcommand %)) registry))))

;; ---------------------------------------------------------------------------
;; Registry derivations
;; ---------------------------------------------------------------------------

(defn setup-flag-desc
  "Help text for a descriptor's `--with-<id>` setup flag, derived from the
   canonical label."
  [{:keys [label]}]
  (str "Include " label " (optional: =VERSION)"))

(defn subcommands
  "Every harness subcommand, in display order."
  []
  (mapv :subcommand registry))

(defn volume-harnesses-enabled?
  "Whether `state` enables any harness, all of which live in the shared
   harness volume. Gates volume creation, population and repopulation."
  [state]
  (boolean (some #(get state (:state-key %)) registry)))

(defn volume-config
  "Canonical, hash-bearing description of the harness volume `state` asks for:
   a vector of `[id version]` pairs for every enabled harness, sorted by id
   so registry (display) order can never affect it. An unpinned harness
   carries the version \"latest\"."
  [state]
  (->> registry
       (filter #(get state (:state-key %)))
       (map (fn [{:keys [id version-key]}]
              [id (or (get state version-key) "latest")]))
       (sort-by first)
       vec))

(defn alias-emitters
  "Descriptors that get a shell alias inside the sandbox. Those with
   `[:alias :always?]` false emit only when they carry arguments."
  []
  (filterv :alias registry))

;; ---------------------------------------------------------------------------
;; Skip-permissions override
;; ---------------------------------------------------------------------------

(def skip-permissions-env-var
  "Host env var that overrides the skip-permissions default."
  "AISHELL_SKIP_PERMISSIONS")

(defn skip-permissions?
  "Whether skip-permissions is in effect, given the raw value of
   AISHELL_SKIP_PERMISSIONS. On by default; only the literal \"false\" opts out."
  [env-value]
  (not= "false" env-value))

;; ---------------------------------------------------------------------------
;; The argv interpreter
;; ---------------------------------------------------------------------------

(defn runtime-env
  "The fixed runtime environment `descriptor` sets in its Sandbox, as
   [var value] pairs: its `:runtime-env`, then, when `subprocess-env-scrub?`
   is true, the env its `:subprocess-env-scrub` adds."
  [descriptor {:keys [subprocess-env-scrub?]}]
  (cond-> (vec (:runtime-env descriptor))
    subprocess-env-scrub? (into (get-in descriptor [:subprocess-env-scrub :runtime-env]))))

(defn launch-argv
  "Final launch argv for `descriptor` under the given runtime inputs:

     :skip-permissions?      whether the skip-permissions override is in effect
     :subprocess-env-scrub?  whether the `subprocess_env_scrub` config key is
                             on, which adds the descriptor's scrub args after
                             its fixed args
     :playbook-dir           the extra directory, whose .claude/skills links to
                             ~/.agents/skills, for a harness that reads Playbook
                             Skills only through one, or nil
     :default-args           `harness_args` defaults from config
     :cli-args               arguments the user passed on the command line

   Config defaults precede CLI args so that CLI args win by position."
  [descriptor {:keys [skip-permissions? subprocess-env-scrub? playbook-dir default-args cli-args]}]
  (let [{:keys [subcommand fixed-args skip-permissions-flag add-dir-flag]} descriptor
        scrub-args (get-in descriptor [:subprocess-env-scrub :fixed-args])
        prefix (cond-> [subcommand]
                 (and skip-permissions? skip-permissions-flag) (conj skip-permissions-flag)
                 (seq fixed-args) (into fixed-args)
                 (and subprocess-env-scrub? (seq scrub-args)) (into scrub-args)
                 ;; One token: Claude's --add-dir takes several values, so a separate
                 ;; value would let it swallow the user's prompt or subcommand
                 (and playbook-dir add-dir-flag) (conj (str add-dir-flag "=" playbook-dir)))]
    (into prefix (concat default-args cli-args))))
