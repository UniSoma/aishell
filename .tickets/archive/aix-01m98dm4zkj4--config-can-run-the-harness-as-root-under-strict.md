---
id: aix-01m98dm4zkj4
title: Config can run the Harness as root under strict through entrypoint inputs, docker_args, env names and mounts
status: closed
type: bug
priority: 2
mode: afk
created: '2026-12-07T14:13:18.962920201Z'
updated: '2026-12-07T21:43:24.878292546Z'
closed: '2026-12-07T20:01:29.157847704Z'
tags:
- settled
- security
links:
- aix-01m98z2ksptz
- aix-01m98z2m2wdx
- aix-01m98zg4qs1f
- aix-01m997c2svhw
acceptance:
- title: Config env (map and list) and docker_args -e/--env setting LOCAL_UID=0 leave the host uid as the last LOCAL_UID on the argv; the same holds for LOCAL_GID, LOCAL_HOME, AISHELL_PLAYBOOK_LINKS and AISHELL_CLAUDE_ADD_DIR, and the image tag stays the last token
  done: true
- title: docker_args --entrypoint, --env-file and --health-cmd, with = and as two tokens, are refused under default and strict
  done: true
- title: A docker_args token docker run would read as the image or its command, and a -- token, are refused; flags with values, grouped short flags and no-value flags such as --init pass
  done: true
- title: Env names starting with AISHELL_ or LD_, BASH_ENV, ENV, SHELLOPTS, BASHOPTS and BASH_FUNC_* are refused in config env map and list form and in docker_args -e, --env, --env=, -eNAME= and grouped short flags
  done: true
- title: Destinations at, under or above /etc, /usr, /bin, /sbin, /lib, /lib32, /lib64, /libx32 are refused in mounts, -v/--volume, --mount (dst, destination, target) and --tmpfs, after lexical normalization
  done: true
- title: --unsafe-docker-args lets each new refused entry through with one warning each; --unsafe does not; aishell check reports them as failures
  done: true
- title: 'Ordinary config keeps working: env FOO, docker_args --cpus 2 -e BAR=1, --hostname, --tmpfs /tmp, mounts under ~ and the project'
  done: true
- title: The entrypoint runs its root steps in a subshell with a cleaned environment and the fixed PATH, calls /usr/local/bin/gosu by path, and keeps the original environment for pre_start and the final exec
  done: true
- title: The entrypoint's root chowns and writes under ~ and in the --add-dir folder skip mount points (the ~/.local chown prunes them), and the writes the user can make run as the user through gosu; a fixture test of the mount-point helper shows mount points and their ancestors detected
  done: true
- title: The aishell ps probe runs /bin/sh with -e PATH set to the fixed PATH
  done: true
- title: CONTEXT.md Refused entry carries the approved text verbatim; CONFIGURATION.md, ARCHITECTURE.md and CHANGELOG describe the new refusals and the ordering
  done: true
---

## Description

Under the `strict` Security profile, a config file can make the Harness run as root, or make the root entrypoint act on a path or a program the config chose. ADR 0006 says "Config can add restrictions, never relax them", and `strict` is the profile meant to deny root. Anything that can write a config file the start reads can trigger it, including a Harness that writes the Project config or the Local config inside the read-write project mount, and gets root at the next start. Under `default` the user already has passwordless sudo, so nothing is gained there, but every refusal below applies under every Security profile.

### What fails today (aishell@495c3bf)

