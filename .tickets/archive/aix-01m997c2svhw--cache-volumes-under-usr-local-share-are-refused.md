---
id: aix-01m997c2svhw
title: Cache volumes under /usr/local/share are refused as system-path mounts
status: closed
type: bug
priority: 1
mode: afk
created: '2026-12-07T21:43:17.563766286Z'
updated: '2026-12-08T00:37:10.147392170Z'
closed: '2026-12-08T00:36:24.927578561Z'
tags:
- security
- settled
acceptance:
- title: The user's entries --volume=weave-m2:/usr/local/share/m2, --volume=weave-gitlibs:/usr/local/share/gitlibs and --volume=weave-npm:$HOME/.npm pass; a test with exactly these entries was red first
  done: true
- title: 'The exemption applies to every mount kind: config mounts (host:dest and source-only), -v/--volume, --mount of type bind, volume and tmpfs, and --tmpfs'
  done: true
- title: No volume-opt, volume-driver or --volume-driver refusal and no start-time volume inspect is added
  done: true
- title: docs/CONFIGURATION.md has a section "What strict does not yet hold against", linked from security_profile; the mounts and docker_args sections, ARCHITECTURE.md and CONTEXT.md, where they list the system paths, state the /usr/local/share exemption
  done: true
- title: 'CHANGELOG.md [5.0.0]: the aix-01m98dm4zkj4 entry says what was closed, makes no claim that config can no longer get root under strict, points to the new section, and names the /usr/local/share exemption'
  done: true
- title: 'Destinations that only look like /usr/local/share stay refused after lexical normalization: /usr/local/share/../bin, /usr/local/sharefoo, /usr/local, /usr; /usr/local/share/ and //usr/local/share//m2 behave as /usr/local/share and /usr/local/share/m2'
  done: true
links:
- aix-01m98dm4zkj4
- aix-01m98zg4qs1f
- aix-01m99hadkcgm
- aix-01m99hae42gf
- aix-01m8cfkea9ac
external_refs:
- git:51ddbefa16db5e5b3308c6eae3d150b6ef23f7b3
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

Settled by the user ("agree", user, 2026-12-08T00:23Z), option (A) of the second opinion on strict root (Iris wiki, mandates/2026-12-08-second-opinion-root-chown-report.md). This supersedes the (a) and (a2) decisions and both open decisions recorded earlier on this ticket:

- A destination at or under /usr/local/share is not a system path, for every mount kind: config `mounts` (host:dest and source-only entries), docker_args `-v`/`--volume`, `--mount` of type bind, volume or tmpfs, and `--tmpfs`. The rest of /usr and the other system paths stay refused.
- The exemption is lexical: it reuses the normalization `system-path-destination?` already does (`clean-path`), so /usr/local/share/../bin and /usr/local/sharefoo stay refused, and a trailing slash or a doubled slash changes nothing.
- The check stays in `aishell.validation`, inside `system-path-destination?`, so every door that calls it gets the exemption.
- No `volume-opt`, `volume-driver` or `--volume-driver` refusal and no start-time `docker volume inspect`: wip/land/land-aix-01m997c2svhw.patch is not landed (its lexical tests may be reused).
- Accepted gap, by the user's decision: a host folder or a volume mounted at or under /usr/local/share gets root's `chown -R` in `root_setup` (src/aishell/docker/templates.clj:559-567) under every Security profile, `strict` included (CAP_CHOWN is kept, src/aishell/docker/run.clj:263-266). Equal reach exists today through aix-01m98zg4qs1f items 1 and 7. The landing says so in docs/CONFIGURATION.md, in a new section "What strict does not yet hold against", linked from security_profile, and the CHANGELOG [5.0.0] entry of aix-01m98dm4zkj4 stops claiming that config can no longer get root under `strict`.
- No further deny-list rounds: a gap a review or skeptic finds goes into that docs section and into the no-root redesign ticket (aix-01m98zg4qs1f), not into this ticket's code.

Door sweep:
- Rule: a mount destination of /, or at or under /etc, /usr, /bin, /sbin, /lib, /lib32, /lib64 or /libx32, is refused, except at or under /usr/local/share.
- Doors: config `mounts` (host:dest and source-only entries); docker_args `-v`/`--volume` in every spelling `docker-arg-items` reads; `--mount` (dst, destination, target); `--tmpfs`; `aishell check`, which reads the same `refused-entries`. All go through `system-path-destination?`.
- What the fix reads from untrusted input: the destination text, as before.
- Cost: one more prefix comparison per destination.
- 1. Trusted: Docker's lexical cleaning of a destination. 2. Boundary: a config file the Harness can write, to docker run's arguments, to the entrypoint's root steps. 3. `aishell.validation/system-path-destination?`. 4. A check, not a mechanism; the mechanism is a Sandbox that never runs as root (aix-01m98zg4qs1f).

Class sweep:
- Class: every root write the entrypoint and aishell's root containers make at a container path a mount can sit at.
- Searches: `rg -n "chown|chmod|rm -f|> /etc|touch" src/aishell/docker/templates.clj` over `root_setup` and the sentinels; `rg -n "usermod|mkdir|ln -s|> /tmp" src/aishell/docker/templates.clj`; `rg -n "chown|chmod" src/aishell/pi.clj` (added at landing after the cold skeptic).
- Siblings: the five `chown -R` targets under /usr/local/share: out, accepted gap above. /etc/sudoers.d: out, /etc stays refused as text; a symlinked destination still reaches it (aix-01m98zg4qs1f item 1). Root's `mkdir -p` and `ln -sfn` under ~: out, `in_mount` skips mount points by text (aix-01m98zg4qs1f item 1). `usermod -u` under /home/developer, which crosses mount points: out, aix-01m98zg4qs1f item 7. /tmp writes, the redirects to /tmp/pre-start.log and /tmp/pre-start.failed and the sentinel chown: out, aix-01m98zg4qs1f item 2. The `pi_packages` install container's `chmod -R a+rwX /tools` and `chown -R` of the host ~/.pi (src/aishell/pi.clj:73-74): out, aix-01m98zg4qs1f item 6.

### Superseded

The (a) decision (named volumes and tmpfs only under /usr/local/share, 2026-12-07T22:45Z), the (a2) decision (refuse volume-opt and volume-driver, inspect volumes at start, 2026-12-07T23:48Z) and the open decision on root's chown of any existing plain local volume are replaced by the decision above. Their full text is in git history (commits b333236 to 4bac3dc).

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

**2026-12-08T00:25:13.438369823Z**

Decision recorded 2026-12-08, the user's word "agree" (user, 2026-12-08T00:23Z) to option (A) of the second opinion on strict root: allow /usr/local/share for every mount kind, lexically; add "What strict does not yet hold against" to CONFIGURATION.md; reword the CHANGELOG [5.0.0] headline. Supersedes the (a) and (a2) decisions and the open decision on root's chown of existing volumes; criteria rewritten to the lexical exemption. wip/land/land-aix-01m997c2svhw.patch is not landed. Tagged settled.

**2026-12-08T00:36:24.927578561Z**

Destinations at or under /usr/local/share are no longer system paths, for every mount kind (lexical exemption in validation/system-path-destination?); the user's cache volumes start. docs/CONFIGURATION.md gains "What strict does not yet hold against", linked from security_profile; the CHANGELOG [5.0.0] entry of aix-01m98dm4zkj4 says what it closed and points there.
