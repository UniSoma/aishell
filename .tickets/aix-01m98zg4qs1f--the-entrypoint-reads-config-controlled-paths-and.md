---
id: aix-01m98zg4qs1f
title: 'The Sandbox never runs a process as root: no-root redesign for strict'
status: open
type: bug
priority: 1
mode: hitl
created: '2026-12-07T19:25:42.009101731Z'
updated: '2026-12-08T00:37:19.029051965Z'
tags:
- security
links:
- aix-01m98dm4zkj4
- aix-01m98z2ksptz
- aix-01m99hadkcgm
- aix-01m99hae42gf
- aix-01m997c2svhw
- aix-01m8cfkea9ac
---

## Description

Under the `strict` Security profile the entrypoint starts as root at every start and reads paths and variables that config, or a Harness through the read-write project mount, controls. aix-01m98dm4zkj4 (2766f4b) and aix-01m997c2svhw closed some ways in with refusal lists; every review found more. The second opinion on strict root (Iris wiki, mandates/2026-12-08-second-opinion-root-chown-report.md, 2026-12-08) diagnosed why: the deny-lists cover an open set, everything root bash, glibc and coreutils read, checked as text while Docker resolves later. The user chose its option (A) ("agree", user, 2026-12-08T00:23Z): ship 5.0.0 with the gaps documented in docs/CONFIGURATION.md "What strict does not yet hold against", and redesign so no process in the Sandbox runs as root. This ticket replaces the earlier design C (drop root before reading config), which the report rejected because it keeps a root window.

### Invariant

aishell never starts a uid-0 process in the Sandbox; under `strict` the kernel stops any process becoming one.

### Design (to settle at refine)

- `docker run --user <uid>:<gid>` for every Sandbox start, emitted after `docker_args` so Docker keeps aishell's value (src/aishell/docker/run.clj:958-966 already puts LOCAL_UID/LOCAL_GID/LOCAL_HOME there; uid and gid are host constants, run.clj:72-80). `docker exec` (bootstrap probe, src/aishell/docker/bootstrap.clj:80-92; `aishell exec`) and VS Code attach default to that user.
- `strict`: `--cap-drop ALL` with no `--cap-add` (delete `strict-capabilities`, run.clj:263-266) and `--security-opt no-new-privileges`.
- The Foundation image is built per uid, gid and home, and those three go into its content hash (src/aishell/docker/build.clj:64-70, `foundation-content-hash`), so a host with another uid gets its own image. Every root step the entrypoint runs today depends only on uid, gid and home, so each moves to build time or to the user (table below).
- gosu is removed (src/aishell/docker/templates.clj:296-303 install, 454 `GOSU`, 725 exec).
- The `pi_packages` install container (src/aishell/pi.clj:55-90) runs as the user too.
- Rejected by the report: design C as ticketed (keeps a root window); userns-remap or rootless Docker (daemon-level, not something aishell sets per Sandbox).

### Entrypoint root steps and where each goes

Line numbers are src/aishell/docker/templates.clj at 51ddbef.

| Root step today | Lines | Goes to |
|---|---|---|
| `groupmod -g`, `usermod -u` developer to the host gid and uid | 537-543 | Build: create the user with the host uid and gid |
| `usermod -d $HOME` | 544 | Build: the user's home is the host home path |
| `mkdir -p $HOME`, `chown` it | 548-551 | Build: home created owned by the user; a mounted home stays as it is |
| `~/.local/{state,share,bin}`, `chown_tree` | 552-555 | Build |
| `chown -R` of /usr/local/share/{bbin,m2,gitlibs,clojure-config,deps.clj} | 559-567 | Build: chown to uid:gid in place of the fixed 1000:1000 (283-287) |
| /etc/sudoers.d/developer | 570-571 | Build; inert under `strict` (no-new-privileges) |
| `link_claude_add_dir` (mkdir, ln, `chown_tree`) | 525-531, 573 | User, in a folder the image creates owned by the user |
| `rm -f` of the /tmp sentinels and /tmp/bbin* | 580, 587 | User |
| `touch /tmp/pre-start.done` | 700 | User |
| `touch` + `chown` /tmp/aishell.entrypoint-done | 722 | User |
| `exec gosu` | 725 | Removed: the process is already the user |

### What of 2766f4b gets deleted with it

- The root-cleaning helpers in the entrypoint: `as_root_clean`, `ROOT_PATH`, `mount_points`, `in_mount`, `chown_tree` (templates.clj:454-518).
- The bash and loader env refusals: `LD_*`, `BASH_ENV`, `ENV`, `SHELLOPTS`, `BASHOPTS`, `BASH_FUNC_*` in `refused-env-name?` (src/aishell/validation.clj:176-182). The `AISHELL_` reservation stays.
- The system-path destination refusal: `system-paths`, `clean-path`, `system-path-destination?` and its /usr/local/share exemption (validation.clj:103-134), `docker-arg-destinations` where nothing else reads it.
- Kept: the `-e` ordering of the entrypoint's inputs, the refused flags, the `AISHELL_*` reservation, and the writes the user makes as the user.

### Holes this ticket must close

Each is listed for users in docs/CONFIGURATION.md "What strict does not yet hold against". Read from Docker's and runc's code and the entrypoint text; none was observed, since the agent sandbox has no Docker.

