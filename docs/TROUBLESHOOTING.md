# aishell Troubleshooting

Find the symptom you are experiencing, then follow the resolution steps.

**Last updated:** v3.8.0

---

## Table of Contents

- [Quick Diagnostics](#quick-diagnostics)
- [Setup Issues](#setup-issues)
- [Base Image Issues](#base-image-issues)
- [Container Issues](#container-issues)
- [Volume Issues](#volume-issues)
- [Authentication Issues](#authentication-issues)
- [Sensitive File Detection](#sensitive-file-detection)
- [Attach Issues](#attach-issues)
- [Exec Command Issues](#exec-command-issues)
- [Network Issues](#network-issues)
- [Windows-Specific Issues](#windows-specific-issues)
- [Getting Help](#getting-help)

---

## Quick Diagnostics

Before troubleshooting, gather this diagnostic information:

**Unix/macOS/Linux:**
```bash
# Check aishell version
aishell --version

# Check Docker is running
docker info

# Check for existing images
docker images | grep aishell

# View current state
cat ~/.aishell/state.edn

# View project config (if in project directory)
cat .aishell/config.yaml
```

**Windows (PowerShell):**
```powershell
# Check aishell version
aishell --version

# Check Docker is running
docker info

# Check for existing images
docker images | Select-String "aishell"

# View current state
Get-Content "$env:LOCALAPPDATA\aishell\state.edn"

# View project config (if in project directory)
Get-Content .aishell\config.yaml
```

---

## Setup Issues

### Symptom: "Docker not found" or "Cannot connect to Docker daemon"

**Cause:** Docker is not installed, or the Docker daemon is not running.

**Resolution:**

1. **Install Docker** if not present:
   - Linux: https://docs.docker.com/engine/install/
   - macOS: Install Docker Desktop
   - Windows: Install Docker Desktop from https://www.docker.com/products/docker-desktop/

2. **Start Docker daemon:**
   ```bash
   # Linux (systemd)
   sudo systemctl start docker
   sudo systemctl enable docker  # Start on boot

   # macOS
   # Open Docker Desktop application
   ```

3. **Verify Docker is running:**
   ```bash
   docker info
   ```

### Symptom: "Permission denied" when running setup

**Cause:** Your user lacks permission to access the Docker socket.

**Resolution:**

**Option 1: Add user to docker group (recommended)**
```bash
# Add your user to docker group
sudo usermod -aG docker $USER

# Log out and back in for the group change to take effect,
# or start a new shell session:
newgrp docker

# Verify you can run docker without sudo
docker ps
```

**Option 2: Use sudo**
```bash
sudo aishell setup --with-claude
```

**Note:** Some systems require a reboot before the docker group change takes effect.

### Symptom: "Image setup fails" with Docker syntax errors

**Cause:** The Project extension (`.aishell/Dockerfile`) has invalid syntax or references a missing resource.

**Resolution:**

1. **Check Dockerfile syntax:**
   ```bash
   cat .aishell/Dockerfile
   ```

2. **Common issues:**
   - Missing `FROM aishell:base` as first instruction
   - Typos in RUN commands
   - Missing backslashes in multi-line commands
   - Incorrect package names

3. **Test manually:**
   ```bash
   # Build the Foundation and Base images first
   aishell setup --with-claude

   # Then try the Project extension
   docker build -f .aishell/Dockerfile -t test .
   ```

4. **Isolate the problem:**
   Temporarily rename `.aishell/Dockerfile` and rebuild to verify the Base image works.

### Symptom: "Version not found" for harness

**Cause:** The specified harness version does not exist in the npm registry.

**Resolution:**

1. **Check available versions:**
   ```bash
   # For Claude Code
   npm view @anthropic-ai/claude-code versions

   # For Codex CLI
   npm view @openai/codex versions

   # For Gemini CLI
   npm view @google/gemini-cli versions

   # For Pi
   npm view @earendil-works/pi-coding-agent versions
   ```

2. **Use exact version from npm:**
   ```bash
   aishell setup --with-claude=2.0.22
   ```

3. **Omit version to use latest:**
   ```bash
   aishell setup --with-claude
   ```

---

## Base Image Issues

### Base Image Build Failures

**Symptom:** Base image build fails with Docker error output when running `aishell claude` (or any harness).

**Cause:** Syntax error or invalid command in `~/.aishell/Dockerfile`.

**Resolution:**

1. **Read the build output:** aishell shows the full Docker build error output when the Base image build fails (hard-stop behavior).

2. **Fix the Dockerfile:**
   ```bash
   # Edit ~/.aishell/Dockerfile
   vim ~/.aishell/Dockerfile
   ```

3. **Common issues:**
   - Invalid package names in `apt-get install`
   - Missing backslashes in multi-line `RUN` commands
   - Commands that require interactive input (use `-y` flag with apt-get)
   - Referencing files that don't exist in the build context

4. **Test manually:**
   ```bash
   docker build -f ~/.aishell/Dockerfile -t test-base ~/.aishell/
   ```

5. **Revert to default:** Delete the file to make the Base image an alias of the Foundation image again:
   ```bash
   rm ~/.aishell/Dockerfile
   ```

### Reset the Base Image

**Symptom:** You want to remove your Base image customizations and revert to the default.

**Resolution:**

1. **Delete the Base image Dockerfile:**
   ```bash
   rm ~/.aishell/Dockerfile
   ```

2. **On the next `aishell` run**, `aishell:base` automatically reverts to a tag alias for `aishell:foundation`.

3. **Clean up the Base image built from the removed Dockerfile:**
   ```bash
   aishell volumes prune
   ```

**Note:** You do not need to rebuild or run `aishell setup` after deleting the file. The reset happens automatically on the next run.

---

## Container Issues

### Symptom: "aishell claude" hangs before the harness starts

**Cause:** Before the container launches, aishell may build the Base image (`~/.aishell/Dockerfile`), build the Extended image from the Project extension (`.aishell/Dockerfile`), populate the harness volume (`npm install` in a temporary container), install Pi packages, and scan the project for sensitive files. Each of these runs behind a spinner, so a slow or stalled step looks like a hang.

**Resolution:**

1. **Run with `--verbose` to see which step is running:**
   ```bash
   aishell --verbose claude
   # Streams docker build and npm output instead of the spinner
   ```
   The flag must come before the harness name. `aishell claude --verbose` is forwarded to Claude Code, which has its own `--verbose`.

2. **Check Docker from another terminal:**
   ```bash
   docker ps          # a build or temporary container means it is working, not hung
   docker info        # a wedged daemon hangs here too
   ```

3. **Rule out the sensitive-file scan:**
   ```bash
   aishell --unsafe claude
   ```
   Like `--verbose`, the flag must come before the harness name.
   If this starts immediately, the scan was walking a large tree, or a `(y/n)` confirmation prompt was waiting for input. Allowlist the directory or answer the prompt.

4. **Rebuild with full output** if a build is the culprit:
   ```bash
   aishell update --verbose
   docker build --progress=plain -f .aishell/Dockerfile .
   ```

---

### Symptom: "Container exits immediately" after launch

**Cause:** The pre-start command fails or is misconfigured.

**Resolution:**

1. **Check pre_start command in config.yaml:**
   ```yaml
   pre_start: "redis-server --daemonize yes"
   ```

2. **Common issues:**
   - Command not found (service not installed in the image)
   - Command runs in foreground and blocks instead of daemonizing
   - Command fails silently

3. **Debug the pre_start command:**
   ```bash
   # Enter shell to test command manually
   aishell

   # Run the pre_start command directly
   redis-server --daemonize yes

   # Check if it succeeded
   ps aux | grep redis
   ```

4. **View container logs:**
   ```bash
   # Find container ID
   docker ps -a | grep aishell

   # View logs
   docker logs <container-id>
   ```

5. **Temporarily disable pre_start:**
   Comment out the pre_start line in `.aishell/config.yaml` to verify it's the cause.

### Symptom: "File not found" errors inside container

**Cause:** Expected files are not mounted, or the mount paths are wrong.

**Resolution:**

1. **Verify mount configuration in `.aishell/config.yaml`:**
   ```yaml
   mounts:
     - /absolute/path/to/data
     - $HOME/.secrets:/secrets
   ```

2. **Common issues:**
   - Relative paths in source (must be absolute)
   - Typo in source path
   - Source path does not exist on host
   - Environment variables not expanded (`$HOME`)

3. **Check mounts from inside container:**
   ```bash
   aishell
   mount | grep /home
   ls -la /path/you/expect
   ```

4. **Verify source exists on host:**
   ```bash
   ls -la ~/.secrets  # Before entering container
   ```

5. **Check syntax:**
   - Source-only: `- /path/to/mount` (mounted at same path in container)
   - Source:Dest: `- /host/path:/container/path`, with `:ro` after it for read-only

### Symptom: "Permission denied" on mounted files

**Cause:** UID/GID mismatch between host user and container user.

**Resolution:**

1. **Check file ownership on host:**
   ```bash
   ls -ln /path/to/mounted/file
   # Note the UID and GID (numeric IDs)
   ```

2. **Check user inside container:**
   ```bash
   aishell
   id
   # Compare UID/GID with host
   ```

3. **If UIDs differ, options:**

   **Option A: Change file permissions on host**
   ```bash
   # Make files group-writable
   chmod g+w /path/to/mounted/file

   # Add container user to same group (if UIDs match)
   # This is automatic in aishell - container runs as your UID
   ```

   **Option B: Use bind mount with permissions**
   In `.aishell/Dockerfile`:
   ```dockerfile
   FROM aishell:base
   USER root
   RUN chown -R dev:dev /path/in/container
   USER dev
   ```

4. **Verify aishell runs as your UID:**
   aishell automatically runs containers with your host UID/GID to avoid permission issues.

### Symptom: "git safe.directory" warnings

**Cause:** Git's security feature (CVE-2022-24765) blocks operations on directories owned by a different user. Inside the container, mounted directories appear owned by another user, so Git requires explicit trust via `safe.directory`.

**Resolution:**

**aishell handles this automatically.** The entrypoint script adds your project to `safe.directory` in the container's gitconfig.

If you still see warnings:

1. **Check if you're mounting host gitconfig:**
   ```yaml
   # In .aishell/config.yaml
   mounts:
     - ~/.gitconfig:/home/dev/.gitconfig
   ```

   Mounting host gitconfig causes the safe.directory entry to be written to your **host** file.

2. **To avoid modifying host gitconfig:**
   Omit the `~/.gitconfig` mount. The container creates its own gitconfig, discarded when the container exits.

3. **Manual override (if needed):**
   ```bash
   aishell
   git config --global --add safe.directory /your/project/path
   ```

**Note:** This is a security feature, not a bug. The aishell entrypoint handles this warning automatically.

---

### Symptom: "text file busy" / EBUSY when a tool rewrites a Claude config file

**Cause:** In `claude_isolation: project` mode, individual files from the share allowlist (e.g. `settings.json`, `CLAUDE.md`) are bind-mounted as single files. A single-file bind mount pins the inode, so a process that saves by writing a temp file and renaming it over the target fails the atomic rename with `EBUSY` / "text file busy". Directory mounts (skills, agents, plugins, projects) are unaffected — only single-file mounts hit this.

**Resolution:**

1. **Edit in place** rather than replacing the file, when the tool offers the option.
2. **Move the file into a shared directory** you can mount as a whole, then reference it from there.
3. **Symlink upgrade path:** instead of sharing the file directly, share a directory that contains it and symlink the expected path to it, so the atomic rename happens inside the mounted directory rather than across the bind-mount boundary. Add the containing directory via [claude_shared_paths](CONFIGURATION.md#claude_shared_paths).

This does not affect `claude_isolation: shared` mode, where the whole `~/.claude` directory is mounted as one bind mount.

### Symptom: Claude asks to trust `/aishell/claude-playbooks` on every start

When your config declares Playbooks, an `aishell claude` start shows this prompt:

```
Adding a new directory:

 /aishell/claude-playbooks

 This session hasn't worked here before. Is this a directory you created or one you trust?
```

**Cause:** Claude Code does not read `~/.agents/skills`, so aishell passes it `/aishell/claude-playbooks` with `--add-dir` to deliver your Playbook Skills (see [Playbook Skills](HARNESSES.md#playbook-skills)). Claude Code asks before it adds a folder you have not trusted, and answering "Yes, add it" trusts the folder for that session only. Claude Code saves trust in `~/.claude.json`, which aishell mounts from your host.

On a start with Playbook Skills and Claude Code enabled, aishell marks the folder trusted in your host `~/.claude.json` before the Sandbox starts, so you usually see this prompt only when that failed. aishell then prints a warning starting `Cannot mark /aishell/claude-playbooks trusted in`, with the reason, such as a `~/.claude.json` that is not valid JSON or that you cannot write. When a write fails partway, aishell puts the file's previous contents back. If it cannot, the warning says so and names a copy of them in aishell's state folder (`~/.local/state/aishell/claude.json.backup` by default); copy it back with `cat <copy> > ~/.claude.json` before you start Claude Code.

One cause prints no warning: a config `env` entry that sets `CLAUDE_CONFIG_DIR`. Claude Code in the Sandbox then reads `.claude.json` from that folder, not the `~/.claude.json` aishell wrote.

**Resolution:** Fix the cause the warning names and start again, or trust the folder by hand. The folder has the same path in every project, so one answer covers all your projects.

1. Start a shell in a Sandbox whose config declares Playbooks.
2. Start Claude Code inside the folder and accept the trust dialog:
   ```bash
   cd /aishell/claude-playbooks && claude
   ```
3. Exit Claude Code.

Or set the trust key yourself, on the host or in a Sandbox, while no Claude Code session is running. Claude Code rewrites `~/.claude.json` and can overwrite the change otherwise.

```bash
jq '.projects["/aishell/claude-playbooks"].hasTrustDialogAccepted = true' ~/.claude.json > ~/.claude.json.tmp \
  && cat ~/.claude.json.tmp > ~/.claude.json && rm ~/.claude.json.tmp
```

The `cat` writes into the existing file instead of replacing it, which a Sandbox needs because `~/.claude.json` is a single-file bind mount there.

---

## Volume Issues

### Symptom: "Harness command not found" inside container

**Cause:** The harness volume is missing or empty.

**Resolution:**

1. **Check if volume exists:**
   ```bash
   aishell volumes
   ```

2. **If the volume is missing:**
   ```bash
   # Rebuild to create and populate volume
   aishell setup --with-claude
   ```

3. **If the volume exists but the harness still fails:**
   ```bash
   # Delete and repopulate volume
   aishell update
   ```

4. **Verify PATH inside container:**
   ```bash
   aishell
   echo $PATH
   # Should include /tools/npm/bin and /tools/bin

   ls -la /tools/npm/bin
   # Should show enabled harness binaries (claude, codex, copilot, gemini, pi)
   ```

5. **Check volume mount:**
   ```bash
   # From inside container
   mount | grep /tools
   # Should show: aishell-harness-{hash} on /tools type ext4 (ro,...)
   ```

**If the harness is still missing after a rebuild:**
Check the build output for npm installation errors.

### Symptom: "Volume disk usage growing" - many orphaned volumes

**Cause:** Changing harness configuration creates new volumes; old ones remain.

**Resolution:**

1. **List volumes:**
   ```bash
   aishell volumes
   # Shows active vs orphaned volumes
   ```

2. **Prune orphaned volumes:**
   ```bash
   aishell volumes prune
   # Confirms before deletion

   # Or auto-confirm:
   aishell volumes prune --yes
   ```

3. **Verify disk space recovered:**
   ```bash
   docker system df
   ```

**Volumes become orphaned when you:**
- Change harness selection (`--with-claude` to `--with-opencode`)
- Change harness versions (update a version pin)
- Rebuild with a different harness combination

**Safe to prune:**
Pruning removes only volumes not referenced by current state. The active volume is never deleted.

### Symptom: "Update seems to hang" during volume population

**Cause:** Volume population downloads npm packages and may be slow on the first run or on a slow network.

**Resolution:**

1. **Check whether it is hung or just slow:**
   ```bash
   # In another terminal, check Docker container activity
   docker ps
   # Should show a temporary container running
   ```

2. **Use --verbose to see progress:**
   ```bash
   aishell update --verbose
   # Shows npm install output in real-time
   ```

3. **Network issues:**
   - Check your internet connection
   - The npm registry may be slow or unavailable
   - Retry later

4. **Abort and retry:**
   ```bash
   # Ctrl+C to abort
   # Try again with verbose output
   aishell update --verbose
   ```

**Expected duration:**
- First population: 30-60 seconds (downloads npm packages)
- Subsequent updates: 20-40 seconds (npm cache helps)
- Slower on slow networks or with large harness packages

### Symptom: "Extension build failed" and no sandbox starts

**Cause:** The project's `.aishell/Dockerfile` does not build, and every launch in the project builds it first.

**Resolution:** Start on the Base image, which leaves out `.aishell/Dockerfile`, and fix the file from inside:

```bash
aishell --base-image claude
```

The flag must come before the harness name; after it, the flag goes to the harness. `config.yaml` still applies except `pre_start`, which is skipped. Once the Dockerfile builds, launch normally.

### Symptom: "Legacy FROM aishell:base error" in the Project extension

**Note:** `FROM aishell:base` is valid and recommended in a Project extension (`.aishell/Dockerfile`). The `aishell:base` tag always exists, either as an image built from `~/.aishell/Dockerfile` or as a tag alias for `aishell:foundation`.

If you see this error on an older version of aishell, update aishell to the latest version:

```bash
aishell upgrade
```

---

## Authentication Issues

### Symptom: "Claude: API key not working" or "Anthropic API error"

**Cause:** `ANTHROPIC_API_KEY` is unset, incorrect, or expired.

**Resolution:**

1. **Check whether the variable is set on the host:**
   ```bash
   echo $ANTHROPIC_API_KEY
   ```

2. **If empty, set it:**
   ```bash
   export ANTHROPIC_API_KEY="sk-ant-..."
   ```

3. **Verify key is valid:**
   ```bash
   curl https://api.anthropic.com/v1/messages \
     -H "x-api-key: $ANTHROPIC_API_KEY" \
     -H "anthropic-version: 2023-06-01" \
     -H "content-type: application/json" \
     -d '{"model":"claude-3-5-sonnet-20241022","max_tokens":10,"messages":[{"role":"user","content":"Hi"}]}'
   ```

4. **If using OAuth instead:**
   ```bash
   # Don't set ANTHROPIC_API_KEY
   # Just run claude and follow OAuth prompts
   aishell claude
   ```

5. **Check credentials persist:**
   ```bash
   ls -la ~/.claude/
   # Should see config/credentials files
   ```

### Symptom: "Codex: Login fails" or "Device code expired"

**Cause:** The OAuth device code flow failed, or the API key is not set.

**Resolution:**

**Option 1: Use device code auth (recommended for containers)**
```bash
aishell codex
# Select "Sign in with ChatGPT"
# Choose "Use device code" when prompted

# Or directly:
codex login --device-auth
```

This displays a code and a URL. Open the URL in your browser and enter the code.

**Option 2: Use API key**
```bash
export OPENAI_API_KEY="sk-..."
aishell codex
```

**Common issues:**
- The device code expires after 15 minutes
- Network interruptions can break the OAuth flow
- `CODEX_API_KEY` only works with `codex exec`, not interactive mode

**Verify authentication:**
```bash
aishell codex
codex whoami
```

### Symptom: "Gemini: OAuth fails in container"

**Cause:** Gemini CLI lacks device code flow for headless authentication.

**Resolution:**

**Option 1: Authenticate on host first (recommended)**
```bash
# On your host machine (outside container)
gemini  # Select "Login with Google"

# Credentials stored in ~/.gemini
# aishell mounts this directory automatically
aishell gemini
```

**Option 2: Use API key**
```bash
export GEMINI_API_KEY="..."
# or
export GOOGLE_API_KEY="..."

aishell gemini
```

**Verify credentials mounted:**
```bash
aishell
ls -la ~/.gemini/
```

### Symptom: "Credentials not persisting" between sessions

**Cause:** Config directories are not mounted, or they are wiped between sessions.

**Resolution:**

1. **Check which directories should exist:**
   - Claude Code: `~/.claude`
   - Codex CLI: `~/.codex`
   - GitHub Copilot CLI: `~/.copilot`
   - Gemini CLI: `~/.gemini`
   - Pi: `~/.pi`
   - OpenCode: `~/.config/opencode`, `~/.local/share/opencode`

2. **Verify directories exist on host:**
   ```bash
   ls -la ~/.claude
   ls -la ~/.codex
   ls -la ~/.copilot
   ls -la ~/.gemini
   ls -la ~/.pi
   ```

3. **Check they are mounted:**
   ```bash
   aishell
   mount | grep -E '\.claude|\.codex|\.copilot|\.gemini|\.pi'
   ```

4. **If not mounted, check for conflicts:**
   Custom mounts in `.aishell/config.yaml` may override the defaults.

5. **Verify permissions:**
   ```bash
   ls -la ~/.claude
   # Should be writable by your user
   ```

### Symptom: "Claude transcripts show up in other sandboxes"

**Cause:** This is by design. Claude project data — the `projects/` records and `history.jsonl` transcripts — is portable and is shared in every isolation mode, including `claude_isolation: project`. Only Claude *machine state* (daemon registry, session locks, jobs) is isolated per project; transcripts are not machine state.

**Resolution:** No action needed. If you want a project's transcripts kept out of the shared history, that is not currently supported — transcripts are intentionally readable across sandboxes so past work stays discoverable.

---

### Symptom: "Agent View / session list is different in each sandbox"

**Cause:** By design. The Agent View (and the daemon's live session/roster state that backs it) is Claude machine state, which is isolated per project in `claude_isolation: project` mode. There is no unified cross-sandbox Agent View — each project sees only its own running and recent sessions.

**Resolution:** No action needed. This isolation is the point of `project` mode: it stops concurrent sandboxes from corrupting each other's daemon and session runtime data. Switch to `claude_isolation: shared` if you deliberately want one shared machine-state view across all projects (at the cost of that corruption risk under concurrency).

---

### Symptom: "Background Claude sessions stop when the container stops"

**Cause:** Background sessions and the Claude daemon run inside the container. When the container stops, its processes stop with it — the daemon is not a host process.

**Resolution:** This is expected. The session *state* survives on disk (in the per-project state dir under `claude_isolation: project`, or in host `~/.claude` under `shared`), so the daemon reconnects to it on the next start. Restart the sandbox and the daemon picks the state back up; you do not lose transcripts or session records, only the live background processes.

---

### Symptom: "Permission denied (publickey)" when using git over SSH

**Cause:** SSH keys are not mounted in the container. By default, aishell does not mount `~/.ssh`.

**Resolution:**

**Recommended: Use HTTPS instead of SSH for git operations:**

```bash
# Instead of SSH remotes
git@github.com:user/repo.git

# Use HTTPS with token
https://github.com/user/repo.git
```

Set up token authentication:
```yaml
# In .aishell/config.yaml
env:
  GH_TOKEN:           # GitHub - passthrough from host
  GITLAB_TOKEN:       # GitLab - passthrough from host
```

**Alternative: Mount SSH keys (with security considerations):**

**Security warning:** Mounting SSH keys gives AI harnesses access to your private keys. They can execute arbitrary code and could use your keys to authenticate anywhere.

If you understand the risks and still need SSH:

```yaml
# In .aishell/config.yaml
mounts:
  # Safer: mount only a specific deploy key
  - ~/.ssh/id_ed25519_deploy:~/.ssh/id_ed25519:ro
  - ~/.ssh/known_hosts:~/.ssh/known_hosts:ro

  # Less safe: mount entire .ssh directory
  # - ~/.ssh:~/.ssh:ro
```

See [CONFIGURATION.md - SSH Keys Security Note](CONFIGURATION.md#mounts) for detailed guidance.

---

## Sensitive File Detection

### Symptom: "False positive on test file" in detection warnings

**Cause:** Test fixtures or example files match the sensitive file patterns.

**Resolution:**

Add to `.aishell/config.yaml` allowlist:

```yaml
detection:
  allowlist:
    - path: "test/fixtures/fake-key.pem"
      reason: "Test fixture, not a real key"

    - path: "examples/.env.example"
      reason: "Template file, no real credentials"
```

**Pattern matching:**
- Exact path: `test/fixtures/fake-key.pem`
- Glob pattern: `test/**/*.pem`
- Directory: `test/fixtures/`

After adding to allowlist:
```bash
aishell claude  # No warning for allowlisted files
```

### Symptom: "Custom pattern not matching" files I want to detect

**Cause:** Incorrect glob syntax, or the pattern is not applied.

**Resolution:**

1. **Add custom pattern in `.aishell/config.yaml`:**
   ```yaml
   detection:
     custom_patterns:
       "*.secret": high
       "internal-*.json":
         severity: medium
   ```

2. **Glob syntax:**
   - `*` matches any characters in filename
   - `**` matches directories recursively
   - `?` matches single character
   - `[abc]` matches any character in set

3. **Verify pattern syntax:**
   ```bash
   # Test with find
   find . -name "*.secret"
   ```

4. **Verify config is loaded:**
   ```bash
   cat .aishell/config.yaml
   ```

5. **Severity levels:** `high`, `medium`, `low`

---

## Attach Issues

### Symptom: "Container name already in use" when starting container

**Cause:** A container with that name is already running.

**Resolution:**

1. **Check running containers:**
   ```bash
   aishell ps
   ```

2. **Attach to existing container:**
   ```bash
   aishell attach claude
   ```

3. **Stop and restart:**
   ```bash
   docker stop aishell-<hash>-claude
   aishell claude
   ```

**Note:** If the container is stopped, aishell removes it and starts a new one.

### Symptom: "attach: container not found" or "container is not running"

**Cause:** The container has exited, or the name is wrong.

**Resolution:**

1. **List project containers:**
   ```bash
   aishell ps
   ```

2. **Check Docker directly:**
   ```bash
   docker ps -a | grep aishell
   ```

3. **Common issues:**
   - Container exited: restart with `aishell claude`
   - Wrong name: run `aishell ps` to see actual container names
   - Wrong directory: container names are project-scoped

### Symptom: Terminal misbehaves after an attached session dies

Mouse movement prints fragments like `35;17;1M` at the shell prompt, and typing produces nothing.

**Cause:** The Owning session — the one started by `aishell claude` or `aishell shell` — holds the container. When it exits, the container is removed and every attached session dies with it. The harness inside is killed before it can undo the terminal modes it enabled, and those modes live in your terminal emulator rather than in the container, so they outlive it. The `35;17;1M` fragments are mouse-motion reports (DEC modes 1003 and 1006); the dead typing is most likely the kitty keyboard protocol left pushed, which turns every keystroke into an escape sequence your shell discards.

aishell restores the terminal itself on both the attach and the run paths. On older versions, or if something restores it incompletely:

**Resolution:**

1. **Full reset** — clears the screen and scrollback:
   ```bash
   reset
   ```

2. **Targeted, keeping your scrollback** — type these blind; they will not echo:
   ```bash
   printf '\033[?1003l\033[?1006l\033[<u\033[?2004l\033[?25h\033[0m'; stty sane
   ```

3. **Avoid it entirely** by not using a working session as the Owning session. Start the container with a plain shell (`aishell shell`) and attach every harness to it, so the load-bearing pane is obviously infrastructure rather than something you might close.

### Symptom: "aishell ps" shows no containers

**Cause:** No containers are running for the current project, or you are in a different directory.

**Resolution:**

1. **Verify you are in the correct project directory:**
   Container names are scoped by project path hash. Running `aishell ps` from a different directory shows different containers.

2. **Check Docker directly:**
   ```bash
   docker ps | grep aishell
   ```

3. **Start a container:**
   ```bash
   aishell --name background-task claude
   aishell ps
   ```

---

## Exec Command Issues

### "the input device is not a TTY"

**Symptom:** `aishell exec` in a script or CI produces this Docker error.

**Cause:** This should not happen. aishell detects TTY and omits the `-t` flag when stdin is not a terminal.

**Resolution:**
1. Ensure you are using the latest version of aishell
2. If issue persists, report it as a bug

### Piped input not working

**Symptom:** `echo "test" | aishell exec cat` produces no output.

**Cause:** TTY detection may incorrectly identify stdin as a terminal.

**Solution:**
1. Verify the pipe is correctly formed
2. Try: `echo "test" | aishell exec sh -c 'cat'`

### Exit code not propagated

**Symptom:** `aishell exec false; echo $?` returns 0 instead of 1.

**Cause:** Exit code propagation issue.

**Solution:**
1. Check that you're using the command correctly: `aishell exec <command>`
2. Verify with: `aishell exec sh -c 'exit 42'; echo $?` (should show 42)

### Command not found in container

**Symptom:** `aishell exec mycommand` fails with "command not found".

**Cause:** The command is not installed in the Base image or in your Project extension.

**Solution:**
1. Use full path: `aishell exec /usr/bin/mycommand`
2. Add the tool to your `.aishell/Dockerfile` extension
3. Run interactive shell to debug: `aishell` then check `which mycommand`

---

## Network Issues

### Symptom: "Port not accessible" from host

**Cause:** Port forwarding is misconfigured or unspecified.

**Resolution:**

1. **Add port forwarding in `.aishell/config.yaml`:**
   ```yaml
   ports:
     - "3000:3000"      # host:container
     - "8080:80"
   ```

2. **Verify format:**
   - `"HOST_PORT:CONTAINER_PORT"`
   - Both must be strings (quoted)
   - An unquoted `22:22` is read as the number 1342. As the `ports` value it stops aishell with `ports in <file> must be a string or a list of strings, got 1342`; as a list item it stops the launch with `Invalid port mapping: 1342`. Both errors say to quote the mapping
   - Multiple ports as list items

3. **Check port is listening in container:**
   ```bash
   aishell
   netstat -tlnp | grep 3000
   ```

4. **Check from host:**
   ```bash
   curl http://localhost:3000
   ```

5. **Conflicts:**
   Ensure the host port is not already in use:
   ```bash
   sudo netstat -tlnp | grep 3000
   ```

### Symptom: "Cannot reach external services" from container

**Cause:** Docker network configuration or DNS issues.

**Resolution:**

1. **Test basic connectivity:**
   ```bash
   aishell
   ping 8.8.8.8         # Test IP connectivity
   ping google.com      # Test DNS resolution
   curl https://api.anthropic.com/v1/health
   ```

2. **If IP works but DNS doesn't:**
   Docker DNS issue. Restart Docker daemon:
   ```bash
   sudo systemctl restart docker
   ```

3. **Check Docker network mode:**
   ```bash
   docker inspect <container-id> | grep NetworkMode
   ```

4. **Corporate firewall/proxy:**
   Set proxy in `.aishell/config.yaml`:
   ```yaml
   env:
     HTTP_PROXY: http://proxy.company.com:8080
     HTTPS_PROXY: http://proxy.company.com:8080
     NO_PROXY: localhost,127.0.0.1
   ```

5. **VPN conflicts:**
   Some VPNs break Docker networking. Disconnect the VPN temporarily to test.

---

## Windows-Specific Issues

### Symptom: "Docker daemon not running" on Windows

**Cause:** Docker Desktop not started or WSL2 backend not enabled.

**Resolution:**

1. **Verify Docker Desktop is running:**
   - Check system tray for Docker Desktop icon
   - Open Docker Desktop if not running

2. **Verify WSL2 backend enabled:**
   ```powershell
   docker info | Select-String "OSType"
   # Should show: OSType: linux
   ```

3. **Enable WSL2 backend if needed:**
   - Open Docker Desktop → Settings → General
   - Check "Use the WSL2 based engine"
   - Click "Apply & Restart"

4. **Verify WSL2 installation:**
   ```powershell
   wsl --list --verbose
   # Should show WSL2 distribution
   ```

   If no WSL2 installed:
   ```powershell
   wsl --install
   # Restart computer after installation
   ```

### Symptom: VSCode Dev Container can't find Docker on WSL2 (no Docker Desktop)

**Cause:** Docker is installed natively inside WSL2 (e.g. `apt install docker.io`) instead of through Docker Desktop. VSCode's Dev Containers extension defaults to looking for Docker on the Windows side, but there is no Docker Desktop exposing it.

**Resolution:**

1. **Add this to VSCode settings (`settings.json`):**
   ```json
   {
     "dev.containers.executeInWSL": true
   }
   ```

   This tells the Dev Containers extension to run Docker commands through WSL2 instead of looking for Docker on Windows.

2. **Verify Docker is accessible from WSL2:**
   ```bash
   # Inside WSL2
   docker info
   ```

**Note:** This only affects users running a standalone Docker Engine inside WSL2. If you have Docker Desktop installed, it exposes Docker to both Windows and WSL2 automatically — no extra configuration needed.

### Symptom: "No such file or directory" when mounting Windows path

**Cause:** Path format not compatible with Docker on Windows.

**Resolution:**

1. **Use forward slashes in config:**
   ```yaml
   # Incorrect - backslashes not supported
   mounts:
     - C:\Users\name\.ssh

   # Correct - forward slashes
   mounts:
     - C:/Users/name/.ssh

   # Better - use tilde expansion (works on all platforms)
   mounts:
     - ~/.ssh
   ```

2. **Avoid mixed separators:**
   ```yaml
   # Incorrect
   mounts:
     - C:/Users\name/project

   # Correct
   mounts:
     - C:/Users/name/project
   ```

3. **Test with absolute path:**
   ```powershell
   # Verify path exists
   Test-Path "C:/Users/name/.ssh"
   ```

4. **Use tilde expansion for portability:**
   aishell automatically expands `~` to `C:/Users/username` on Windows.

### Symptom: "aishell is not recognized" in cmd.exe

**Cause:** The directory holding `aishell.exe` is not on PATH, or a leftover `aishell.bat` from a pre-4.1.0 install shadows it.

**Resolution:**

1. **Verify PATH includes the aishell directory:**
   ```cmd
   echo %PATH%
   REM Should include the directory containing aishell.exe
   ```

2. **Test direct invocation:**
   ```cmd
   C:\path\to\aishell.exe --version
   ```

3. **Remove a leftover wrapper:**
   Before 4.1.0 Windows installs were an `aishell` script plus an `aishell.bat` wrapper that ran `bb`. The installer and `aishell upgrade` both delete those two files once `aishell.exe` is in place. If one survived, delete it by hand. A `.bat` sitting on PATH ahead of the exe still wins in cmd.exe.

4. **Add to PATH permanently:**
   ```powershell
   $installDir = "C:\path\to\aishell"
   [Environment]::SetEnvironmentVariable("Path", $env:Path + ";$installDir", [System.EnvironmentVariableTarget]::User)
   # Restart terminal after PATH update
   ```

### Symptom: Colors not displaying correctly in PowerShell/cmd.exe

**Cause:** Terminal doesn't support ANSI colors or NO_COLOR environment variable set.

**Resolution:**

1. **Use Windows Terminal (recommended):**
   - Install from Microsoft Store
   - Full ANSI color support built-in

2. **Force color output:**
   ```powershell
   $env:FORCE_COLOR = "1"
   aishell claude
   ```

3. **Disable color output:**
   ```powershell
   $env:NO_COLOR = "1"
   aishell claude
   ```

4. **Legacy cmd.exe limitations:**
   cmd.exe has limited ANSI support. Use PowerShell 7+ or Windows Terminal for best experience.

**Environment variable priority:**
- `NO_COLOR=1` disables colors (highest priority)
- `FORCE_COLOR=1` enables colors even if terminal not detected
- Auto-detection (default)

### Symptom: Permission errors when building the Project extension (.aishell/Dockerfile) on Windows

**Cause:** File permissions not set correctly or Docker buildx path mapping issue.

**Resolution:**

1. **Use WSL2 filesystem for project (recommended):**
   Move project to WSL2 filesystem for better Docker performance:
   ```powershell
   # From PowerShell
   wsl
   # From WSL2
   cd ~
   git clone <your-repo>
   cd <your-repo>
   aishell setup --with-claude
   ```

2. **Check Docker Desktop file sharing settings:**
   - Open Docker Desktop → Settings → Resources → File Sharing
   - Ensure drive containing project is shared
   - Add drive if missing, click "Apply & Restart"

3. **Verify Dockerfile exists:**
   ```powershell
   Test-Path .aishell\Dockerfile
   # Should return True
   ```

4. **Check Dockerfile syntax:**
   ```bash
   # Inside container or WSL2
   cat .aishell/Dockerfile
   # Verify first line: FROM aishell:base (aishell:foundation also builds, without your ~/.aishell/Dockerfile additions)
   ```

---

## Getting Help

If none of the above resolves your issue:

### Before Reporting a Bug

Gather this information:

```bash
# aishell version
aishell --version

# Docker version
docker version

# State file
cat ~/.aishell/state.edn

# Config (if relevant)
cat .aishell/config.yaml

# Recent container logs
docker ps -a | grep aishell
docker logs <container-id>
```

### Where to Get Help

- **GitHub Issues:** https://github.com/UniSoma/aishell/issues
- **Bug Report Template:**
  - aishell version
  - Docker version
  - Operating system
  - Command you ran
  - Expected behavior
  - Actual behavior (include error output)
  - Contents of state.edn
  - Contents of config.yaml (if relevant)

### Common Mistake Checklist

Before filing an issue, verify:

- [ ] Docker daemon is running
- [ ] Your user is in the docker group (or using sudo)
- [ ] You built an image with `aishell setup --with-<harness>`
- [ ] Config files use absolute paths, not relative
- [ ] Environment variables are set on the host before running aishell
- [ ] You are in the correct directory (if using project-specific config)
- [ ] Config YAML syntax is valid (use `yamllint` or online validator)

---

**Quick Tips:**

- **Rebuild the image:** `aishell update`
- **Check Docker is running:** `docker info`
- **Remove old images:** `docker image prune`
- **Read the error message** -- it often contains the solution
