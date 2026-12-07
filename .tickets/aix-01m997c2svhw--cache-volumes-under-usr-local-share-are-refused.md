---
id: aix-01m997c2svhw
title: Cache volumes under /usr/local/share are refused as system-path mounts
status: in_progress
type: bug
priority: 1
mode: afk
created: '2026-12-07T21:43:17.563766286Z'
updated: '2026-12-07T23:59:25.487108085Z'
tags:
- security
acceptance:
- title: The user's entries --volume=weave-m2:/usr/local/share/m2 and --volume=weave-gitlibs:/usr/local/share/gitlibs pass; a test with exactly these entries was red first
  done: false
- title: 'Destinations that only look like /usr/local/share stay refused after lexical normalization: /usr/local/share/../bin, /usr/local/sharefoo, /usr/local, /usr; /usr/local/share/ and //usr/local/share//m2 behave as /usr/local/share and /usr/local/share/m2'
  done: false
- title: Under /usr/local/share the exception applies only to docker_args named volumes (-v/--volume name:dest, --mount type=volume with a volume-name source and no volume-opt, read at dst, destination or target) and tmpfs (--tmpfs, --mount type=tmpfs)
  done: false
- title: CONFIGURATION.md, ARCHITECTURE.md, CHANGELOG.md [5.0.0] and CONTEXT.md (where it lists paths) describe the exception, the volume-opt/volume-driver refusals and the start-time volume check
  done: false
- title: 'Host folders stay refused at /usr/local/share: -v /etc:/usr/local/share/m2, a -v source of ~, . or a relative path, config mounts "/etc:/usr/local/share/m2", --mount type=bind, and --mount type=volume with volume-opt'
  done: false
- title: Every docker_args --mount with a volume-opt or volume-driver field, and --volume-driver in every spelling, is a Refused entry wherever it mounts
  done: false
- title: At start, each named volume a docker_args -v/--volume or --mount puts at or under /usr/local/share is inspected on the host; a driver other than local or any driver option stops the start with an error naming the volume and why; a missing volume passes; tests stub the docker call
  done: false
links:
- aix-01m98dm4zkj4
---

## Description

Since aix-01m98dm4zkj4 (2766f4b), a mount destination at or under /etc, /usr, /bin, /sbin, /lib, /lib32, /lib64 or /libx32 is refused (src/aishell/validation.clj:103-125, `system-paths` and `system-path-destination?`). That refuses ordinary cache volumes under /usr/local/share, where the Foundation image keeps its own caches (src/aishell/docker/templates.clj:241-287: bbin, deps.clj, gitlibs, clojure-config, m2).

### What fails today (aishell@bdd96a4)

A project config with

    docker_args:
      - "--volume=weave-m2:/usr/local/share/m2"
      - "--volume=weave-gitlibs:/usr/local/share/gitlibs"
      - "--volume=weave-npm:$HOME/.npm"

stops with "Refusing to start: these entries weaken the Sandbox's isolation or reach what its entrypoint does as root:" and names the first two entries.

### Decisions

Proposed by Iris and approved by the user ("go ahead with the fix", user, 2026-12-07T21:41Z):
- Destinations at or under /usr/local/share are allowed; the rest of /usr and the other system paths stay refused.
- Rejected: replacing the list with a list of executable folders only.
- The exception reuses the lexical normalization `system-path-destination?` already does (`clean-path`), so /usr/local/share/../bin and /usr/local/sharefoo stay refused, and a trailing slash changes nothing.
- It applies everywhere the check applies: config mounts, and docker_args -v/--volume, --mount and --tmpfs.

#### Settled: root's chown under /usr/local/share admits only Docker-managed mounts there