- aishell emits `LOCAL_UID`, `LOCAL_GID` and `LOCAL_HOME` first on the docker argv; config `env` and `docker_args -e` come later and win. With `LOCAL_UID=0` the entrypoint ends in `exec gosu 0:0`, and the Harness runs as root with the capabilities `strict` keeps.
- `AISHELL_PLAYBOOK_LINKS` and `AISHELL_CLAUDE_ADD_DIR` come after config `env` only when aishell uses them, and always before `docker_args`. `env: {AISHELL_CLAUDE_ADD_DIR: /}` makes the root entrypoint run `chown -hR` on `/`.
- `docker_args` may carry `--entrypoint` (skips gosu), `--env-file`, `--health-cmd` (runs as root), and positional tokens that become the image or its command.
- Config `env` and `docker_args -e` may set names bash and the dynamic loader read when the root entrypoint starts (`BASH_ENV`, `LD_PRELOAD`, ...), and `PATH` and the like, which the entrypoint's root steps use.
- `mounts`, `-v`, `--mount` and `--tmpfs` may put a destination over `/usr` or `/etc`, where the entrypoint, gosu and the loader's files live.
- The entrypoint's root `chown -R` of `~/.local` and its other root writes under `~` follow config and Harness config mounts, so `mounts: ["/etc:~/.local/x"]` hands host `/etc` to the Sandbox user.
- `aishell ps` runs `docker exec <container> sh -c ...` as root with the container's `PATH`.

### What to build

A start refuses, under every Security profile, with the existing Refused entry error (exit 1, each entry named, `--unsafe-docker-args` lets it through with a warning, `--unsafe` does not):

- `docker_args` flags `--entrypoint`, `--env-file` and `--health-cmd`, written with `=` or as two tokens;
- a `docker_args` token that docker run would read as the image or its command, `--` included;
- an env name, in config `env` (map or list form) or in a `docker_args` `-e`/`--env` value, that starts with `AISHELL_` or `LD_`, is one of `BASH_ENV`, `ENV`, `SHELLOPTS`, `BASHOPTS`, or starts with `BASH_FUNC_`;
- a destination in `mounts`, `docker_args -v/--volume`, `--mount` or `--tmpfs` that is, lies under, or lies above one of `/etc`, `/usr`, `/bin`, `/sbin`, `/lib`, `/lib32`, `/lib64`, `/libx32`.

`aishell check` reports these as failures, as it reports the existing refused entries.

aishell's own entrypoint inputs (`LOCAL_UID`, `LOCAL_GID`, `LOCAL_HOME`, `AISHELL_PLAYBOOK_LINKS`, `AISHELL_CLAUDE_ADD_DIR`) come after config `env` and `docker_args` on the argv, just before the image, so the last value Docker keeps for each is aishell's.

The entrypoint runs its root steps in a cleaned environment with a fixed `PATH`, and calls gosu by absolute path. The Harness and `pre_start` still get the config environment. The root chowns and writes under `~`, and the `--add-dir` folder setup, stay out of mount points, so no mount is refused for them. The `aishell ps` probe runs `/bin/sh` with a fixed `PATH`.

The CONTEXT.md "Refused entry" entry, CONFIGURATION.md (`docker_args`, `env`, `mounts`), ARCHITECTURE.md and the CHANGELOG say what is refused.

Left out, filed as aix-01m98zg4qs1f by the user's decision of 2026-12-07T19:25Z: a mount destination that reaches a system path through a symlink, the entrypoint's root writes in `/tmp`, and every further way in listed there.

### Decisions

Settled by the user (notes of 2026-12-07T15:00, 18:40, 18:46, 19:13 and 19:25):

