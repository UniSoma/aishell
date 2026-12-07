---
id: aix-01m98zg4qs1f
title: The entrypoint reads config-controlled paths and variables as root under strict
status: open
type: bug
priority: 2
mode: hitl
created: '2026-12-07T19:25:42.009101731Z'
updated: '2026-12-07T23:59:25.712635288Z'
tags:
- security
links:
- aix-01m98dm4zkj4
- aix-01m98z2ksptz
---

## Description





Under the `strict` Security profile the root entrypoint reads paths and variables that config, or a Harness through the read-write project mount, controls. aix-01m98dm4zkj4 closes the ways in its refines settled with refusal lists and a cleaned root environment. Four refine --auto runs of it each found new ways in, so the user chose (2026-12-07T19:25Z, "agree") to land that slice and move the rest here, under one design.

### Design to settle (C)

The entrypoint drops root before it reads any config-controlled path or variable. Everything it must do as root (identity setup from aishell's own LOCAL_UID/LOCAL_GID/LOCAL_HOME, user creation, fixed image paths) runs first, on inputs config cannot set; every step that touches a mount, a config env value or a path under ~ or /tmp runs after the switch, as the Sandbox user through gosu. A refusal list then no longer has to name every way a path or variable reaches root.

Record the design as an ADR when this ticket is refined. It amends the earlier rulings on aix-01m98dm4zkj4 that ruled out "a non-bash entrypoint redesign or ADR"; the user's 19:25 decision makes this the follow-up for that reason.

### Holes this ticket must close

From the fourth refine --auto run of aix-01m98dm4zkj4 (its 2026-12-07T19:17Z note). Read from Docker's and runc's mount code and from the entrypoint text; none was observed, since the sandbox has no Docker.

1. A mount destination that reaches a system path through a symlink. Docker resolves a bind destination's symlinks inside the container root after shallower mounts are in place, and sorts mounts by depth, so the project mount is in place first. A Harness creates `<project>/l -> /usr/local/bin` in the read-write project mount and writes `mounts: ["<project>/payload:<project>/l/entrypoint.sh"]` in the Local config. The destination text is under the project, so aix-01m98dm4zkj4's system-path refusal passes it, and the next start mounts the payload over the entrypoint, which runs as root. A link to /etc works the same way through /etc/ld.so.preload, and any Harness-writable host bind (such as ~/.claude) opens the same door. Options the refine weighed: resolve destinations on the host as Docker does; refuse a destination under a host bind when part of its path is a symlink (recommended there); refuse every nested destination. All three are checks with a race against a second Sandbox of the same project swapping the link, which is why design C is the follow-up. Related: aix-01m8ce7kxcxe judges mount sources by their resolved path.
2. The entrypoint's root writes in /tmp. As root it runs `rm -f /tmp/bbin*`, removes, touches and chowns /tmp/aishell.entrypoint-done (chown follows symlinks), and in the pre_start subshell redirects to /tmp/pre-start.log, touches /tmp/pre-start.done and writes /tmp/pre-start.failed (src/aishell/docker/templates.clj:589-638 at a7e17c4). With `mounts: ["<project>/t:/tmp"]` that directory is Harness-writable and not sticky, so protected_symlinks does not apply. A planted `pre-start.log -> /etc/ld.so.preload` makes root create that file and fill it with pre_start's output; the next root process in the container, such as the bootstrap probe's `docker exec` from `aishell ps` (src/aishell/bootstrap.clj:86), loads the library. The refine recommended doing every /tmp write and unlink as the Sandbox user through gosu, which design C makes the rule.

3. `docker_args --use-api-socket` (Docker 28 and later, a no-value flag) bind-mounts the Docker API socket and the user's registry credentials into the container. It is not in `refused-docker-flags` and no token names `docker.sock`, so the refusal misses it, and Docker API access is root on the host. Unlike the rest of this list it is closed by adding the flag to the refused flags, not by design C. Source: https://docs.docker.com/reference/cli/docker/container/run/.
4. Variables the root entrypoint's bash process reads at its own startup, before any line of the script can clean the environment: `LOCPATH` (with `LANG`/`LC_*`, locale data parsed as root), `GCONV_PATH` (iconv modules loaded as code), `NLSPATH`, `MALLOC_*`, `GLIBC_TUNABLES`, and bash's `GLOBIGNORE` and `EXECIGNORE`, which change how the script runs. aix-01m98dm4zkj4 refuses only `BASH_ENV`, `ENV`, `SHELLOPTS`, `BASHOPTS`, `BASH_FUNC_*` and `LD_*`, and cleans the environment only for the root steps it runs in a subshell. Read from glibc's and bash's documented behavior, not observed. Design C closes it by starting the entrypoint from an empty environment, before any shell.
5. Root processes outside aishell's code that inherit the container environment, such as any command VS Code's attach runs through `docker exec` before it switches to `remoteUser`. Not checked: whether VS Code runs anything as root there.
6. The `pi_packages` install container (src/aishell/pi.clj:55-90) runs `/tools/npm/bin/pi` as root, with `PATH=/tools/npm/bin:...`, from the Harness volume, which a Sandbox mounts read-write when `pi_packages` is set (src/aishell/docker/run.clj, `build-harness-volume-args`), and the install leaves `chmod -R a+rwX /tools`. A Harness can replace that file from inside a Sandbox and have it run as root at the next install, in a container with the default capabilities and the host `~/.pi` bound. The same volume also carries a planted tool into every other Sandbox that shares it.

7. `usermod -u` in the entrypoint's root setup changes the owner of every file under the user's old home, `/home/developer`, that belongs to uid 1000, and shadow's walk does not stop at a mount point. A config mount under `/home/developer` (on Windows hosts that folder is the Sandbox home, so every mount under `~` sits there) on a host whose uid is not 1000 hands the host files of uid 1000 inside that mount to the Sandbox user. Read from shadow's `usermod.c` and `chowndir.c`, not observed. Found by the cold skeptic of aix-01m98dm4zkj4's landing.

Items 3 to 6 were found by the fifth refine --auto run of aix-01m98dm4zkj4 (2026-12-07), after the user's decision B; item 7 by that ticket's landing.

Any further way in that a refine of aix-01m98dm4zkj4 finds is added to this list.

### Out of scope

- The slice landed by aix-01m98dm4zkj4 (argv ordering, refused flags, env names and system-path destinations, cleaned root environment, root writes under ~ skipping mount points).
- aix-01m98z2ksptz: the Project extension Dockerfile rewrite, which needs its own design.

### Checking it

Container-side checks (the Harness uid under `strict`, a planted symlink left untouched by root) need Docker on the host.

## Notes

**2026-12-07T23:59:25.712635288Z**

New detail from the aix-01m997c2svhw landing's cold skeptic (2026-12-07): besides the /tmp/aishell.entrypoint-done symlink, root_setup runs rm -f /tmp/aishell.entrypoint-done /tmp/pre-start.done /tmp/pre-start.failed and rm -f /tmp/bbin* as root, and as_root_clean touch /tmp/pre-start.done; with a config host folder mounted at /tmp (not refused), root deletes host files named bbin* there. Closing rule is the one this ticket needs: refuse /tmp as a mount destination, or skip root's /tmp steps when /tmp is a mount point (or drop root before them).
