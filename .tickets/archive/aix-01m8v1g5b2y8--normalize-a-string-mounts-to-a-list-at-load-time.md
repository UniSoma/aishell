---
id: aix-01m8v1g5b2y8
title: Normalize a string mounts to a list at load time
status: closed
type: bug
priority: 1
mode: afk
created: '2026-12-02T09:31:17.730125825Z'
updated: '2026-12-02T09:33:43.466649137Z'
closed: '2026-12-02T09:33:43.466649137Z'
tags:
- settled
- ready-for-agent
acceptance:
- title: A string mounts in the Global, Project or Local config loads as a one-entry list, and its launch mount args carry only that entry
  done: true
- title: A string mounts merges with another layer's mounts list as one entry
  done: true
- title: A string mounts naming docker.sock is a refused entry, as the same entry in a list is
  done: true
- title: A blank string mounts loads as no mounts
  done: true
- title: Tests cover each case above; bb pre-commit passes
  done: true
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

After the fix, a string `mounts` in the Global, Project or Local config loads as a one-entry list. `mounts: ~/scratch` mounts `~/scratch` alone, merges with another layer's list as one more entry, and `mounts: /var/run/docker.sock` is refused like the same entry in a list. A blank string loads as no mounts.

### Decisions

Settled by the user (2026-12-02), from the brief that filed this ticket: the title "Normalize a string mounts to a list at load time", and its report that `mounts: ~/scratch` "is split into single characters". Read as: the string is one entry, as a string `harness_args` value already is, never split on whitespace or characters.

- The normalization lives in `aishell.config`, a `normalize-mounts` beside `normalize-docker-args`, applied in `load-yaml-config`'s existing `cond->` with `pre_start` and `docker_args`. Every layer goes through `load-yaml-config`, so the Global, Project and Local configs all get it, and every later reader (`merge-configs`, `build-mount-args`, `refused-entries`, `check-dangerous-mounts`, the Playbook plan, `aishell check`) sees a vector. Depth: the branch sits in the module that owns config shape (seam placement passes); the helper is a sibling of the existing normalizers, none of which covers a one-entry list (reuse passes).
- A blank or whitespace-only string loads as nil, as `normalize-docker-args` does with a blank string. A list passes through as a vector.
- A value that is neither a string nor a list (a map, a number) is left as it is: out of this slice, which the title scopes to a string.
- No warning: `docker_args`, `pre_start` and `harness_args` normalize a string without one.
- No doc line becomes false: CONFIGURATION.md's `mounts` type stays "List of strings", which still holds. Documenting the string form is not part of this ticket.
- The other list keys (`ports`, `pi_packages`, `claude_shared_paths`, `playbooks`) pass a string through `merge-configs` the same way; they stay out of this slice, which the title scopes to `mounts`, and are reported as a ticket candidate.

Door sweep (the fix closes a second spelling of an input the refused-entries rule guards; it adds no rule):

- Rule: a `mounts` host source naming `docker.sock` is a refused entry.
- Doors: a `mounts` list or string in the Global, Project or Local config, merged or alone. Every reader takes `:mounts` from `load-config`'s result (`rg ":mounts" src`: playbook.clj, docker/run.clj, run.clj, check.clj), so normalizing at load covers each.
- What the fix reads from untrusted input: the parsed YAML value of `mounts`. Cost: one vector of one entry per layer.
- Trust: the parsed config value, as today. Boundary: YAML parse to config map, in `load-yaml-config`. Check lives: no new check; the existing refused-entries check sees the whole entry. Mechanism: load-time normalization makes a character-split `mounts` impossible for every reader, instead of each reader guarding a string.
- Variants: the same concat-over-a-string in `merge-configs` for the other list keys; left out by the scoping Decision above.

## Notes

**2026-12-02T09:33:43.466649137Z**

A string mounts in any config layer now loads as a one-entry list (normalize-mounts in load-yaml-config), so it no longer splits into characters that mount ~ and /, and a string naming docker.sock is refused. Blank string loads as no mounts.
