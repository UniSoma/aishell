---
id: aix-01m8v4x1k96w
title: A non-string, non-list value in a list-valued config key crashes the merge
status: closed
type: bug
priority: 1
mode: afk
created: '2026-12-02T10:30:45.609668422Z'
updated: '2026-12-02T11:53:08.530539225Z'
closed: '2026-12-02T11:43:10.385823723Z'
tags:
- settled
acceptance:
- title: A number (integer, float, or the 1342 an unquoted 22:22 becomes), a boolean or a map as the value of mounts, ports, pi_packages, claude_shared_paths, playbooks, docker_args, detection.allowlist or a harness_args Harness stops the load in the Global, Project and Local config, alone or with another layer, with an error naming the key, the file and the value, such as `ports in <path> must be a string or a list of strings, got 1342`
  done: true
- title: A number or boolean as the env value stops the load the same way; an env map still loads and merges
  done: true
- title: 'An integer ports value''s error adds that an unquoted 22:22 is read as the number 1342 and says to quote the mapping: "22:22"; an integer ports entry''s "Invalid port mapping" launch error adds the same hint'
  done: true
- title: A string, a list and a null value load as before in every one of those keys; docker_args still splits a string on whitespace
  done: true
- title: The ports notes in docs/CONFIGURATION.md and the port-format step in docs/TROUBLESHOOTING.md mention the unquoted 22:22 error; CHANGELOG has a Fixed entry
  done: true
- title: Refused-case tests cover each key in each layer; bb pre-commit passes
  done: true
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

The playbooks, claude_shared_paths and pi_packages validators warn "must be a list" for a scalar or map, but the crash follows the warning. No other key warns. Today a `ports` entry that is an integer (`ports: [22:22]`) loads and stops the launch with "Invalid port mapping: 1342" (scratch `entry.clj`).

### What to build

A number (integer, float, or the 1342 an unquoted `22:22` becomes), a boolean or a map as the value of `mounts`, `ports`, `pi_packages`, `claude_shared_paths`, `playbooks`, `docker_args`, `detection.allowlist` or a `harness_args` Harness, in the Global, Project or Local config, stops the load with an error that names the key, the file and the value, such as `ports in <path> must be a string or a list of strings, got 1342`. A number or boolean in `env` stops the load the same way; an `env` map stays valid. No such value reaches `merge-configs` or a reader, so none crashes, merges map entries into a list or is silently dropped. When the `ports` value is an integer, the error adds that an unquoted 22:22 is read as the number 1342 and says to quote the mapping: "22:22". An integer `ports` entry still stops the launch with the existing "Invalid port mapping" error, which now adds the same hint. A string and a list load as before in every key, a string is one entry and never split on spaces, `docker_args` still splits a string on whitespace, and a null value loads as no value.

### Decisions

Settled by the user (2026-12-02T11:31Z, answer "1. B 2. yes 3. yes", recorded in the note of that time):

- A number, boolean or map in a list-valued key is refused at load with an error naming the key, the file and the value, e.g. `ports in <path> must be a string or a list of strings, got 1342`. An env map stays valid.
- For an integer in `ports`, top-level or as an entry, the error adds: an unquoted 22:22 is read as the number 1342; quote the mapping: "22:22".
- The rule covers every list-valued key, including `harness_args.<harness>` and `docker_args` (docker_args keeps splitting a string on spaces). Nested lists stay with the existing entry checks.
- Settled earlier (aix-01m8v3xbc2m9): a string is one entry, never split on spaces.

Assumed:

