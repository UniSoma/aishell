---
id: aix-01m8v1g5b2y8
title: Normalize a string mounts to a list at load time
status: open
type: bug
priority: 1
mode: afk
created: '2026-12-02T09:31:17.730125825Z'
updated: '2026-12-02T09:31:17.730125825Z'
tags:
- needs-triage
---

## Description

A `mounts` written as a single string, such as `mounts: ~/scratch`, is treated as a list of its characters. A launch then mounts the home folder (`~`) and `/` read-write, warns that `s`, `c`, `r`, ... do not exist, and the refused-entries check never sees the whole entry, so `mounts: /var/run/docker.sock` starts without being refused.

### Reproduction

Project config `.aishell/config.yaml` holding `mounts: ~/scratch`, no Global config, loaded with `aishell.config/load-config` (bb on HEAD 0174906):

- `(:mounts config)` is the string `"~/scratch"`; `load-yaml-config` normalizes `docker_args` and `pre_start` but passes `mounts` through.
- Merged with any other layer, `merge-configs` gives `[\~ \/ \s \c \r \a \t \c \h]`: its list branch runs `(vec (concat ...))` over the string.
- `aishell.docker.run/build-mount-args` maps over the string either way and returns `("-v" "/home/<user>:/home/<user>" "-v" "/:/")`, with a "Mount source does not exist" warning per other character.
- With `mounts: /var/run/docker.sock`, `aishell.docker.run/refused-entries` returns `[]`; the same entry as a one-item list returns `[{:key "mounts" :entry "/var/run/docker.sock"}]`.

Code path: `aishell.config/load-yaml-config` -> `merge-configs` (list-keys branch) -> `aishell.docker.run/build-mount-args` and `refused-entries` -> `aishell.validation/refused-entries`. `aishell.validation/check-dangerous-mounts` iterates the same string.

The other list keys (`ports`, `pi_packages`, `claude_shared_paths`, `playbooks`) go through the same `merge-configs` branch; this ticket covers `mounts` only.
