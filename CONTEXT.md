# aishell

Docker sandbox for AI coding harnesses: each project runs its harness (Claude Code, OpenCode, Codex, …) inside a per-project container, with shared base images and harness tooling.

## Language

**Harness**:
An AI coding CLI (Claude Code, OpenCode, Codex, Gemini, GitHub Copilot CLI, pi, omp) that aishell installs and runs inside a sandbox container. omp (oh-my-pi) is a fork of pi but a separate Harness; the two can be enabled side by side.
_Avoid_: agent, tool, AI; pi (for omp)

**Harness descriptor**:
The pure-data record of one Harness's facts: identity, canonical label, state and version keys, capabilities (subcommand, launch command, shell alias), install source, config paths, its own skills folder, passthrough environment variables, and fixed runtime environment policy.
_Avoid_: harness config, harness entry

**Harness registry**:
The ordered, closed collection of harness descriptors from which every harness-dependent behavior in aishell derives. Closed: users cannot add harnesses; new ones are added in aishell itself.
_Avoid_: harness list, harness table

**Global flag**:
One of aishell's own flags (`--verbose`, `--base-image`, `--unsafe`, `--unsafe-docker-args`, `--name`), which counts only before the subcommand; after a harness name the same flag belongs to the Harness. `--base-image`, `--unsafe`, `--unsafe-docker-args` and `--name` before a subcommand that does not use them are refused. `--json`, `--help` and `--version` are not Global flags.
_Avoid_: leading flag, top-level flag, global option

**Distro image**:
The upstream OS image the Foundation image is built FROM — `debian:trixie-slim`. It carries a minimum glibc version as a declared property (`>= 2.39`), asserted at build time; when a tool outruns the floor, the distro image is bumped rather than the tool vendored per-case.
_Avoid_: base image, OS image

**Foundation image**:
`aishell:foundation` — the bottom image layer, built from a Dockerfile embedded in aishell itself and identical for every user and project. Holds the OS packages, runtimes and shared tooling. Users never edit it; it rebuilds when its embedded content hash changes. A Foundation image built from embedded content other than the running aishell's is *stale*.
_Avoid_: base (for this layer), system image

**Foundation build date**:
When the Foundation image's OS packages were last fetched fresh: the time of its first or forced build, carried unchanged through cached rebuilds. A Foundation image whose build date is past the age limit, or unknown, is *out of date*.
_Avoid_: build time, last build, image age, stale (that is a content mismatch, not age)

**Pinned tool**:
A Foundation image tool whose exact version aishell controls: fetched from its upstream at a pinned version and moved only by a deliberate bump. Fossil, SQLite, CUE, uv, Babashka and gosu are Pinned tools.
_Avoid_: runtime (for gosu, CUE and the like), vendored tool

**Distro package**:
A Foundation image tool taken from the Distro image's package manager at whatever version it ships; aishell does not track its version, which moves when the Distro image does.
_Avoid_: system package (as a policy term; it is only the `aishell info` heading)

**Base image**:
`aishell:base` — the per-user layer between the Foundation image and the Project extension, built from `~/.aishell/Dockerfile` when one exists and otherwise a plain tag alias of the Foundation image. This is where a user's own machine-wide customizations go.
_Avoid_: foundation, global image

**Project extension**:
A project's optional Dockerfile, `.aishell/Dockerfile` (or `.sandbox/Dockerfile`), which extends the Base image with what that one project needs.
_Avoid_: project image, custom image, project Dockerfile

**Extended image**:
The per-project image built from a Project extension on top of the Base image, one per project. A project without a Project extension runs on the Base image directly.
_Avoid_: project image, custom image

**Project hash**:
The 8-character SHA-256 prefix of a project's canonicalized directory path. Keys everything aishell scopes per project (container names, per-project state).

**Sandbox**:
The Docker container a project's harness runs in, named `aishell-{project-hash}-{name}`.
_Avoid_: box, environment

**Sandbox user**:
The non-root user a **Harness** runs as inside a **Sandbox**, carrying the host user's uid and gid.
_Avoid_: root, the user (unqualified)

**Owning session**:
The session started by `aishell <harness>` or bare `aishell` (a shell), whose process holds the `docker run --rm` that created the Sandbox; when it exits, the Sandbox is removed and every Attached session on it dies. Every Sandbox has exactly one, except the `vscode` Sandbox that `aishell vscode` starts when none is running, which stops when its window closes or on `aishell vscode --stop`.
_Avoid_: main, parent, pane 1

**Attached session**:
A session joined to an existing Sandbox by `aishell attach` or `aishell vscode`, running as a `docker exec` guest. A VSCode window that `aishell vscode` opens in a Sandbox it did not start is one. Any number per Sandbox. It cannot outlive the Owning session and is not a process child of it.
_Avoid_: child, secondary, sub-session

**VSCode server volume**:
The aishell-managed Docker volume that holds the VSCode server and its extensions, mounted into every Sandbox when VSCode is enabled at setup, so a VSCode window joining any Sandbox finds them already installed. It never shares the host's own `~/.vscode-server`.
_Avoid_: vscode-server mount, VSCode cache

**Claude config**:
The slowly-changing Claude Code files a user deliberately curates and wants identical in every sandbox: skills, agents, commands, hooks, plugins, memory (CLAUDE.md), settings, credentials.

