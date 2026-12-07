---
id: aix-01m997c2svhw
title: Cache volumes under /usr/local/share are refused as system-path mounts
status: in_progress
type: bug
priority: 1
mode: afk
created: '2026-12-07T21:43:17.563766286Z'
updated: '2026-12-07T22:54:51.079370965Z'
tags:
- security
acceptance:
- title: The user's entries --volume=weave-m2:/usr/local/share/m2 and --volume=weave-gitlibs:/usr/local/share/gitlibs pass; a test with exactly these entries was red first
  done: false
- title: 'Destinations that only look like /usr/local/share stay refused after lexical normalization: /usr/local/share/../bin, /usr/local/sharefoo, /usr/local, /usr; /usr/local/share/ and //usr/local/share//m2 behave as /usr/local/share and /usr/local/share/m2'
  done: false
- title: Under /usr/local/share the exception applies only to docker_args named volumes (-v/--volume name:dest, --mount type=volume with a volume-name source and no volume-opt, read at dst, destination or target) and tmpfs (--tmpfs, --mount type=tmpfs)
  done: false
- title: CONFIGURATION.md, ARCHITECTURE.md, CHANGELOG.md [5.0.0] and CONTEXT.md (where it lists paths) describe the exception
  done: false
- title: 'Host folders stay refused at /usr/local/share: -v /etc:/usr/local/share/m2, a -v source of ~, . or a relative path, config mounts "/etc:/usr/local/share/m2", --mount type=bind, and --mount type=volume with volume-opt'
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

#### Open decision: a named volume's options come from wherever Docker created it (found at landing, 2026-12-07)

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