Settled by the user ("a", user, 2026-12-07T22:45Z): option (a) below.
- Under /usr/local/share, only Docker-managed storage is allowed: a docker_args `-v`/`--volume` whose source is a volume name, `--mount` of type volume (Docker's default when no type is given) with a volume-name source and no `volume-opt` field, and `--tmpfs` or `--mount type=tmpfs`.
- A `-v` source counts as a volume name the way Docker's local driver reads it: it matches `[A-Za-z0-9][A-Za-z0-9_.-]+`. Anything else, an absolute path, `~`, `.`, `./x` or a relative path with a slash, counts as a host path (bind) and stays refused there.
- Host-folder (bind) mounts stay refused under /usr/local/share, config `mounts` entries included (always host paths). The rest of /usr and the other system paths stay refused for every kind of mount.
- An anonymous volume (`-v /usr/local/share/m2`, `--mount type=volume,dst=...` with no source) stays refused: the decision admits named volumes.
- The entrypoint's chown loop is unchanged; the Foundation image does not rebuild.
- Rejected: (b) the chown skips mount points; (c) allow every mount there.
- This narrows the earlier decision "It applies everywhere the check applies: config mounts, and docker_args -v/--volume, --mount and --tmpfs" to the docker_args doors above.

#### Why (found at landing, 2026-12-07)

The approval rests on Iris's reading that nothing under /usr/local/share runs as root. That part holds: the entrypoint's root steps run through `as_root_clean` with ROOT_PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin, and BABASHKA_BBIN_BIN_DIR (/usr/local/share/bbin/bin) is only on the Sandbox user's PATH.

But root also writes there. `root_setup` runs, as root, under every Security profile:

    for dir in /usr/local/share/bbin /usr/local/share/m2 /usr/local/share/gitlibs \
               /usr/local/share/clojure-config /usr/local/share/deps.clj; do
        if [ -d "$dir" ]; then chown -R "$USER_ID:$GROUP_ID" "$dir"; fi
    done

`strict` keeps CAP_CHOWN (run.clj:263-266, `strict-capabilities`). With the exception as approved, `mounts: ["/etc:/usr/local/share/m2"]` (or a bind mount at /usr/local/share holding an m2 folder, or `-v /etc:/usr/local/share/gitlibs`, or `--mount type=volume,volume-opt=type=none,volume-opt=o=bind,volume-opt=device=/etc,dst=/usr/local/share/m2`) makes root in the container hand the host folder's files to the host user at the next start: host root from a config file. A Harness under `strict` can write the project or Local config inside the project mount, so this is the escalation aix-01m98dm4zkj4 closed, reopened on the host side. aix-01m98dm4zkj4 decided that root writes stay out of mounts; this chown predates that and was safe only because /usr was refused.

Options:
- (a) Allow /usr/local/share destinations only for named volumes and tmpfs: a -v/--volume value whose source is a volume name (not a path starting with /, ., or ~), --mount type=volume with no volume-opt field, and --tmpfs. Config `mounts` entries (always host paths) and bind sources under /usr/local/share stay refused. The user's two entries pass; the chown keeps working on their volumes for any host uid.
- (b) Allow every destination under /usr/local/share and make the entrypoint's chown skip mount points (the `chown_tree`/`in_mount` rule used under ~). A named volume there is then never chowned, so its files keep the image's uid 1000 and are not writable when the host uid is not 1000.
- (c) Land as approved and accept the host-side chown (not recommended: it gives up what strict promises).

Recommended: (a). It admits the user's config and every Docker-managed cache volume, keeps root writes out of host folders, and changes no entrypoint code, so the Foundation image does not rebuild. Cost: a second check that reads the mount source, and volume-opt must be read as a bind.

Door sweep:
- Rule: a mount destination of /, or at or under /etc, /usr, /bin, /sbin, /lib, /lib32, /lib64 or /libx32, is refused, except that a docker_args named volume or tmpfs may sit at or under /usr/local/share.
- Doors: config `mounts` (host:dest and source-only entries); docker_args `-v`/`--volume` in every spelling `docker-arg-items` reads (two tokens, `=`, `-vX`, a short group such as `-itv`); `--mount` (dst, destination, target, type, source, src, volume-opt); `--tmpfs`; `aishell check`, which reads the same `refused-entries`. `--volumes-from` stays a refused flag.
- What the fix reads from untrusted input: the `-v` source part, and the `--mount` type, source and volume-opt fields.
- Cost: one pass over the tokens, as before.
- 1. Trusted: Docker's own reading of the value; a named volume or tmpfs holds no host folder. 2. Boundary: a config file the Harness can write, to docker run's arguments, to the entrypoint's root steps. 3. The check lives in `aishell.validation`, beside `system-path-destination?`. 4. A check, not a mechanism: the mechanism, the chown skipping mount points, is option (b), rejected.

Class sweep:
- Class: every root write the entrypoint makes at a container path a config `mounts` or docker_args mount can sit at.
- Searches: `rg -n "/usr/local/share" src/aishell/docker/templates.clj` (241-294 build time, 559-563 root chown, 620, 666, 776 user side); `rg -n "chown|chmod|> /etc|ln -s" src/aishell/docker/templates.clj` over `root_setup`.
- Mechanism: the refusal admits only Docker-managed storage at /usr/local/share.
- Siblings: the five chown -R targets (bbin, m2, gitlibs, clojure-config, deps.clj): in, a host folder can no longer sit there. /etc/sudoers.d/developer and other /etc writes: out, /etc stays refused. Writes under ~: out, the `in_mount` rule from aix-01m98dm4zkj4 skips mount points. User-side lines 620, 666, 776: out, not root.

#### Settled: a named volume's options come from wherever Docker created it (found at landing, 2026-12-07)

Settled by the user ("(a2)", user, 2026-12-07T23:48Z): option (a2) below.
- A docker_args `--mount` with a `volume-opt` or `volume-driver` field (key read in any case) and the `--volume-driver` flag are Refused entries wherever they mount, under every Security profile; `--unsafe-docker-args` lets them through with a warning, as it does every Refused entry.
- At start, aishell runs `docker volume inspect` on the host for each named volume a docker_args `-v`/`--volume` or `--mount` of type volume puts at or under /usr/local/share, and refuses one that is not a plain local volume: a driver other than `local`, or any driver option (the local driver's options are `type`, `o` and `device`). The error names the volume and why. A volume that does not exist yet passes: this start creates it plain local, since config can no longer pass options. A Harness has no Docker socket, so it cannot change a volume between the check and the start.
- Assumed: the inspect call lives in `aishell.docker.volume` (`inspect-volume`); the volume names, the reading of an inspect result and the check itself live in `aishell.validation` (`check-cache-volumes!`, which takes the inspect function); `build-docker-args-internal` runs it right after the Refused-entry check, so the shell, Harness launches, `exec` and the VSCode Sandbox all get it, before anything writes to the host. An inspect that fails for a reason other than a missing volume stops the start, `--unsafe-docker-args` or not. `--unsafe-docker-args` lets a refused volume through with a warning. `aishell check` reads config only and does not run the inspect.

#### Open decision: root's chown reaches any existing plain local volume (found at landing, 2026-12-07)

The cold skeptic found that the rule admits every existing plain local volume at /usr/local/share, and root's `chown -R` in `root_setup` (CAP_CHOWN is kept under `strict`) then hands the whole volume to the Sandbox user. Docker-managed data that is not a cache gets handed over too. Input: a project's compose file has a volume `myproj_pgdata` (Postgres data, uid 999, mode 0700). Under `strict` the Harness writes `docker_args: ["-v", "myproj_pgdata:/usr/local/share/m2"]` into the project config; the entry passes `refused-entries`, `docker volume inspect` shows `{"Driver":"local","Options":null}`, so the start passes, and root chowns the database to the host user. Before /usr/local/share was opened, the Harness could mount such a volume elsewhere but not read its 0700 files. The (a) and (a2) decisions admitted named volumes to keep root writes out of host folders; this case, another container's Docker-managed data, was not in view.

Options:
- (L) aishell creates each missing cache volume itself before `docker run`, with a label such as `aishell.cache=true`, and refuses an existing volume under /usr/local/share without that label. Closes the class for Docker-managed data and the check-to-start gap for a missing volume. Cost: existing cache volumes, such as the user's `weave-m2` and `weave-gitlibs`, must be removed once (`docker volume rm`) and refill on use; the error says so.
- (e) The entrypoint's chown changes only files the image's build user owns (`chown -R --from=<build uid>:<build gid>`). Another container's files under other uids stay as they are. Cost: entrypoint change, Foundation image rebuild; files of the build uid in a foreign volume are still handed over.
- (b) Revisit the rejected (b): the chown skips mount points (image rebuild; named volumes stay uid 1000, not writable for other host uids).
- (c) Land as is and accept that a Harness under `strict` can get any existing plain local volume it can name handed to the host user.

Recommended: (L). It keeps the entrypoint and image unchanged, keeps the user's entries working after one `docker volume rm`, and makes "root's chown under /usr/local/share touches only storage aishell made for a cache" true.
- Rejected: (a1), (b) the chown skips mount points, (c) land as is.

The check reads `volume-opt` only on the mount that sits under /usr/local/share. Docker creates a named volume once, with the options of the first mount or `docker volume create` that names it, and every later mount of that name gets the same volume. So this config passes the check and puts host /etc at /usr/local/share/m2, where root's `chown -R` hands it to the host user:

    docker_args: ["--mount", "type=volume,src=evil,volume-opt=type=none,volume-opt=o=bind,volume-opt=device=/etc,dst=/tmp/evil",
                  "--mount", "type=volume,src=evil,dst=/usr/local/share/m2"]

The first mount may also come from an earlier start, or from a volume the user created on the host. `--volume-driver X` and `--mount ...,volume-driver=X` pass too; a driver plugin can back a volume with a host folder. Host check (needs Docker): `mkdir -p /tmp/aixh && docker run --rm --mount type=volume,src=aixprobe,volume-opt=type=none,volume-opt=o=bind,volume-opt=device=/tmp/aixh,dst=/tmp/evil --mount type=volume,src=aixprobe,dst=/usr/local/share/m2 debian grep usr/local/share/m2 /proc/self/mountinfo; docker volume rm aixprobe`.

Options:
- (a1) Also refuse `volume-opt` and `volume-driver` on every `--mount`, and the `--volume-driver` flag, wherever they mount. Closes volumes a config creates from now on; a volume created earlier with bind options, by the user or by an older start, still passes.
- (a2) (a1), plus: at start, aishell runs `docker volume inspect` on the host for each named volume a docker_args mount puts under /usr/local/share, and refuses one whose driver is not `local` or whose options set `device`, `o` or `type`. Host-side, no image rebuild; one Docker call per such volume; a volume that does not exist yet is created plain.
- (b) Revisit the rejected option (b): the entrypoint's chown skips mount points (Foundation image rebuild; named volumes stay uid 1000).
- (c) Land as is and accept the residual.

Recommended: (a2). It keeps the user's entries passing and the rule "a host folder never sits under /usr/local/share" true for volumes that already exist, without an image rebuild.

Kept work: wip/land/land-aix-01m997c2svhw.patch (code, tests and docs for option (a) as settled above; all focused tests and clj-kondo pass on it).


## Notes

**2026-12-07T21:43:25.250518881Z**

Land refused before knot start (2026-12-07): the open decision above is yours-tier (security, reaches the strict promise) and the approval did not foresee the root chown -R under /usr/local/share. Acceptance criterion 3 holds as written only under option (b) or (c); under (a) it narrows to docker_args named volumes and tmpfs, and config mounts at /usr/local/share stay refused. After the user picks, add the settled tag and land.

**2026-12-07T22:47:42.853502565Z**

Decision settled by the user, 2026-12-07T22:45Z, in the user's words: "a". Option (a): under /usr/local/share only docker_args named volumes and tmpfs; bind mounts there, config mounts entries included, stay refused; the rest of /usr and the other system paths stay refused for everything; entrypoint chown unchanged, no image rebuild. Rejected (b) and (c). Acceptance criterion 3 narrowed to the docker_args named-volume and tmpfs doors, as the earlier note said; criterion 5 added for the bind cases. Tagged settled.

**2026-12-07T22:54:51.079370965Z**

Set aside at step 5 (fix what came back), 2026-12-07: the cold skeptic found that a named volume created with volume-opt by another mount, an earlier start or the host passes the check at /usr/local/share (see the open decision under Decisions); a security finding against lines the diff adds blocks the close. Kept work: wip/land/land-aix-01m997c2svhw.patch, which git apply --check accepts at da6eeb7. Resume from step 5 once the decision is settled. Also found, outside this ticket: (1) a symlink in the project used as a mount destination gets past the lexical system-path check; (2) root's touch/chown of /tmp/aishell.entrypoint-done follows a symlink when a host folder is mounted at /tmp; (3) a .git file the Harness writes can make aishell mount another host repo's git dir read-write.

**2026-12-07T23:50:28.442101336Z**

Decision settled by the user, 2026-12-07T23:48Z, in the user's words: "(a2)". Option (a2): refuse volume-opt, volume-driver and --volume-driver in config wherever they appear; at start, docker volume inspect each named volume headed under /usr/local/share and refuse one that is not a plain local volume (driver not local, or any option). A missing volume passes. Rejected (a1), (b), (c). Criteria 6 and 7 added, 4 widened. Tagged settled. Resuming the set-aside landing from step 5 with wip/land/land-aix-01m997c2svhw.patch, widened to the (a2) code.

**2026-12-07T23:59:25.487108085Z**

Set aside at step 5 (fix what came back), 2026-12-07: the cold skeptic found that root's chown -R under /usr/local/share hands any existing plain local volume (another container's data, e.g. a Postgres volume) to the Sandbox user; a security finding against lines the diff adds blocks the close, and the (a2) decision did not foresee it. Open decision recorded under Decisions; settled tag removed. Kept work: wip/land/land-aix-01m997c2svhw.patch (patch from the earlier (a) set-aside plus the (a2) code: volume-opt/volume-driver/--volume-driver refused, start-time docker volume inspect via validation/check-cache-volumes! and volume/inspect-volume, docs; review and depth fixes applied; focused tests validation, docker.run, docker.volume, config, check and clj-kondo pass on it). git apply --check accepts it at f9eacd1. Resume from step 5 once the decision is settled. Context-review draft for a Cache volume glossary entry: wip/land/land-aix-01m997c2svhw-CONTEXT.md.draft (needs the user). Other open items: docs/DEVELOPMENT.md:106 module line for docker/volume.clj does not name inspect-volume.
