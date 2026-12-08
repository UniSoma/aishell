---
id: aix-01m99hae42gf
title: Under strict, docker_args is an allow-list
status: open
type: task
priority: 2
mode: hitl
created: '2026-12-08T00:37:09.378553102Z'
updated: '2026-12-08T00:37:09.901923578Z'
tags:
- security
links:
- aix-01m98zg4qs1f
- aix-01m99hadkcgm
- aix-01m997c2svhw
- aix-01m8cfkea9ac
- aix-01m98z2m2wdx
---

## Description

`docker_args` is checked against a deny-list (src/aishell/validation.clj:11-19, `refused-docker-flags`), and each review finds a flag it misses: `--use-api-socket` mounts the Docker API socket and is only in `no-value-docker-flags` (validation.clj:29; aix-01m98zg4qs1f item 3), `--gpus` exposes host devices (aix-01m98z2m2wdx). Docker adds flags with each release, so a deny-list cannot hold under `strict`. Source: the second opinion on strict root (Iris wiki, mandates/2026-12-08-second-opinion-root-chown-report.md), option (A), chosen by the user ("agree", user, 2026-12-08T00:23Z).

### Proposal (to settle at refine)

- Under `strict`, a `docker_args` entry must be on an allow-list of flags aishell names, such as `--hostname`, `--add-host`, `--dns`, `--tmpfs`, `-e`, `-v`/`--volume`, `--mount`, `--memory-swap`, `--pids-limit`, `--label`, `--shm-size`, `--ulimit`; any other flag is a Refused entry. `--unsafe-docker-args` still lets it through with a warning.
- Under `default`, the deny-list stays as it is.
- Absorbs `--use-api-socket` (aix-01m98zg4qs1f item 3) and aix-01m98z2m2wdx (`--gpus`): neither is on the allow-list.

### Questions for refine

- The exact list, read from the docs' common use cases (docs/CONFIGURATION.md, docker_args, "Common use cases") and the flags users carry today.
- Whether `-v`/`--mount` on the list keep their source and destination checks, or move under the no-root design (aix-01m98zg4qs1f).
- Whether `aishell check` names the profile when it reports an entry the allow-list refuses.
