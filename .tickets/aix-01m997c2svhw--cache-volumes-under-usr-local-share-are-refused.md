---
id: aix-01m997c2svhw
title: Cache volumes under /usr/local/share are refused as system-path mounts
status: open
type: bug
priority: 1
mode: afk
created: '2026-12-07T21:43:17.563766286Z'
updated: '2026-12-07T21:43:25.250518881Z'
tags:
- security
acceptance:
- title: The user's entries --volume=weave-m2:/usr/local/share/m2 and --volume=weave-gitlibs:/usr/local/share/gitlibs pass; a test with exactly these entries was red first
  done: false
- title: 'Destinations that only look like /usr/local/share stay refused after lexical normalization: /usr/local/share/../bin, /usr/local/sharefoo, /usr/local, /usr; /usr/local/share/ and //usr/local/share//m2 behave as /usr/local/share and /usr/local/share/m2'
  done: false
- title: The exception applies alike in config mounts and docker_args -v/--volume, --mount (dst, destination, target) and --tmpfs
  done: false
- title: CONFIGURATION.md, ARCHITECTURE.md, CHANGELOG.md [5.0.0] and CONTEXT.md (where it lists paths) describe the exception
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

### Open decision: the entrypoint's root chown under /usr/local/share (found at landing, 2026-12-07)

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

Class sweep: to be written when the decision is settled; the siblings are the five chown targets above and any other root write the entrypoint makes under /usr/local/share (searched: `rg -n "/usr/local/share" src/aishell/docker/templates.clj`, hits 241-294 build-time, 559-563 root chown, 620 and 666 and 776 user-side).

## Notes

**2026-12-07T21:43:25.250518881Z**

Land refused before knot start (2026-12-07): the open decision above is yours-tier (security, reaches the strict promise) and the approval did not foresee the root chown -R under /usr/local/share. Acceptance criterion 3 holds as written only under option (b) or (c); under (a) it narrows to docker_args named volumes and tmpfs, and config mounts at /usr/local/share stay refused. After the user picks, add the settled tag and land.
