# aishell Architecture

This document covers aishell's internal architecture: data flow from host through container, and each namespace's responsibilities.

**Last updated:** v4.1.0

---

## Table of Contents

- [System Overview](#system-overview)
- [Data Flow](#data-flow)
- [Namespace Responsibilities](#namespace-responsibilities)
- [Key Files](#key-files)
- [Extension System](#extension-system)
- [Distribution](#distribution)
- [Cross-Platform Architecture](#cross-platform-architecture)

---

## System Overview

aishell orchestrates ephemeral Docker containers for AI harnesses, split across two environments:

- **Host Machine:** CLI, configuration loading, Docker API interaction
- **Container:** Harness tools, project files, isolated execution environment

```mermaid
graph TB
    subgraph Host["Host Machine"]
        CLI[CLI Entry<br/>aishell.cli]
        State[State Manager<br/>aishell.state]
        Config[Config Loader<br/>aishell.config]
        Detection[Detection<br/>aishell.detection.*]
        Build[Image Builder<br/>aishell.docker.build]
    end

    subgraph Docker["Docker Container"]
        Entry[Entrypoint<br/>entrypoint.sh]
        Harness[AI Harness/Tools<br/>claude/opencode/codex/copilot/gemini/pi/omp/vscode]
        Project[Project Files<br/>mounted at same path]
        Tools[Dev Tools<br/>node, git, bb, etc.]
    end

    CLI --> State
    State --> Config
    Config --> Detection
    Detection --> Build
    Build --> Entry
    Entry --> Harness
    Harness --> Project
    Harness --> Tools
```

**Architectural principles:**

1. **Three-Tier Image Chain:** Foundation image (stable system tools) -> Base image (optional machine-wide customization) -> Extended image (per-project)
2. **Volume-Based Harness Tools:** npm packages and binaries mounted read-only at `/tools`
3. **Base Image Customization:** Optional `~/.aishell/Dockerfile` customizes the Base image for all projects
4. **Project Extension:** Optional per-project `.aishell/Dockerfile` extends the Base image
5. **Configuration Merge:** Global, project and local configs combine with defined semantics
6. **Stateless Containers:** No data persists in container; all work is in mounted project dir
7. **Sensitive-file detection:** A filename scan before launch warns about secrets the harness could read

---

## Three-Tier Image Chain + Harness Volume

aishell uses a three-tier image chain with a separate harness volume for tools:

```
aishell:foundation -> aishell:base -> aishell:ext-{hash}
```

- **`aishell:foundation`** -- Stable system dependencies (Debian, Node.js, tools). Rebuilt rarely.
- **`aishell:base`** -- Either a tag alias for the Foundation image (default) or built from `~/.aishell/Dockerfile`. Holds machine-wide customizations (extra packages, shell config, dev tools) shared across all projects.
- **`aishell:ext-{hash}`** -- The Extended image, built per project from `.aishell/Dockerfile`. Adds project-specific layers on top of `aishell:base`.

Base image changes cascade automatically: when `aishell:base` is rebuilt, all Extended images rebuild on their next run.

### Foundation Image (`aishell:foundation`)

The Foundation image contains stable system components that change rarely:

**Contents:**
- Debian trixie-slim distro image (glibc floor >= 2.39, asserted at build time)
- Node.js 24 runtime
- Babashka CLI runtime
- System tools (git, curl, jq, ripgrep, vim, etc.)
- fd (fd-find with symlink for pi file discovery)
- Gosu for user switching
- Entrypoint script and profile configuration

**Rebuild triggers:**
- Image missing
- Foundation content changes: the Dockerfile or a file it COPYs (detected via content hash)
- Explicit `aishell update --force`

**Why separate:** These components stay stable across harness version updates.

### Base Image (`aishell:base`)

The Base image is the intermediate layer between the Foundation image and the Project extension. It always exists as a valid Docker tag.

**Default behavior (no `~/.aishell/Dockerfile`):**
- `aishell:base` is a tag alias for `aishell:foundation` (via `docker tag`)
- Zero overhead -- no extra image built

**Custom behavior (with `~/.aishell/Dockerfile`):**
- Built from `~/.aishell/Dockerfile` (recommended: `FROM aishell:foundation`)
- Applies machine-wide customizations shared by all projects
- Built by `aishell setup` and `aishell update`, and checked again on every run; it rebuilds on any of the triggers below

**Cache tracking via Docker labels:**
- `aishell.base.dockerfile.hash` -- 12-char SHA-256 of `~/.aishell/Dockerfile` content
- `aishell.base.foundation.id` -- Foundation image ID at base build time

**Rebuild triggers:**
- `~/.aishell/Dockerfile` content changes (hash mismatch)
- Foundation image updated (image ID mismatch)
- `aishell:base` image missing
- Explicit `aishell setup --force` or `aishell update --force`

**Cascade effect:** When `aishell:base` is rebuilt, all Extended images (`aishell:ext-{hash}`) auto-rebuild on their next run. Extended images track the Base image ID via labels, so a new Base image invalidates their cache.

**Reset procedure:**
1. Delete `~/.aishell/Dockerfile`
2. On next run, `aishell:base` reverts to an alias of the Foundation image
3. Run `aishell volumes prune` to clean up the Base image built from the removed Dockerfile

### Harness Volume (`aishell-harness-{hash}`)

Docker volumes store harness tools and mount them into containers:

**Contents:**
- `/tools/npm` - npm global packages (@anthropic-ai/claude-code, @opencode/cli, @openai/codex, @github/copilot, @google/gemini-cli, @earendil-works/pi-coding-agent)
- `/tools/bin` - prebuilt release binaries downloaded from GitHub and checked against the release's checksum file (omp; see [ADR 0009](adr/0009-github-release-binary-install-kind.md))

**Volume naming:** `aishell-harness-{12-char-hash}` where hash is computed from:
- Enabled harnesses (which flags passed to build)
- Harness versions (pinned or 'latest')
- Alphabetically sorted for order-independence

**Volume sharing:** Projects with identical harness configurations share a volume.

**Rebuild triggers:**
- `aishell update` (unconditional delete + recreate)
- Missing volume
- Hash mismatch (different harness config)

**Why separate:** Harness updates skip multi-gigabyte Foundation image rebuilds and Extended image cache invalidation.

### Runtime Wiring

**Volume mount:**
```bash
-v aishell-harness-abc123:/tools:ro
```

Mounted read-only for toolchain integrity.

**PATH setup:**
1. Entrypoint sets `HARNESS_VOLUME` env var as a signal
2. Checks directory existence: `if [ -d /tools/npm/bin ]`
3. Prepends to PATH: `/tools/npm/bin:/tools/bin:$PATH`
4. Sets NODE_PATH: `/tools/npm/lib/node_modules`

**Profile.d integration:**
`/etc/profile.d/aishell.sh` ensures login shells inherit PATH configuration.

### Migration

**From v2.7.0 to v2.8.0:**

**Image tag change:**
- Old: `aishell:base` (was the only image)
- New: `aishell:foundation` (the Foundation image)
- `aishell:base` is now the intermediate layer (always exists, as an alias or built from `~/.aishell/Dockerfile`)

**Project `.aishell/Dockerfile` FROM line:**
Both `FROM aishell:base` (recommended) and `FROM aishell:foundation` are accepted. Using `FROM aishell:base` inherits any machine-wide customizations from `~/.aishell/Dockerfile`.

**State schema evolution:**
- New fields: `foundation-hash`, `harness-volume-hash`, `harness-volume-name`
- `check` and `run` read `foundation-hash` for staleness, falling back to `dockerfile-hash` for state written before v2.8.0; both keys are still written so older aishell versions find theirs
- Additive migration: nil values for missing fields, no migration code needed

---

## Data Flow

### Build Phase

The build phase builds the Foundation image and populates the harness volume:

```
┌──────────────────┐
│ aishell setup    │
│ --with-claude    │
└────────┬─────────┘
         │
         ▼
┌──────────────────────────────────────────────┐
│ aishell.docker.build/build-foundation-image  │
│ - Check cache (Dockerfile template hash)     │
│ - Write templates to temp dir                │
│ - Construct docker build command             │
└────────┬─────────────────────────────────────┘
         │
         ▼
┌──────────────────────────────────────────────┐
│ Docker Build (Foundation)                    │
│ - FROM debian:trixie-slim                    │
│ - Install system packages                    │
│ - Install Node.js, Babashka, Gosu             │
│ - Tag: aishell:foundation                    │
└────────┬─────────────────────────────────────┘
         │
         ▼
┌──────────────────────────────────────────────┐
│ aishell.docker.volume/compute-harness-hash   │
│ - Hash enabled harnesses + versions          │
│ - Generate volume name: aishell-harness-{hash}│
└────────┬─────────────────────────────────────┘
         │
         ▼
┌──────────────────────────────────────────────┐
│ aishell.docker.volume/populate-volume        │
│ - Create volume if missing                   │
│ - Run temporary container with --rm          │
│ - npm install to /tools/npm                  │
│ - Set world-readable permissions             │
└────────┬─────────────────────────────────────┘
         │
         ▼
┌──────────────────────────────────────────────┐
│ aishell.state/write-state                    │
│ - Store build flags                          │
│ - Store harness versions                     │
│ - Store dockerfile-hash and foundation-hash  │
│ - Store harness-volume-name                  │
│ - Location: ~/.aishell/state.edn             │
└──────────────────────────────────────────────┘
```

**Build artifacts:**

- Docker image: `aishell:foundation` (tagged locally)
- Docker volume: `aishell-harness-{hash}` (contains harness tools)
- State file: `~/.aishell/state.edn` (EDN format)
- Build labels: Metadata embedded in image and volume

### Run Phase

The run phase executes a harness (or shell) in a container with project files mounted:

```
┌──────────────────┐
│ aishell claude   │
│ --model sonnet   │
└────────┬─────────┘
         │
         ▼
┌──────────────────────────────────────────┐
│ aishell.run/run-container                │
│ 1. Check Docker available               │
│ 2. Read state (verify harness built)    │
│ 3. Resolve image (base or extended)     │
│ 4. Load config (global+project+local)   │
│ 5. Run detection checks (unless --unsafe)│
│ 6. Build docker run command             │
└────────┬─────────────────────────────────┘
         │
         ▼
┌──────────────────────────────────────────┐
│ Security Checks                          │
│ - aishell.detection.core (filename scan) │
│ - aishell.validation (refused args)      │
└────────┬─────────────────────────────────┘
         │
         ▼
┌──────────────────────────────────────────┐
│ Docker Run                               │
│ docker run --rm -it \                    │
│   -v /path/to/project:/path/to/project \ │
│   -v ~/.claude:/home/user/.claude \      │
│   -e GIT_AUTHOR_NAME=... \               │
│   aishell:foundation \                   │
│   claude --model sonnet                  │
└────────┬─────────────────────────────────┘
         │
         ▼
┌──────────────────────────────────────────┐
│ Container Execution                      │
│ entrypoint.sh:                           │
│ 1. Create user matching host UID/GID    │
│    (root steps: own env, fixed PATH)    │
│ 2. Setup home directory                 │
│ 3. Run pre_start command (if configured)│
│ 4. Validate TERM (fallback xterm-256color)│
│ 5. Execute command via gosu             │
└──────────────────────────────────────────┘
```

**Data mounts:**

- Project directory → Mounted at same path as host (read-write)
- Harness config directories -> Per-harness (e.g., `~/.claude`, `~/.codex`, `~/.pi`, `~/.omp`)
- Additional mounts from `config.yaml` (e.g., `~/.ssh`, `~/.gitconfig`)

### Config Merge Strategy

The `extends` key controls how configuration files merge:

```
┌─────────────────────────────┐
│ ~/.aishell/config.yaml      │
│ (global defaults)           │
└──────────┬──────────────────┘
           │
           │ extends: global (default)
           │
           ▼
┌─────────────────────────────┐     ┌──────────────────────────┐
│ .aishell/config.yaml        │────▶│ Merged Config            │
│ (project overrides)         │     │ - Lists: concatenate     │
└─────────────────────────────┘     │ - Maps: shallow merge    │
                                    │ - Scalars: project wins  │
                                    └──────────────────────────┘

           extends: none
           │
           ▼
┌─────────────────────────────┐
│ .aishell/config.yaml        │
│ (fully replaces global)     │
└─────────────────────────────┘
```

A `.aishell/config.local.yaml` then merges over the result with the same rules, whichever branch applied; its own `extends` is ignored.

For detailed merge behavior, see [Configuration Reference](./CONFIGURATION.md).

---

## Namespace Responsibilities

Each namespace handles one concern:

### Core Namespaces

| Namespace | Responsibility | Key Functions |
|-----------|----------------|---------------|
| `aishell.cli` | Command-line interface | Argument parsing, command dispatch, help text |
| `aishell.config` | Configuration loading | YAML parsing, global+project+local merge, validation |
| `aishell.playbook` | Playbook delivery plan | `resolve`: reads map entries, `skills` filters, names and duplicates into the Skills to deliver in `~/.agents/skills` and the folder Playbook roots to bind under `/aishell/playbooks`, the errors and warnings, the `mounts` entries to leave out, host folders to create under a covering bind, git pins the cache lacks; `fetch!`: fills the cache under `~/.aishell/cache/playbooks/` on the host; `prepare!`: resolve, fetch, resolve again ([ADR 0014](adr/0014-playbooks-pinned-by-sha-and-delivered-through-agents-skills.md)) |
| `aishell.run` | Container orchestration | Harness routing, security checks, `docker run` exec |
| `aishell.state` | Build state persistence | Read/write `~/.aishell/state.edn` |
| `aishell.output` | Terminal formatting | Colored output, error handling |
| `aishell.util` | Shared utilities | Path helpers, home directory resolution |
| `aishell.attach` | Attach command | Open shell in running containers via docker exec |
| `aishell.vscode` | VSCode integration | Open VSCode as the developer user in a running Sandbox, or in a `vscode` Sandbox it starts |
| `aishell.info` | Image stack and resource cap info | Display the project's resource caps and the image stack: the Foundation image's contents, Base image and Project extension status, harnesses |
| `aishell.check` | Pre-flight checks | Validate Docker, config, image state, tool availability |
| `aishell.update-check` | Update notifications | Time-based version check against GitHub releases |
| `aishell.validation` | Config validation | Warn about dangerous docker_args/mounts |

### Docker Namespaces

| Namespace | Responsibility | Key Functions |
|-----------|----------------|---------------|
| `aishell.docker` | Docker API wrapper | Image existence checks, label reading |
| `aishell.docker.build` | Image building | Cache validation, build execution, progress display |
| `aishell.docker.templates` | Embedded build files | Dockerfile, entrypoint.sh, bashrc content |
| `aishell.docker.run` | Container execution | Construct `docker run` arguments |
| `aishell.docker.hash` | Cache invalidation | Compute Dockerfile content hash |
| `aishell.docker.spinner` | Build UI | Animated spinner during quiet builds |
| `aishell.docker.naming` | Container naming | Deterministic naming, Docker state queries, conflict detection |
| `aishell.docker.extension` | Project extensions | Build per-project Extended images |
| `aishell.docker.volume` | Volume management | Harness volume creation, population, hash computation, listing, pruning |

### Security Namespaces

| Namespace | Responsibility | Key Functions |
|-----------|----------------|---------------|
| `aishell.detection.core` | Sensitive file detection | Scan project dir for .env, keys, credentials |
| `aishell.detection.patterns` | Detection rules | Default patterns for sensitive files |
| `aishell.detection.formatters` | Detection output | Format findings for user display |
| `aishell.detection.gitignore` | Gitignore integration | Skip gitignored files during scan |

**Security architecture:**

1. **Detection layer (aishell.detection.*):** Filename-based pattern matching
   - Fast, runs every time unless `--unsafe`
   - Configurable via `detection:` in config.yaml
   - Supports custom patterns and allowlists

2. **Validation layer (aishell.validation):** Config safety checks
   - Refuses `docker_args` that weaken isolation (--privileged, --cap-add, --network, host namespaces, devices, docker.sock) or reach what the entrypoint does as root (--entrypoint, --env-file, --health-cmd, a token Docker reads as the image or command, a flag left without its value), mounts of docker.sock, container paths of / or over system paths (/etc, /usr other than /usr/local/share, /bin, /sbin, /lib*), and env names the entrypoint or bash reads at startup (AISHELL_*, LD_*, BASH_ENV, ENV, SHELLOPTS, BASHOPTS, BASH_FUNC_*), unless `--unsafe-docker-args` comes before the command
   - `aishell.docker.run` emits the entrypoint's own inputs (LOCAL_UID, LOCAL_GID, LOCAL_HOME, AISHELL_PLAYBOOK_LINKS, AISHELL_CLAUDE_ADD_DIR) after config env and docker_args, just before the image, so the value Docker keeps for each is aishell's
   - Warns about dangerous mounts (/, /etc/passwd, ~/.aws, SSH private keys)

3. **Security profile (aishell.docker.run):** Restrictions every Sandbox runs under, chosen with `security_profile` ([ADR 0006](adr/0006-harden-on-docker-with-an-egress-proxy.md))
   - `default`: `--pids-limit 4096`
   - `strict`: also `no-new-privileges` and `--cap-drop ALL`, keeping only the capabilities the entrypoint needs (CHOWN, SETUID, SETGID, FOWNER, DAC_OVERRIDE)

---

## Key Files

### Host Files

| Path | Purpose | Format | Persistence |
|------|---------|--------|-------------|
| `~/.aishell/state.edn` | Build state (harnesses, versions, hash) | EDN | Persistent |
| `~/.aishell/config.yaml` | Global config defaults | YAML | Persistent |
| `~/.aishell/Dockerfile` | Optional Base image customization | Dockerfile | Persistent |
| `~/.local/state/aishell/update-check.edn` | Update check timestamp and latest version | EDN | Persistent |
| `.aishell/config.yaml` | Project-specific config | YAML | Persistent (in project) |
| `.aishell/config.local.yaml` | One user's uncommitted config for the project | YAML | Persistent (in project, gitignored) |
| `.aishell/Dockerfile` | Optional Project extension | Dockerfile | Persistent (in project) |

### Container Files

| Path | Purpose | Generated From |
|------|---------|----------------|
| `/entrypoint.sh` | Container initialization script | `aishell.docker.templates/entrypoint-script` |
| `/etc/skel/.bashrc.aishell` | Shell customizations | `aishell.docker.templates/bashrc-content` |
| `$PWD` | Project directory (mounted at same path as host) | Host CWD |
| `/home/user` | Dynamic user home | Created by entrypoint.sh |

**State file schema (`~/.aishell/state.edn`):**

```clojure
{:with-claude true                       ; boolean: Claude Code enabled?
 :with-opencode false                    ; boolean: OpenCode enabled?
 :with-codex false                       ; boolean: Codex CLI enabled?
 :with-copilot false                     ; boolean: GitHub Copilot CLI enabled?
 :with-gemini false                      ; boolean: Gemini CLI enabled?
 :with-pi false                         ; boolean: Pi coding agent enabled?
 :with-omp false                         ; boolean: oh-my-pi (omp) enabled?
 :claude-version "2.0.22"                ; string or nil: pinned version
 :opencode-version nil                   ; string or nil: pinned version
 :codex-version "0.89.0"                 ; string or nil: pinned version
 :copilot-version nil                    ; string or nil: pinned version
 :gemini-version nil                     ; string or nil: pinned version
 :pi-version nil                        ; string or nil: pinned version
 :omp-version nil                        ; string or nil: pinned release (tag without the "v")
 :build-time "2026-02-01T12:00:00Z"      ; ISO-8601 timestamp
 :foundation-hash "abc123def"            ; 12-char SHA-256 of the Foundation image's content (NEW in v2.8.0); check and run read it
 :dockerfile-hash "abc123def"            ; same hash under its pre-v2.8.0 name; read only when foundation-hash is missing
 :harness-volume-hash "def456ghi"        ; 12-char hash of harness config (NEW in v2.8.0)
 :harness-volume-name "aishell-harness-def456ghi"} ; Volume name (NEW in v2.8.0)
```

State files from older setups may also carry `:image-tag`. Nothing reads it. Setup no longer writes it, and update leaves an existing one in place.

---

## Extension System

Projects extend the Base image with a Project extension, forming the third tier of the image chain.

**Extension flow (three-tier chain):**

```
Foundation Image     Base Customization        Base Image          Project Extension      Extended Image
(aishell:foundation) (~/.aishell/Dockerfile)   (aishell:base)      (.aishell/Dockerfile)  (aishell:ext-{hash})
     │                       │                      │                      │                      │
     ▼                       ▼                      ▼                      ▼                      ▼
┌──────────┐          ┌─────────────┐         ┌──────────┐         ┌─────────────┐         ┌──────────────┐
│ Debian   │          │ FROM        │         │ Foundation│         │ FROM        │         │ aishell:base │
│ Node.js  │   →      │ aishell:    │   →     │ + user's  │   →    │ aishell:base│   →     │ + project    │
│ Tools    │          │ foundation  │         │ packages  │         │             │         │ packages     │
│ Gosu     │          │ RUN ...     │         │ shell cfg │         │ RUN ...     │         │ (postgres,   │
│ etc.     │          │             │         │ dev tools │         │ COPY ...    │         │  python, etc)│
└──────────┘          └─────────────┘         └──────────┘         └─────────────┘         └──────────────┘
                      (optional)                                   (optional)
```

When no `~/.aishell/Dockerfile` exists, `aishell:base` is a tag alias for `aishell:foundation` (zero overhead). When no `.aishell/Dockerfile` exists, the container runs directly on `aishell:base`.

**Extension behavior:**

1. **Auto-build:** If `.aishell/Dockerfile` exists, the Extended image builds automatically before run
2. **Cache:** Extended image tagged by a hash of the project path; rebuilt only when the Project extension or the Base image changes
3. **Base dependency:** The Extended image builds on `aishell:base` (which inherits any machine-wide customizations)
4. **Cascade rebuilds:** When `aishell:base` changes, Extended images auto-rebuild on next run
5. **Persistence:** Extended images persist locally and are shared across runs

**Example Project extension:**

```dockerfile
# .aishell/Dockerfile
FROM aishell:base

# Install PostgreSQL client
RUN apt-get update && apt-get install -y postgresql-client && rm -rf /var/lib/apt/lists/*

# Install Python tools
RUN apt-get update && apt-get install -y python3-pip && rm -rf /var/lib/apt/lists/*
```

Both `FROM aishell:base` (recommended) and `FROM aishell:foundation` are accepted. Using `FROM aishell:base` inherits any machine-wide customizations from `~/.aishell/Dockerfile`.

See the Dockerfile extension section in the Configuration Reference for details.

---

## Architecture Decisions

**Why Babashka?**

- **Fast startup:** JVM-free Clojure interpreter starts in under 10ms (vs ~1s for JVM)
- **Single binary:** No dependency management; works in containers
- **Shell interop:** First-class support for calling the Docker CLI

**Why gosu for user switching?**

- **Clean process tree:** Execs the target command directly (no wrapper process)
- **No sudo overhead:** Designed for containers; lighter than sudo
- **UID/GID matching:** Files created in the container get correct ownership on the host

**Why immutable base + extensions?**

- **Fast iteration:** Base image builds once; projects add extensions in seconds
- **Reproducibility:** All projects share the same base
- **Flexibility:** Projects add languages, databases, or tools without rebuilding the base

**Why sensitive-file detection alone?**

- **Right threat, right time:** The risk aishell creates is a harness reading a `.env` or key file in the mounted project. That happens at launch, so sensitive-file detection runs at every launch without being asked
- **Fast:** It checks file names only, so it adds almost nothing to startup
- **Blocks only on high severity:** Medium and low findings are warnings and launch goes ahead. High-severity findings ask for confirmation (y/n); without a terminal, as in CI, aishell exits 1 unless `--unsafe` comes before the command
- **Commit leakage is the project's job:** Scanning file contents and git history for committed secrets belongs in the project's pre-commit hook or CI, where it runs on every change whether or not aishell is involved. See [ADR 0012](adr/0012-secret-scanning-stops-at-sensitive-file-detection.md) and [Secret scanning](CONFIGURATION.md#secret-scanning)

---

## Distribution

aishell ships as one executable per platform. Each one is the upstream babashka binary for that platform with aishell's `bb uberjar` appended to it, so a single file carries both the interpreter and the program. Docker is the only thing a user installs.

Each executable is published inside an archive that holds nothing else: the native image compresses to about a third of its size, so the download is 20 to 30 MB rather than 70 to 90. The file inside is always named `aishell`, or `aishell.exe` on Windows, so an install is an unpack and a move.

**Release assets:**

| Asset | Platform | Notes |
|-------|----------|-------|
| `aishell-linux-amd64.tar.gz` | Linux x86-64 | Statically linked, so it runs on glibc and musl distros alike |
| `aishell-linux-aarch64.tar.gz` | Linux arm64 | Statically linked |
| `aishell-macos-amd64.tar.gz` | macOS on Intel | |
| `aishell-macos-aarch64.tar.gz` | macOS on Apple Silicon | |
| `aishell-windows-amd64.zip` | Windows x86-64 | Holds `aishell.exe` |
| `SHA256SUMS` | all | One `hash  filename` line per asset the build produced |

The installers and `aishell upgrade` read the `SHA256SUMS` line for their own asset and refuse a download whose hash differs; the hash covers the archive, so verification happens before anything is unpacked. `install.sh` and `aishell upgrade` on Linux and macOS unpack with the system `tar`; `install.ps1` uses `Expand-Archive`, `install.bat` the `tar` Windows ships, and `aishell upgrade` on Windows reads the zip in-process. Asset names carry no version, so `releases/latest/download/<name>` always names the newest binary. `AISHELL_RELEASE_URL` replaces the release base URL for the installers, for `aishell upgrade` and for the update check, which is how a release tree can be served locally.

The build runs on one Linux runner. For each target it downloads the pinned upstream babashka build, appends the jar, and packs the result into the asset archive; concatenation is byte-level, so no target needs a runner of its own. The release workflow then unpacks every archive on a matching runner and runs `--version --json` on the binary inside before it creates the release.

**Two babashka pins.** The build script pins the babashka that becomes the host CLI. `BABASHKA_VERSION` in the Foundation image pins the babashka available inside the sandbox. They are separate versions and move separately.

The binary starts the appended jar's main class, `aishell.core`, so it runs aishell and is not a general-purpose `bb`. To run aishell on a babashka you already have, install it from the git repository with `bbin install io.github.UniSoma/aishell`; `bb.edn`'s `:bbin/bin` entry names the installed binary and its main opts.

Releases 4.1.0 and 4.2.0 also published the pre-4.1.0 assets `aishell`, `aishell.bat` and `aishell.sha256`, because an installed v4.0.0 fetches those names when it upgrades. 4.3.0 stopped publishing them, so a v4.0.0 install now has to re-run the installer or run `aishell upgrade 4.2.0` before a plain `aishell upgrade` works. `docs/adr/0007-binary-distribution-by-appending-an-uberjar-to-babashka.md` records the decision and the options considered.

---

## Cross-Platform Architecture

aishell v3.1.0 adds native Windows support using host-side platform detection with Linux containers via Docker Desktop WSL2 backend.

### Design Principles

**1. Host-side platform detection, container-side Linux-only**

aishell uses `babashka.fs/windows?` for conditional logic on the host machine, but containers are always Linux (Debian trixie-slim). Docker Desktop's WSL2 backend provides Linux containers on Windows, covering 95%+ of Windows Docker users.

**Rationale:** Native Windows containers would require separate Dockerfile and entrypoint scripts. The WSL2 approach provides broad Windows compatibility with a single codebase.

**2. Forward-slash normalization at Docker boundary**

aishell uses OS-native path separators internally (`\` on Windows, `/` on Unix) but normalizes all paths to forward slashes when constructing Docker commands using `babashka.fs/unixify`.

**Rationale:** Docker Desktop on Windows accepts paths with forward slashes (e.g., `C:/Users/name/project`). This normalization prevents cross-platform path bugs while preserving platform-native behavior for non-Docker operations.

**3. Platform-specific process execution**

Unix systems use `babashka.process/exec` (process replacement, clean process tree). Windows systems use `babashka.process/process` with `:inherit` flag (I/O inheritance, same user experience).

**Rationale:** Windows doesn't support Unix-style `exec` system call. The `:inherit` approach provides identical terminal UX while respecting platform constraints.

### Platform-Specific Behaviors

| Aspect | Unix/macOS | Windows | Implementation Phase |
|--------|------------|---------|---------------------|
| **Home directory** | `$HOME` | `%USERPROFILE%` | Phase 54 |
| **State directory** | `~/.local/state/aishell` | `%LOCALAPPDATA%\aishell` | Phase 54 |
| **Config directory** | `~/.aishell` | `~/.aishell` (same) | Unchanged |
| **Path separators** | Native `/` | Normalized to `/` at Docker boundary | Phase 54 |
| **UID/GID** | From `id -u`/`id -g` | Hardcoded `1000:1000` | Phase 55 |
| **Process exec** | `p/exec` (replaces process) | `p/process` with `:inherit` | Phase 56 |
| **ANSI colors** | Terminal detection | Respect `NO_COLOR`/`FORCE_COLOR` env vars | Phase 57 |
| **Installed file** | Binary (`aishell`) | Binary (`aishell.exe`) | v4.1.0 |

### Container Environment

**Containers are always Linux (Debian trixie-slim)**, regardless of host platform. aishell does not support Windows containers.

**Why:** Docker Desktop's WSL2 backend provides Linux containers on Windows. This covers the vast majority of Windows Docker users without requiring separate Windows container images, Dockerfiles, or entrypoint scripts.