1. A mount destination that reaches a system path through a symlink. Docker resolves a bind destination's symlinks inside the container root after shallower mounts are in place, and sorts mounts by depth, so the project mount is in place first. A Harness creates `<project>/l -> /usr/local/bin` in the read-write project mount and writes `mounts: ["<project>/payload:<project>/l/entrypoint.sh"]` in the Local config. The destination text is under the project, so the system-path refusal passes it, and the next start mounts the payload over the entrypoint, which runs as root. Any mount the Harness can write works the same way, a cache volume under /usr/local/share included (`-v <project>/payload:/usr/local/share/m2/l/gosu` after planting `l -> /usr/local/bin` in the volume; found by the cold skeptic of aix-01m997c2svhw). Related: aix-01m8ce7kxcxe judges mount sources by their resolved path.
2. The entrypoint's root writes in /tmp: `rm -f /tmp/bbin*` and the sentinels, `touch` and `chown` of /tmp/aishell.entrypoint-done (chown follows symlinks), and `touch /tmp/pre-start.done`. With `mounts: ["<project>/t:/tmp"]` that directory is Harness-writable and not sticky, so protected_symlinks does not apply, and root deletes host files named bbin* there.
3. `docker_args --use-api-socket` (Docker 28 and later) bind-mounts the Docker API socket and the user's registry credentials. It is not in `refused-docker-flags` (validation.clj:11-19; it sits only in `no-value-docker-flags`, :29). Closed by aix-01m99hae42gf (docker_args allow-list under `strict`), not by this design.
4. Variables the root entrypoint's bash reads at its own startup: `LOCPATH`, `GCONV_PATH`, `NLSPATH`, `MALLOC_*`, `GLIBC_TUNABLES`, `GLOBIGNORE`, `EXECIGNORE`. With no root process they reach only the user.
5. Root processes outside aishell's code that inherit the container environment, such as what VS Code's attach runs through `docker exec` before it switches to `remoteUser`. Not checked.
6. The `pi_packages` install container (src/aishell/pi.clj:55-90) runs `/tools/npm/bin/pi` as root from the Harness volume, which a Sandbox mounts read-write when `pi_packages` is set, and leaves `chmod -R a+rwX /tools`; the same container runs `chown -R` on the host `~/.pi` bind (pi.clj:73-74).
7. `usermod -u` changes the owner of every file of uid 1000 under `/home/developer`, and shadow's walk does not stop at a mount point; on a host whose uid is not 1000 a config mount there hands uid 1000's host files to the user.
8. Root's `chown -R` under /usr/local/share (templates.clj:559-567) reaches whatever is mounted there: since aix-01m997c2svhw every mount kind may sit at or under /usr/local/share, a host folder or another container's volume included (the user accepted this for 5.0.0, "agree", 2026-12-08T00:23Z).
9. A root process started later, such as one from `docker exec -u root` or VS Code, reads what is mounted under /usr/local/share: Debian perl's @INC lists /usr/local/share/perl/<version> before /usr/share/perl5. Not checked on the image.

### Host checks (need Docker)

From the report; each confirms a Docker claim the design rests on.

1. Capability sets under strict with --user: `docker run --rm --user 1000:1000 --cap-drop ALL --security-opt no-new-privileges debian grep Cap /proc/self/status`. Expect CapPrm, CapEff and CapBnd all zero.
2. The last `--user` wins: `docker run --rm --user 0:0 --user 1000:1000 debian id`. Expect uid=1000.
3. A new named volume takes the image folder's owner: after building a Foundation image for uid U, `docker run --rm --user U:G -v aixnew:/usr/local/share/m2 <foundation image> stat -c %u:%g /usr/local/share/m2; docker volume rm aixnew`. Expect U:G.
4. Mount-point parents Docker creates: `mkdir -p /tmp/aixh && docker run --rm --user 1000:1000 -v /tmp/aixh:/home/u/a/b debian stat -c '%u:%g %n' /home/u /home/u/a`. Records who owns the parents Docker makes, so the image creates the home first.
5. A read-only config dir nested in a read-write mount: `mkdir -p /tmp/aixp/.aishell && docker run --rm --user 1000:1000 -v /tmp/aixp:/p -v /tmp/aixp/.aishell:/p/.aishell:ro debian sh -c 'touch /p/x && ! touch /p/.aishell/y && ! mv /p/.aishell /p/z && echo ok'`. Expect ok.
6. `docker exec` defaults to the run's user: `docker run -d --name aixu --user 1000:1000 debian sleep 60 && docker exec aixu id; docker rm -f aixu`. Expect uid=1000.

### ADR

An ADR amending ADR 0006 is needed: it records that the Sandbox never runs as root, that `strict` keeps no capability, and that the Foundation image is built per uid, gid and home. Do not write it before refine; its text needs the user's approval there.

### Out of scope

- The read-only config dir under `strict` (aix-01m99hadkcgm) and the docker_args allow-list under `strict` (aix-01m99hae42gf).
- aix-01m8cfkea9ac (`extends: none` drops the global profile).

### Checking it

Container-side checks (no uid-0 process under `strict`, the six host checks above) need Docker on the host.

## Notes

**2026-12-07T23:59:25.712635288Z**

New detail from the aix-01m997c2svhw landing's cold skeptic (2026-12-07): besides the /tmp/aishell.entrypoint-done symlink, root_setup runs rm -f /tmp/aishell.entrypoint-done /tmp/pre-start.done /tmp/pre-start.failed and rm -f /tmp/bbin* as root, and as_root_clean touch /tmp/pre-start.done; with a config host folder mounted at /tmp (not refused), root deletes host files named bbin* there. Closing rule is the one this ticket needs: refuse /tmp as a mount destination, or skip root's /tmp steps when /tmp is a mount point (or drop root before them).

**2026-12-08T00:37:19.029051965Z**

Rewritten 2026-12-08 from design C to the no-root design, following the user's "agree" (2026-12-08T00:23Z) to option (A) of the second opinion on strict root. Items 1 and 6 widened and item 8 (root chown under /usr/local/share) and 9 (perl @INC, unchecked) added from the aix-01m997c2svhw landing's cold skeptic. Needs refine, with an ADR amending 0006 approved by the user there.