- The check lives in `aishell.config`, a private function `load-yaml-config` applies to the parsed YAML before `normalize-config-lists` and `normalize-docker-args`, so a scalar is refused before `normalize-harness-arg` or `normalize-docker-args` can drop it. Depth: config shape is owned there beside the normalizers (seam placement passes); it adds no interface.
- The refusal exits through `output/error` outside the `Invalid YAML` catch, so its message is not prefixed "Invalid YAML in" and is not reported twice. It applies in every layer, a `pi_packages` in a Project or Local config included, before that key is dropped.
- Message wording: `<key> in <path> must be a string or a list of strings, got <pr-str value>`; `env` reads "must be a map, a string or a list of strings"; `detection.allowlist` reads "must be a list of allowlist entries"; a Harness key reads `harness_args.<harness>`. The hint is appended for an integer `ports` value.
- The integer-entry hint for `ports` goes on `build-port-args`' existing "Invalid port mapping" error in `aishell.docker.run`, since entries keep their existing checks.
- The public validators (`validate-pi-packages`, `validate-claude-shared-paths`, the playbooks warning in `validate-config`) keep their checks; they are called directly by tests and stay correct, though the load refusal now fires first.
- A null value is no value, as today, and is not refused.
- Tests go in `aishell.config-test` through `load-config` over the three layers, with `output/exit!` stubbed, as the existing exit tests do; the port hint test goes in the `aishell.docker.run` tests.
- Docs: no docs line becomes false. The `ports` notes in docs/CONFIGURATION.md and the port-format step in docs/TROUBLESHOOTING.md gain a line on the unquoted `22:22` error. CHANGELOG gets a Fixed entry under Unreleased.

Door sweep (the slice adds a load-time rule refusing values):

- Rule: a list-valued config key holds a string, a list or null (`env` also a map); anything else stops the load.
- Doors: each key's value in the Global, Project and Local config, each read by `load-yaml-config` (the only YAML reader of config files, `rg 'load-yaml-config' src`); `load-local-config` and `load-layers` call it, and every reader takes the value from `load-config`. Each door gets a refused-case test.
- What the fix reads from untrusted input: the parsed YAML value of each key. Cost: one type test per key per layer.
- Trust: the parsed YAML map. Boundary: YAML parse to config map, in `load-yaml-config`. Check lives: `aishell.config`, before normalization. Mechanism: a check, not a mechanism; the merge and readers assume a vector, and the load-time refusal makes any other shape unable to reach them.
- Variants: the same crash class in keys that are not list-valued, probed with scratch `variants.clj` on HEAD ef9918a: `harness_args: 5` or `harness_args: [a]` and `detection.custom_patterns: 5` exit "Invalid YAML in <path>: Don't know how to create ISeq ..."; `detection: 5` merged with another layer throws IllegalArgumentException "contains? not supported on type: java.lang.Integer" out of `load-config`; `resources: 5` and `pre_start: 5` load silently. Out of the slice: the user's mandate scopes this ticket to list-valued keys ("A non-string, non-list value in a list-valued config key crashes the merge"); they are listed to file as their own ticket.

## Notes

**2026-12-02T11:32:05.996353287Z**

Decisions approved by the user at 2026-12-02T11:31Z (answer "1. B 2. yes 3. yes" to the three open decisions from the failed refine --auto):

1. Option B: a number, boolean or map in a list-valued key is refused at load with an error naming the key, the file and the value, e.g. `ports in <path> must be a string or a list of strings, got 1342`. An env map stays valid.
2. Yes: for an integer in `ports` (top-level or as an entry) the error adds: an unquoted 22:22 is read as the number 1342; quote the mapping: "22:22".
3. Yes: the rule covers every list-valued key, including `harness_args.<harness>` and `docker_args` (docker_args keeps splitting a string on spaces). Nested lists stay with the existing entry checks.

Settled earlier: a string is one entry, never split on spaces.

**2026-12-02T11:39:25.805976968Z**

Proposed amendment (from the land review): the refusal prints the value with pr-str, as the assumed Decision says, so a map shows as #ordered/map ([:a "b"]). Printing it as flow-style YAML ({a: b}), as written in the config, would read better; that needs the Decision changed.

**2026-12-02T11:43:10.385823723Z**

A number, boolean or map in mounts, ports, pi_packages, claude_shared_paths, playbooks, docker_args, detection.allowlist, a harness_args Harness or env (where a map stays valid) now stops the load with an error naming the key, the file and the value, before any merge or reader sees it; an integer ports value or entry also gets the quote-the-mapping hint. Docs (CONFIGURATION ports notes, TROUBLESHOOTING port step) and a CHANGELOG Fixed entry updated.

**2026-12-02T11:53:08.530539225Z**

Amended by the user at 2026-12-02T11:48Z (answer "1. agree" to the proposed amendment of 11:39): the load refusal prints the offending value as the YAML the user wrote, flow style ({a: b}), not with pr-str (#ordered/map ([:a "b"])). The assumed Decision "Message wording: ... got <pr-str value>" is superseded; the change lands with aix-01m8v9kw9gvp.