- Rule: no config value sets an input the root entrypoint reads. aishell emits its own entrypoint inputs last, and `docker_args` may not replace the entrypoint ("(a)", user, 2026-12-07T18:40Z).
- Refuse config env names starting with `AISHELL_`, in map and list form ("yes", user, 2026-12-07T18:40Z).
- The refusals apply under every Security profile ("every", user, 2026-12-07T18:40Z).
- Refuse positional `docker_args` tokens, told apart from a flag's value by a table of docker run's no-value flags; `--unsafe-docker-args` overrides it ("all recommended", user, 2026-12-07T18:46Z).
- Refuse the env names bash reads at startup (`BASH_ENV`, `ENV`, `SHELLOPTS`, `BASHOPTS`, `BASH_FUNC_*`) and `LD_*`; run the entrypoint's root steps with a fixed `PATH` and a cleaned environment; no full deny-list of other names ("all recommended", user, 2026-12-07T18:46Z).
- Refuse `docker_args --env-file`; aishell does not read the file on the host ("all recommended", user, 2026-12-07T18:46Z).
- The recursive chowns and the other root writes under `~` (`~/.bashrc`, `~/.bash_aliases`, `~/.m2`, `~/.gitconfig`, the `--add-dir` folder mkdir/ln) stay out of mount points; no mount destination under `~` is refused ("all as recommended", user, 2026-12-07T19:13Z).
- System paths: `/etc`, `/usr`, `/bin`, `/sbin`, `/lib`, `/lib32`, `/lib64`, `/libx32` (refine's choice, standing under "all as recommended", user, 2026-12-07T19:13Z).
- CONTEXT.md "Refused entry" becomes, verbatim ("all as recommended", user, 2026-12-07T19:13Z): "A `docker_args`, `mounts` or `env` entry that would weaken a **Sandbox**'s isolation or reach what the entrypoint does as root (privilege, capabilities, security options, a host namespace, another network or **Runtime**, a device, the Docker socket, the entrypoint or image, an env file, a mount over a system path, an env name the entrypoint or bash reads at startup), so the Sandbox does not start under any **Security profile** unless the **Global flag** `--unsafe-docker-args` lets it through. The list is fixed in aishell; config cannot shorten it."
- Land this slice now; the symlinked mount destination, the root writes in `/tmp`, and any further way in a refine finds go to aix-01m98zg4qs1f ("agree", user, 2026-12-07T19:25Z).

Assumed:

- The new refusals live in `aishell.validation`: `refused-entries` takes the env names and mount destinations beside the docker_args tokens and mount sources, and reports `{:key "env"|"docker_args"|"mounts" :entry s}`. `docker-run/refused-entries` stays the one caller-facing function, so a start, `exec`, `vscode` and `aishell check` all see the same list.
- docker_args is read as Docker's pflag reads it: `--flag=value`, `--flag value`, short flags grouped (`-it`), and a short flag's value attached (`-eLD_PRELOAD=x`, `-v/x:/etc`) or in the next token. The no-value table is docker run's bool flags from https://docs.docker.com/reference/cli/docker/container/run/ (`-d`, `-i`, `-t`, `-P`, `-q`, `--init`, `--rm`, `--privileged`, `--read-only`, `--sig-proxy`, `--oom-kill-disable`, `--no-healthcheck`, `--use-api-socket`, `--help`, `--disable-content-trust`); any other flag takes a value. A flag missing from the table and added to Docker later as a bool makes the next token read as its value: a known limit, named in a code comment.
- An env name is the text before the first `=` of the entry Docker gets (a map key with `=` in it counts by the part before it), trimmed; the passthrough form `NAME` counts by `NAME`.
- A mount destination is normalized lexically as Docker's `filepath.Clean` does (`//etc`, `/usr/../etc`, a trailing `/`) before the comparison; `/` lies above every system path and is refused. A `-v` with one part is an anonymous volume at that destination. A `--mount` value is read as CSV, `dst`, `destination` and `target` alike. A `mounts` entry's destination is `util/mount-dest` of it, without any `:ro`/`:rw` suffix.
- `LOCAL_*` names are not refused: the ordering makes aishell's value win.
- Ordering: the five entrypoint inputs move to one block between `docker-arg-tokens` and the image tag. Harness `:runtime-env` stays before `docker_args`, so ADR 0008's chain (config env < runtime-env < docker_args) still holds and needs no edit.
- The entrypoint's root steps run in one subshell that unsets every exported name except `LOCAL_UID`, `LOCAL_GID`, `LOCAL_HOME`, `AISHELL_PLAYBOOK_LINKS`, `AISHELL_CLAUDE_ADD_DIR`, `HARNESS_ALIAS_*`, `TERM` and `PWD`, then sets `PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin`. The parent shell keeps the original environment for the `pre_start` launch and the final `exec`, and calls `/usr/local/bin/gosu` by path.
- Mount points come from `/proc/self/mountinfo`. A root write to a path is skipped when the path or any ancestor below `/` is a mount point; the `~/.local` chown walks the tree and prunes every mount point inside it. aishell's own Playbook tmpfs at `~/.agents/skills` is no exception: the writes into it, and the writes the Sandbox user can make anyway (`git config --global`, the `~/.bashrc` and `~/.bash_aliases` lines, `~/.m2`, the Playbook links), run as the Sandbox user through gosu instead of as root, so a mounted `~/.gitconfig` or `~/.bashrc` keeps getting its lines.
- The `aishell ps` probe runs `docker exec -e PATH=<the fixed PATH> <container> /bin/sh -c ...`.
- `--health-cmd` joins `refused-docker-flags` with `--entrypoint` and `--env-file`.
- The mount-point helper is a shell function that takes the mountinfo file as an argument, so a test runs it with bash on a fixture file; the rest of the entrypoint is tested as text.
- The entrypoint changed, so the Foundation image rebuilds once; the CHANGELOG entry says so.

Door sweep:

- Rule: no config value sets an input that the root entrypoint, or a root process aishell starts in the Sandbox, reads.
- Doors to the asset (root in the Sandbox under `strict`): config `env` map and list; `docker_args` `-e`/`--env` (long, short, attached, grouped), `--env-file`, `--entrypoint`, `--health-cmd`, positional tokens; `mounts`, `-v`/`--volume`, `--mount`, `--tmpfs` destinations; the entrypoint's root steps (env reads, PATH lookups, chowns and writes under `~` and in the `--add-dir` folder); the `aishell ps` probe. Each config layer (Global, project, Local) reaches each door through the merged config.
- What the fix reads from untrusted input: env names, docker_args tokens, mount destinations, all as text; nothing on the host filesystem.
- Cost one caller can make the fix pay: one pass over the config's entries; no I/O.
- What aishell trusts: only the values it computes itself (uid, gid, home, Playbook plan).
- Boundary: config file to docker argv, then the container env to the root entrypoint.
- Where the check lives: `aishell.validation/refused-entries` before any docker call; the entrypoint's cleaned subshell and mount-point check inside the container.
- Mechanism: the ordering makes aishell's entrypoint inputs impossible to override; the rest are checks. The change that makes the class impossible is the entrypoint dropping root before it reads any config-controlled path or variable: aix-01m98zg4qs1f (design C).
- Refused-case tests: one per door inside the slice (each refused flag in both spellings, a positional token and `--`, each env name family in map, list, `-e`, `--env=`, `-eNAME=` and `-ie NAME`, each destination form, the last `LOCAL_UID` on the argv for config `env` and `docker_args -e`, the entrypoint text for the cleaned subshell, gosu by path and the probe's argv, the mount-point helper on a fixture).

Class sweep:

- Class: every place where a config value, or a file a Harness can write, reaches something the Sandbox's root processes read or write.
- Searches: `rg -n '"-e"|--env' src/aishell/docker/run.clj` (every env aishell emits and its position); `rg -n 'chown|mkdir|ln -s|touch|rm -f|> ' src/aishell/docker/templates.clj` (every root write in the entrypoint); `rg -n '\$\{?[A-Z_]+' src/aishell/docker/templates.clj` inside `entrypoint-script` (every env read); `rg -n '"docker" "exec"|"docker" "run"' src` (every root process aishell starts); docker run's flag list at the link above (every flag that sets env, entrypoint, command, user, mounts or a root-run command).
- In (default mechanism, settled above): `LOCAL_*` and `AISHELL_*` ordering; `AISHELL_*`, bash startup and `LD_*` names; `--entrypoint`, `--env-file`, `--health-cmd`; positional tokens and `--`; destinations over system paths for every mount spelling; `PATH`, `BABASHKA_BBIN_BIN_DIR`, `GIT_CONFIG_*` and glibc's unsecure names inside the root steps (cleaned subshell); every root write under `~` and in `/aishell/claude-playbooks`; the opencode Harness config mount under `~/.local/share` (pruned); the `aishell ps` probe.
- To file, into aix-01m98zg4qs1f (user's decision B, 2026-12-07T19:25Z): a destination reaching a system path through a symlink; the root writes in `/tmp`; `docker_args --use-api-socket` (Docker 28+, bind-mounts the Docker API socket and credentials, names no `docker.sock`); the variables the root bash process reads at its own startup, before any cleaning (`LOCPATH` with `LANG`/`LC_*`, `GCONV_PATH`, `NLSPATH`, `MALLOC_*`, `GLIBC_TUNABLES`, `GLOBIGNORE`, `EXECIGNORE`); root processes outside aishell's code that inherit the container env, such as VS Code's attach before it switches to `remoteUser` (not checked); the `pi_packages` install container, which runs `/tools/npm/bin/pi` as root from a Harness volume the Sandbox mounts read-write when `pi_packages` is set.
- Out: `--user` (the entrypoint already runs as root; another uid breaks gosu); `--group-add` (gosu sets the supplementary groups from `/etc/group`); `-w`/`PWD` (written into `~/.gitconfig` as data, by the user); `TERM` (root `infocmp` only reads, output discarded); `HARNESS_ALIAS_*` and `PRE_START` (run as the user); `aishell attach` (`docker exec -u developer`); `--read-only` (only stops the start); `ports` and `pre_start` values (one argv token each, never a flag); `pi.clj`'s and `volume.clj`'s own `--entrypoint` (aishell's argv, not `docker_args`); `/usr/local/share/*` chowns (image paths, under refused `/usr`, fresh each `--rm` start).

## Notes

**2026-12-07T15:00:15.366158584Z**

Second path to the same class, through config `env` (aishell@f2329dc). aishell emits `AISHELL_PLAYBOOK_LINKS` and `AISHELL_CLAUDE_ADD_DIR` only when it uses them: `build-playbook-env-args` (`src/aishell/docker/run.clj:691-710`) adds the links only when the plan has folder Playbook Skills, and the add-dir folder only when `harness-add-dir` (`run.clj:684-689`) finds an enabled Harness with an add-dir flag. In any other start nothing comes after config `env` (`run.clj:907-909`) for those names, so `env: {AISHELL_CLAUDE_ADD_DIR: /}` reaches the root entrypoint as is. The entrypoint then runs `mkdir -p`, `ln -sfn` and `chown -hR "$USER_ID:$GROUP_ID" "$AISHELL_CLAUDE_ADD_DIR"` on that path (`src/aishell/docker/templates.clj:557-561`), which hands the Sandbox user every file under it. `AISHELL_PLAYBOOK_LINKS` reaches `ln -sfnT` and `chown -h` the same way (`templates.clj:544-552`); the pair regex at `templates.clj:548` keeps it inside ~/.agents/skills, but the add-dir block has no guard.

Decision: the fix also refuses config `env` names that start with `AISHELL_`, under the same rule (no config value sets an input the root entrypoint reads), in both the map and the list form of `env`.

Test to add: a config `env` map and a config `env` list setting `AISHELL_CLAUDE_ADD_DIR` in a start with no Playbook plan are refused.

**2026-12-07T18:40:19.047661676Z**

Decisions settled by the user (2026-12-07T18:40Z, Iris session), after the earlier refine --auto failed on the class sweep:

1. Widen this ticket ("(a)", user, 2026-12-07). Besides the three fixes (aishell emits its own entrypoint -e inputs last, after config env and docker_args; --entrypoint refused in docker_args), the ticket also refuses config env names that bash and the dynamic loader read (BASH_ENV, ENV, LD_* and the like; the refine settles the exact list), and refuses config mounts, docker_args -v and --mount destinations over image system paths (the entrypoint, gosu, /etc, /usr and the like; the refine settles the exact list).
2. These refusals apply under every security profile, like the existing refused flags ("every", user, 2026-12-07).
3. Refuse config env names that start with AISHELL_ ("yes", user, 2026-12-07). This approves the AISHELL_ decision in the 2026-12-07T15:00 note.

Ruled out by the user: keeping the three fixes and filing the rest as separate tickets; a non-bash entrypoint redesign or ADR.

**2026-12-07T18:46:59.690071274Z**

Decisions settled by the user (2026-12-07T18:46Z, user's words "all recommended"), approving the three recommendations from the second refine --auto run:

1. Refuse positional docker_args tokens: a token that would become the image or its command (e.g. [ubuntu, bash, -c, id]). A table of docker run's no-value flags tells a flag's value from a positional. Applies under every profile; --unsafe-docker-args overrides it, like the existing refusals.
2. Refuse config env names bash reads at startup (BASH_ENV, ENV, SHELLOPTS, BASHOPTS, BASH_FUNC_*, LD_*), and make the entrypoint run its root steps with a fixed PATH and a cleaned environment. The cleaned environment covers PATH, BABASHKA_BBIN_BIN_DIR, GIT_CONFIG_*, glibc's unsecure names and the like. A full deny-list of such names is rejected.
3. Refuse docker_args --env-file (added to the refused flags). Reading the file on the host is rejected.

Approver: the user ("all recommended", 2026-12-07T18:46Z). Ruled out earlier and still out: filing parts separately; a non-bash entrypoint redesign or ADR.

**2026-12-07T19:13:33.713274714Z**

Decisions settled by the user (2026-12-07T19:13Z, user's words "all as recommended"), answering the two open decisions from the third refine --auto run:

1. The entrypoint's root chown -R of ~/.local (templates.clj:474-475) follows mounts, so mounts: ["/etc:~/.local/x"] hands host /etc to the Sandbox user. Decision: in this ticket, make the entrypoint's recursive chowns stay out of mount points, and do the same for the other root writes under ~ (~/.bashrc, ~/.bash_aliases, ~/.m2, ~/.gitconfig, the --add-dir folder mkdir/ln), so no mount is refused for this. Rejected: refusing mount destinations under ~; filing it apart.
2. CONTEXT.md "Refused entry" (line 101) is replaced by this text, approved verbatim by the user:

"A `docker_args`, `mounts` or `env` entry that would weaken a **Sandbox**'s isolation or reach what the entrypoint does as root (privilege, capabilities, security options, a host namespace, another network or **Runtime**, a device, the Docker socket, the entrypoint or image, an env file, a mount over a system path, an env name the entrypoint or bash reads at startup), so the Sandbox does not start under any **Security profile** unless the **Global flag** `--unsafe-docker-args` lets it through. The list is fixed in aishell; config cannot shorten it."

The refine's settled choice stands: system paths are /etc, /usr, /bin, /sbin, /lib, /lib32, /lib64, /libx32.

Approver: the user ("all as recommended", 2026-12-07T19:13Z). Ruled out earlier and still out: filing parts separately (except two sibling tickets filed apart by the user's own mandate: the .aishell/Dockerfile rewrite and docker_args --gpus); a non-bash entrypoint redesign or ADR.

**2026-12-07T19:17:59.450519672Z**

Fourth refine --auto run (2026-12-07T19:17Z): result fail, nothing rewritten. The decisions of 18:40, 18:46 and 19:13 cover the slice except the two siblings below. Each needs more than the default mechanism, so each is a yours-tier decision. The next run reads them here.

### Open decision 1: a mount destination that reaches a system path through a symlink

The 19:13 note refuses mount destinations over /etc, /usr, /bin, /sbin, /lib, /lib32, /lib64 and /libx32. Docker resolves a bind destination's symlinks inside the container root, after the shallower mounts are in place. Docker sorts mounts by depth, so the project mount is in place first. A Harness can create `<project>/l -> /usr/local/bin` in the read-write project mount and write `mounts: ["<project>/payload:<project>/l/entrypoint.sh"]` in the Local config. The destination string is under the project, so a check on the text passes it, but the next start mounts the payload over the entrypoint, and that runs as root. A link to /etc works the same way through /etc/ld.so.preload. The same door is open through any Harness-writable host bind, such as ~/.claude. This was read from Docker's and runc's mount code, not observed: the sandbox has no Docker.

Options:
- (a) Resolve each config destination (mounts, -v/--volume, --mount dst/target, --tmpfs) on the host where it falls under a host bind of the same start (the project mount, the worktree git dir, Harness config mounts, other config mounts), following symlinks as Docker does inside the container root. Refuse it when the result is a system path.
- (b) Refuse a config destination under a host bind of the same start when any part of its path that exists on the host is a symlink. No emulation of Docker's resolution.
- (c) Refuse every config destination that lies inside another bind of the start. This also refuses ordinary nested mounts, such as a cache mount at <project>/node_modules.

Recommended: (b). It is the smallest check that closes the door, it needs no copy of Docker's resolution rules, and legitimate destinations rarely pass through a symlink. All three options are checks, not a mechanism: a Harness in a second running Sandbox of the same project can swap a symlink between the check and docker run, and the Docker CLI has no option to stop a destination from following symlinks. Related: aix-01m8ce7kxcxe already plans to judge mount sources by their resolved path, for the daemon socket.

### Open decision 2: the entrypoint's root writes in /tmp

/tmp is not a system path, and the 19:13 decision covers only root writes under ~. As root, the entrypoint runs `rm -f /tmp/bbin*` and the sentinel rm, `touch` and `chown` /tmp/aishell.entrypoint-done (chown follows symlinks), and in the pre_start subshell the `> /tmp/pre-start.log` redirect, `touch /tmp/pre-start.done` and `echo > /tmp/pre-start.failed` (templates.clj:589-638). With `mounts: ["<project>/t:/tmp"]` that directory is Harness-writable and not sticky, so the kernel's protected_symlinks does not apply. A planted `pre-start.log -> /etc/ld.so.preload` makes root create that file and fill it with pre_start's output. The next root process in the container loads the library: the bootstrap probe's `docker exec` from `aishell ps` (bootstrap.clj:86) is one.

Options:
- (a) Make every entrypoint write and unlink in /tmp as the Sandbox user through gosu, the pre_start log redirect included. A mount over /tmp then gets only writes the user could make. Nothing is refused and `aishell ps` keeps working.
- (b) Add /tmp to the refused system paths. This changes the list the earlier refine settled.
- (c) Skip the /tmp writes when /tmp is a mount, the same rule as ~. `aishell ps` would then never report such a Sandbox as ready.

Recommended: (a). It keeps the 19:13 choice of refusing no mount for root writes, and it keeps readiness working.

### Siblings counted as covered by the decisions already made

- The bootstrap probe `docker exec <container> sh -c ...` (bootstrap.clj:86) runs as root with the container's env, so config `env: {PATH: <project>/bin:...}` decides which `sh` runs as root. This is covered by the 18:46 mechanism (root steps run with a fixed PATH and a cleaned environment): the probe runs /bin/sh by absolute path with `-e PATH=` set to a fixed value.
- `docker_args --health-cmd` runs its command as root, the image's default user, outside the entrypoint. This is covered by the mechanism that refuses --entrypoint and --env-file: add `--health-cmd` to refused-docker-flags.
- `--tmpfs` and `--mount type=tmpfs|volume|image` destinations are covered by the 18:40 destination refusal on system paths.
- The ~/.local chown also descends into the opencode Harness config mount at ~/.local/share/opencode (harness.clj:75). This is covered by the 19:13 rule that root writes stay out of mount points. A mount at ~ itself puts every write under ~ inside a mount, so the 19:13 check applies to each target's containing filesystem as well as the target itself.

Filed apart by the user's mandate, not part of this ticket: the .aishell/Dockerfile rewrite and docker_args --gpus.

host_needed_to_land (this run's reading): no. The criteria can be checked with argv and refusal tests and with tests of the entrypoint text. The container-side checks (uid under strict, a mount left un-chowned) run on the host after landing.

**2026-12-07T19:25:23.384990315Z**

Decision settled by the user (2026-12-07T19:25Z, user's word "agree"), on the option Iris put after the fourth refine --auto run: "(B) Land now: land what's already decided as this ticket and file the remaining ways in as one follow-up ticket", with "(C) as the follow-up ticket". C: the entrypoint drops root before reading any config-controlled path or variable, recorded as an ADR.

This ticket's slice is exactly what the notes of 15:00, 18:40, 18:46 and 19:13 decide:
- aishell emits its own entrypoint -e inputs last, after config env and docker_args;
- refused docker_args flags: --entrypoint, --env-file, and positional tokens that would become the image or its command;
- refused config env names: AISHELL_*, the names bash reads at startup (BASH_ENV, ENV, SHELLOPTS, BASHOPTS, BASH_FUNC_*), LD_*;
- the entrypoint's root steps run in a cleaned environment with a fixed PATH;
- refused mount destinations over the system paths /etc, /usr, /bin, /sbin, /lib, /lib32, /lib64, /libx32;
- root chowns and writes under ~ skip mount points;
- the approved CONTEXT.md "Refused entry" text;
- all of it under every Security profile, with --unsafe-docker-args as the override.

The fourth refine's open decisions are resolved as "moved to the follow-up ticket":
1. Open decision 1 (a mount destination that reaches a system path through a symlink): moved to the follow-up ticket.
2. Open decision 2 (the entrypoint's root writes in /tmp): moved to the follow-up ticket.

Any further way in that a later refine of this ticket finds also goes to the follow-up ticket, not back to the user; it counts as outcome-settled by this decision.

Approver: the user ("agree", 2026-12-07T19:25Z).

**2026-12-07T19:25:47.311158413Z**

Follow-up ticket filed: aix-01m98zg4qs1f (the entrypoint drops root before reading any config-controlled path or variable, as an ADR). It is the home of the siblings this ticket leaves out: the symlinked mount destination, the root writes in /tmp, and any further way in a refine of this ticket finds.

**2026-12-07T20:01:28.935290915Z**

Landing notes (2026-12-07). Two assumed Decisions were met by a stronger form: the root steps run in a separate process started with /usr/bin/env -i (only LOCAL_*-derived USER_ID, GROUP_ID, HOME, AISHELL_CLAUDE_ADD_DIR and the fixed PATH), not a subshell that unsets names, so names bash cannot unset are gone too; and the ~/.local and --add-dir chowns skip every path on another filesystem than the folder (find -xdev plus a st_dev check), which also covers single-file mounts and mount names holding glob characters, instead of pruning mountinfo names. A dangling value-taking docker_args flag and a --mount value with a line break are refused, and --mount keys are read in any case, last one winning, as Docker reads them (cold skeptic findings).

Host checks after landing (the sandbox has no Docker): run `aishell update` so the Foundation image rebuilds with the new entrypoint, then in a project whose config.yaml sets `security_profile: strict` and `env: {LOCAL_UID: "0"}` run `aishell exec id -u` and expect your host uid, not 0; with `docker_args: [-e, LOCAL_UID=0]` the same. With `mounts: ["/tmp/aishell-probe:~/.local/probe"]` (mkdir /tmp/aishell-probe and touch a file in it, owned by another uid or root) start `aishell` and check on the host that `ls -ln /tmp/aishell-probe` still shows the original owner. Start `aishell` with `pre_start: "echo ok"` and check that `aishell ps` reaches ready, and that `aishell attach` and the `claude` alias work.

**2026-12-07T20:01:29.157847704Z**

Config can no longer set the root entrypoint's inputs: aishell emits LOCAL_*/AISHELL_* after env and docker_args; docker_args --entrypoint, --env-file, --health-cmd, positional tokens and dangling flags, env names AISHELL_*/LD_*/bash startup names, and mount destinations over /, /etc, /usr, /bin, /sbin, /lib* are refused under every profile; the entrypoint runs root steps with a cleaned env and fixed PATH, keeps root writes out of mounts, and the ps probe runs /bin/sh with a fixed PATH. Container-side checks run on the host.
