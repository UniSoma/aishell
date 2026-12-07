---
id: aix-01m98dm4zkj4
title: Config can run the Harness as root under strict through LOCAL_UID or --entrypoint
status: open
type: bug
priority: 2
mode: afk
created: '2026-12-07T14:13:18.962920201Z'
updated: '2026-12-07T19:25:47.311158413Z'
tags:
- needs-triage
links:
- aix-01m98z2ksptz
- aix-01m98z2m2wdx
- aix-01m98zg4qs1f
---

## Description

Under the `strict` security profile, a config file can make the Harness run as root. ADR 0006 says "Config can add restrictions, never relax them", and `strict` is the profile meant to deny root. Found in a pre-push review and left out of that range, because the cause predates it.

### What fails

The entrypoint runs as root and reads the Sandbox user's identity from `LOCAL_UID`, `LOCAL_GID` and `LOCAL_HOME`. aishell emits those three early on the docker argv, and config values come after them. Docker keeps the last `-e` for a name, so a later `LOCAL_UID=0` wins.

Three config paths reach it:

- Config `env`, as a map or a list: `env: {LOCAL_UID: "0", LOCAL_GID: "0"}`.
- `docker_args: [-e, LOCAL_UID=0]` or `--env=LOCAL_UID=0`. `--env-file` probably works too; nobody has checked whether a later `-e` beats it.
- `docker_args: [--entrypoint, bash]`. This skips gosu, and the container runs as the image's default user, root. The refused-flag list does not hold `--entrypoint`.

With `LOCAL_UID=0`, the entrypoint sets `USER_ID=0`, `usermod -u 0` fails and `|| true` hides the failure, and `exec gosu "0:0"` starts the Harness as root. It keeps the capabilities `strict` grants back (CHOWN, SETUID, SETGID, FOWNER, DAC_OVERRIDE).

Under the `default` profile nothing is gained, because the entrypoint already gives the user passwordless sudo. Only `strict` loses its guarantee.

`--user` is not part of the class. The entrypoint already runs as root, so `--user 0` changes nothing, and any other uid only breaks gosu.

### Who can trigger it

Anything that can write a config file the start reads. That includes the Project config and the Local config, which sit inside the read-write project mount. A Harness in a running Sandbox can write one of them and get root at the next start.

### Evidence (aishell@4a6e0fe)

- `src/aishell/docker/run.clj:784-787` emits `LOCAL_UID`, `LOCAL_GID` and `LOCAL_HOME` in the first block of the argv.
- `src/aishell/docker/run.clj:836-838` emits config `env` after them.
- `src/aishell/docker/run.clj:864-865` emits `docker_args` after that, just before the image tag at `:868`.
- `src/aishell/validation.clj:15-17`: `refused-docker-flags` has no `--entrypoint`.
- `src/aishell/docker/templates.clj:445-447` reads the three variables; `:458-459` runs `usermod` with `|| true`; `:641` runs `exec gosu "$USER_ID:$GROUP_ID"`.
- `src/aishell/docker/templates.clj:509-510` writes the sudoers line, which is why `default` has nothing to lose.
- `src/aishell/docker/run.clj:270`: `strict` adds `no-new-privileges` and `--cap-drop ALL`.
- `docs/adr/0006-harden-on-docker-with-an-egress-proxy.md:74`: "Config can add restrictions, never relax them".

A probe called `run/build-docker-args` with `{:security_profile "strict" :env {:LOCAL_UID "0" :LOCAL_GID "0"}}` and Claude enabled. The argv held `LOCAL_UID=<host uid>` first and `LOCAL_UID=0` last. `[-e LOCAL_UID=0]`, `[--env=LOCAL_UID=0]`, `[--entrypoint bash]`, `[--env-file /tmp/x]` and `[--user 0]` were each accepted with no refusal. The probe gave the same result at 2ce604c, so the cause predates the reviewed range. No container ran: the sandbox has no Docker, so the container side is read from the entrypoint code, not observed.

The same ordering affects the Playbook variables the entrypoint reads as root. At 4a6e0fe, `build-playbook-env-args` (`run.clj:843-844`) comes after config `env`, but `docker_args -e` still comes after it and can set `AISHELL_PLAYBOOK_LINKS` or `AISHELL_CLAUDE_ADD_DIR`. The entrypoint runs `chown -hR` as root on `AISHELL_CLAUDE_ADD_DIR` (`templates.clj:557-560`).

### Rule that closes the class

No config value sets an input that the root entrypoint reads. aishell emits its own entrypoint inputs last on the argv, after config `env` and `docker_args`, and `docker_args` may not replace the entrypoint.

### Proposed fix

- Move the three identity `-e` pairs out of the first block (`run.clj:784-787`) to just before `(conj image-tag)`, after `docker-arg-tokens`.
- Move the Playbook entrypoint variables (`AISHELL_PLAYBOOK_LINKS`, `AISHELL_CLAUDE_ADD_DIR`) to the same place.
- Add `"--entrypoint"` to `refused-docker-flags`. `--unsafe-docker-args` still lets it through, as for the other refused flags.

A prototype of the first and third change passed the full suite (471 tests, 0 failures), and no existing test depended on where the identity variables sit. `pi.clj:76` sets its own `--entrypoint ""` outside `docker_args`, so the refusal does not touch it.

### Tests to write first

- A config `env` map, a config `env` list, and `docker_args -e` each setting `LOCAL_UID=0`: the last `LOCAL_UID` on the argv is still the host uid.
- `docker_args` with `--entrypoint bash` and `--entrypoint=bash` is refused.
- Ordinary uses keep working: `env: {FOO: bar}` arrives as the last `FOO`, `docker_args: [--cpus, 2, -e, BAR=1]` keeps both, and the image tag stays the last token.

Confirming that the Harness no longer runs as uid 0 under `strict` needs Docker on the host.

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
