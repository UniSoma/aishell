---
id: aix-01m99hadkcgm
title: Under strict, mount the active config dir read-only over the project mount
status: open
type: task
priority: 1
mode: hitl
created: '2026-12-08T00:37:08.844030167Z'
updated: '2026-12-08T00:37:09.830422389Z'
tags:
- security
links:
- aix-01m98zg4qs1f
- aix-01m99hae42gf
- aix-01m997c2svhw
- aix-01m8cfkea9ac
- aix-01m98z2ksptz
---

## Description

Under the `strict` Security profile, a Harness can edit the project config, the Local config and the Project extension Dockerfile, because the active project config dir (`.aishell/` or `.sandbox/`, src/aishell/util.clj:184-210, `resolve-project-config-dir`) sits inside the read-write project mount. aishell reads all three at the next start. This is how a Harness drops `strict` (`extends: none`, src/aishell/config.clj:609-616), adds host mounts (only docker.sock sources are refused, src/aishell/validation.clj, `refused-entries`) and rewrites the Dockerfile (aix-01m98z2ksptz). Source: the second opinion on strict root (Iris wiki, mandates/2026-12-08-second-opinion-root-chown-report.md), option (A), chosen by the user ("agree", user, 2026-12-08T00:23Z).

### Proposal (to settle at refine)

- Under `strict`, every Sandbox start mounts the active config dir read-only over the project mount, at the same container path: `-v <project>/<dir>:<container project>/<dir>:ro`.
- When the dir does not exist on the host, aishell creates it first, owned by the user, so Docker does not create it as root and the Harness cannot create it inside the Sandbox.
- Absorbs aix-01m98z2ksptz: the Project extension Dockerfile sits in that dir, so a Harness can no longer rewrite it from inside a Sandbox under `strict`.

### Questions for refine

- The other name: with `.aishell/` active, a Harness that creates `.sandbox/` makes both present, and `resolve-project-config-dir` refuses to start (a stop, not an escalation). With `.sandbox/` active and no `.aishell/`, the same holds. Confirm a stop is the wanted outcome, or mount both names.
- Whether `default` gets the read-only mount too, or only `strict`.
- A config `mounts` entry of `~/.aishell` is not refused (only docker.sock sources are), so a Harness could rewrite the global config through it. Decide whether this ticket refuses that mount under `strict` or leaves it to the no-root design.
- The project's `.git` (aix-01m8s420hahn) is out of scope unless refine folds it in.

### Host check (needs Docker)

`mkdir -p /tmp/aixp/.aishell && docker run --rm --user 1000:1000 -v /tmp/aixp:/p -v /tmp/aixp/.aishell:/p/.aishell:ro debian sh -c 'touch /p/x && ! touch /p/.aishell/y && ! mv /p/.aishell /p/z && echo ok'`: expect ok (the read-only dir cannot be written, renamed or replaced from inside).

Related: aix-01m98zg4qs1f (no-root redesign), aix-01m8cfkea9ac (`extends: none` drops the global profile).
