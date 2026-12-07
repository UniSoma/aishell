---
id: aix-01m98zg4qs1f
title: The entrypoint reads config-controlled paths and variables as root under strict
status: open
type: bug
priority: 2
mode: hitl
created: '2026-12-07T19:25:42.009101731Z'
updated: '2026-12-07T19:25:42.267098770Z'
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

Any further way in that a refine of aix-01m98dm4zkj4 finds is added to this list.

### Out of scope

- The slice landed by aix-01m98dm4zkj4 (argv ordering, refused flags, env names and system-path destinations, cleaned root environment, root writes under ~ skipping mount points).
- aix-01m98z2ksptz: the Project extension Dockerfile rewrite, which needs its own design.

### Checking it

Container-side checks (the Harness uid under `strict`, a planted symlink left untouched by root) need Docker on the host.
