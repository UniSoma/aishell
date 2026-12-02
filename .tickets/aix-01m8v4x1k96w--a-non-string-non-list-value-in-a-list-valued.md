---
id: aix-01m8v4x1k96w
title: A non-string, non-list value in a list-valued config key crashes the merge
status: open
type: bug
priority: 1
mode: afk
created: '2026-12-02T10:30:45.609668422Z'
updated: '2026-12-02T10:30:45.609668422Z'
---

## Description

A value that is neither a string nor a list in a list-valued config key crashes `load-config` as soon as two layers merge, and a Local config always merges (over `{}` when nothing else applies). `merge-configs` runs `(vec (concat ...))` over the value, and `normalize-list` (aix-01m8v3xbc2m9) passes anything other than a string or list through unchanged. Typical triggers: `ports: 8080`, or unquoted `ports: 22:22`, which YAML 1.1 reads as the sexagesimal integer 1342.

### Repro

Each key in the `normalize-list` set (plus `harness_args.<harness>` and `docker_args` for contrast) was given a number (`8080`), `22:22`, a float (`1.5`), a boolean (`true`), a map (`{a: b}`) and a nested list (`[[a, b]]`) in the Global, Project and Local config in turn, alone and with another layer holding a list, and loaded with `aishell.config/load-config` (bb on HEAD 218375f, scratch `sweep.clj`).

| Key | number / 1342 / float / boolean | map | nested list |
|-----|------|-----|-----|
| `mounts`, `ports`, `claude_shared_paths`, `playbooks` | Global or Project alone: loads as the scalar (`8080`, `1342`); a reader then crashes, e.g. `build-port-args` "Don't know how to create ISeq from: java.lang.Long". Local alone, or any merge: `load-config` throws IllegalArgumentException "Don't know how to create ISeq from: java.lang.Integer" (Boolean, Double) | alone: the map; merged: its map entries become list entries (`[[:a "b"] "/x"]`), `build-port-args` then exits "Invalid port mapping: [:a \"b\"]" | passes through as an entry (`[("a" "b") "/x"]`); `claude_shared_paths` warns "Invalid ... entry" |
| `pi_packages` (Global) | warns "must be a list of strings"; alone loads as the scalar; with a Project or Local config, throws as above | warns, then merges map entries | warns "Invalid pi_packages entry" |
| `env` | same as `mounts` | a map is a valid env form | merged through `normalize-env-to-map` to `{:clojure.lang.LazySeq@... nil}` |
| `detection.allowlist` | every layer, alone or merged: exits "Invalid YAML in <path>: Don't know how to create ISeq from ..." (the merge runs inside load-yaml-config's catch) | warns "Invalid allowlist entry", merges map entries | warns "Invalid allowlist entry" |
| `harness_args.<harness>` | silently dropped: `normalize-harness-arg` returns [] | silently dropped | passes through |
| `docker_args` | silently dropped: `normalize-docker-args` returns nil | silently dropped | passes through |

The playbooks, claude_shared_paths and pi_packages validators warn "must be a list" for a scalar or map, but the crash follows the warning. No other key warns.

Settled earlier by the user (aix-01m8v3xbc2m9): a string is one entry in every list-valued key, never split on spaces; `docker_args` keeps splitting a string on whitespace.