**Claude machine state**:
The PID- and socket-bearing runtime data Claude Code writes as it runs: supervisor/daemon registry, background jobs, session locks. Meaningful only within one machine/PID namespace, so sharing it across sandboxes corrupts it.
_Avoid_: cache, state (unqualified)

**Claude project data**:
Portable per-project records Claude Code accumulates: session transcripts and prompt history. Keyed by project path, inert across sandboxes, and shared in every isolation mode.
_Avoid_: history (as a category name)

**Claude isolation**:
Per-project choice of whether a sandbox shares the user's Claude machine state (`shared`, the default — today's behavior) or gets its own keyed by project hash (`project`). Claude config and Claude project data are shared in both modes.

**Security profile**:
The named bundle of restrictions a Sandbox runs under — `default` or `strict` — chosen per project. Governs capabilities, privilege escalation, process limits and which Network mode applies.
_Avoid_: posture, hardening level, security mode

**Resource cap**:
A per-project ceiling on the memory or CPUs a **Sandbox** may use, set by the user and independent of the **Security profile**. aishell sets none of its own: a project without one runs uncapped.
_Avoid_: resource limit (for memory and CPUs), quota

**Refused entry**:
A `docker_args`, `mounts` or `env` entry that would weaken a **Sandbox**'s isolation or reach what the entrypoint does as root (privilege, capabilities, security options, a host namespace, another network or **Runtime**, a device, the Docker socket, the entrypoint or image, an env file, a mount over a system path, an env name the entrypoint or bash reads at startup, a root command outside the entrypoint), so the Sandbox does not start under any **Security profile** unless the **Global flag** `--unsafe-docker-args` lets it through. The list is fixed in aishell; config cannot shorten it.
_Avoid_: dangerous args, blocked flags, security warning

**Network mode**:
Per-project choice of what a Sandbox can reach: `open` (the Docker default), `restricted` (internet only — no loopback, LAN, link-local or metadata addresses), `allowlist` (deny by default; the harness's own hosts plus project additions), or `none`.
_Avoid_: network policy (the allowlist is the policy; the mode selects whether one applies), firewall

**Egress proxy**:
The aishell-managed sidecar container that is a Sandbox's only route to the network under `restricted` and `allowlist`. It resolves names itself and enforces the Network mode on the resolved address.
_Avoid_: sidecar (unqualified), gateway, firewall

**Sensitive-file detection**:
The check aishell runs on a project's file names before a **Harness** starts, warning about files likely to hold secrets (`.env`, keys, cloud credentials) that the **Sandbox** would expose to it. This is aishell's whole share of secret scanning; scanning file contents and git history for committed secrets is the project's job.
_Avoid_: secret scanning, gitleaks, detection (unqualified)

**Secret broker**:
A planned sidecar that holds an API key on the Sandbox's behalf and substitutes it into outbound requests, so the harness sees only a placeholder. Applies to API-key harnesses; OAuth tokens are not brokered.
_Avoid_: vault, key proxy

**Runtime**:
The OCI runtime Docker starts a Sandbox with — `runc` (default) or `runsc` (gVisor). A per-project key independent of the Security profile, reported by `aishell check`.
_Avoid_: backend, engine, isolation level

**Global config**:
A user's machine-wide aishell configuration, `~/.aishell/config.yaml`, which applies to every project unless a **Project config** opts out of it.
_Avoid_: user config, default config

**Project config**:
A project's own aishell configuration, `.aishell/config.yaml` (or `.sandbox/config.yaml`), normally committed and shared by everyone who works on the project.
_Avoid_: repo config, team config

**Local config**:
One user's uncommitted aishell configuration for one project, `.aishell/config.local.yaml` (or `.sandbox/config.local.yaml`), merged over the **Global config** and **Project config**. Its settings take precedence, except that it cannot relax the **Security profile**, choose whether the Global config applies, or set global-only keys.
_Avoid_: personal config, override file, user config

**Playbook**:
A versioned source of artifacts a project or user declares in config so they appear in every **Sandbox**: a git repository held at a **Playbook pin**, or a local folder taken as it stands. aishell delivers a Playbook read-only, so a Sandbox never writes to it through the Playbook; writing to a Playbook's folder takes a `mounts` entry of its own. Each Playbook has a name of its own among a Sandbox's Playbooks, its folder's or repository's unless config gives another, and like a Skill's it follows the Agent Skills name rule. Skills are the first artifact kind; later kinds join Skill as siblings, not as new kinds of Playbook.
_Avoid_: skill pack, bundle, library, repo (a Playbook may be a folder)

**Skill**:
One artifact a **Playbook** carries: a folder holding a `SKILL.md` and its supporting files, named by its folder under the Agent Skills name rule, that every enabled **Harness** in the **Sandbox** can discover.
_Avoid_: plugin, command, prompt

**Playbook pin**:
The full commit sha a git **Playbook** is held at. Never a tag, branch or short sha: a pin cannot move, so a Playbook's content changes only when someone edits the pin.
_Avoid_: version, ref, tag

**Playbook cache**:
The host store holding one checkout, a *cached pin*, of each **Playbook pin** a start has fetched and no prune has since removed, so a cached pin is delivered again without the network.
_Avoid_: pin cache, host cache, cache (unqualified)
