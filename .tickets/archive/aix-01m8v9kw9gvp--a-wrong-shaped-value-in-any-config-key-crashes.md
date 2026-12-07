---
id: aix-01m8v9kw9gvp
title: A wrong-shaped value in any config key crashes, misleads or loads silently
status: closed
type: bug
priority: 1
mode: afk
created: '2026-12-02T11:53:08.144116215Z'
updated: '2026-12-07T14:12:04.488693718Z'
closed: '2026-12-02T14:09:25.914059694Z'
tags:
- settled
acceptance:
- title: Every table row whose intended outcome is refused stops load-config with exit 1 in the Global, Project and Local config alike, with `<key path> in <file> must be <shape>, got <value>`; a test in aishell.config-test covers each row and layer
  done: true
- title: 'A refused value prints as flow-style YAML (`{a: b}`, `[[a, b]]`, `5`, `abc`), never pr-str, including aix-01m8v4x1k96w''s existing list refusals; an integer ports value keeps the quote hint'
  done: true
- title: A null, map or nested-list entry in mounts, ports, docker_args, pre_start, env, harness_args.<h>, claude_shared_paths, pi_packages or detection.allowlist is refused at load; a number or boolean entry still loads as a string
  done: true
- title: extends set to a string other than global or none is refused at load
  done: true
- title: 'An unknown key warns at the top level and under resources, harness_args, detection, update_check, a detection.allowlist entry and a custom pattern map; a non-string key such as `5: x` warns, shown as YAML, without a crash'
  done: true
- title: A whole config file that is a list, scalar or string is refused at load as not a map of settings; an empty, comment-only or `~` file loads as no settings
  done: true
- title: 'An unknown severity string in a custom_patterns value warns as the map form does; claude_isolation null loads without a warning; update_check: true loads as enabled'
  done: true
- title: 'Every value accepted at HEAD keeps loading and merging as before: the existing config tests pass unchanged apart from the YAML value format and the removed dead branches'
  done: true
- title: docs/CONFIGURATION.md lines the fix makes false are corrected and CHANGELOG has a Fixed entry under Unreleased
  done: true
- title: The sweep probe rerun after the fix shows no crash, misleading or silent outcome for any row the table marks refused or warn
  done: true
---

## Description

A sweep of every key the config schema accepts, at every nesting level, finds wrong-shaped values that still crash `load-config` or a launch, stop with a misleading "Invalid YAML", or load silently and change behaviour. aix-01m8v4x1k96w closed the list-valued keys; this ticket closes the rest, so a value of the wrong shape anywhere in a config file is refused at load with an error naming the key, the file and the value, and the value is shown as the YAML the user wrote (`{a: b}`), not as `pr-str` (`#ordered/map ([:a "b"])`).

### Repro

Scratch `sweep2.clj` (bb on HEAD 08d590e) wrote each key path below with each shape (string `abc`, number `5`, float `1.5`, boolean `true`, null, list `[a]`, map `{a: b}`, nested list `[[a, b]]`, and lists holding `5`, `{a: b}` or null) into the Global, Project and Local config in turn, alone and merged with a layer holding a valid value, ran `load-config`, then the key's reader on the result (`build-mount-args`, `build-port-args`, `build-env-args`, `docker-arg-tokens`, `build-resource-args`, `detection/scan-project`, `user-share-entries`, `playbook/resolve`, `resolve-claude-isolation`, `resolve-security-profile`, `config-layers`, the update check's config reader). Keys come from `known-keys`, `merge-configs`, `merge-detection`, `validate-*` and the readers, not the docs.

Outcomes: **crash** (uncaught exception), **misleading** (exits "Invalid YAML in <file>: <Java message>"), **silent** (loads; the value is dropped, defaulted or stringified into garbage), **late** (loads; the launch exits with an error that does not name the file), **ok**.

| Key path | Wrong shape | Today | Intended |
|---|---|---|---|
| (document) | bare list, scalar or string as the whole file | misleading: "contains? not supported on type ..." | refused: the file must be a map of settings |
| (document) | non-string key, e.g. `5: x` | misleading: "Integer cannot be cast to clojure.lang.Named" | warns as an unknown key, shown as YAML, no crash |
| (document) | empty, comment-only or `~` file | ok: loads as no settings | unchanged |
| `extends` | any non-string (`5`, `[none]`, `{a: b}`) | silent: the Global config applies | refused |
| `extends` | a string other than `global`/`none` (`nonee`) | silent: the Global config applies | refused |
| `harness_args` | string, number, boolean, list | misleading: "Character cannot be cast to Map$Entry", "Don't know how to create ISeq" | refused: must be a map of Harness names to arguments |
| `harness_args.<h>` entry | null, map, nested list | silent: passed into the Harness argv (`nil`, map) | refused |
| `detection` | string, number, boolean, list | Global or Project alone: silent (detection runs as default); Local or any merge: crash, IllegalArgumentException "contains? not supported on type: java.lang.Integer" | refused: must be a map |
| `detection.enabled` | string, number, list, map | silent: any truthy value enables detection (`enabled: "off"` scans) | refused: must be true or false |
| `detection.custom_patterns` | string, number, boolean, list of scalars or maps | misleading: "nth not supported on this type", "Don't know how to create ISeq" | refused: must be a map of glob to severity |
| `detection.custom_patterns` | list of strings, nested list | silent: ignored | refused |
| `detection.custom_patterns.<glob>` | number, boolean, list, null | silent: pattern skipped | refused: must be a severity string or a map |
| `detection.custom_patterns.<glob>` | an unknown severity string (`hihg`) | silent: pattern skipped (only the map form's `severity` warns) | warns as the map form does |
| `detection.custom_patterns.<glob>.severity` | non-string | warns "Invalid severity" | refused (shape); an unknown string keeps the warning |
| `detection.allowlist` entry | string, number, null, nested list, map without `path` | warns "Invalid allowlist entry"/"Missing 'path'", loads | refused |
| `detection.allowlist[].path` | number, boolean, list, map | silent: used as a glob (`glob:("a")`) | refused: must be a string |
| `env` list entry | null, map, nested list | silent: becomes a variable named `clojure.lang.LazySeq@fe2`, `{:a b}` or empty | refused |
| `env.<VAR>` | list, map, nested list | silent: `-e FOO=clojure.lang.LazySeq@80`, `-e FOO={:a b}` | refused: must be a string, number, boolean or null |
| `mounts` entry | null, map, nested list | silent: `-v :`, or a source named `{` / `clojure.lang.LazySeq@fe2` | refused |
| `ports` entry | null, map, nested list | late: "Invalid port mapping: clojure.lang.LazySeq@fe2" / `{:a b}` | refused |
| `docker_args` entry | null, map, nested list | silent: `nil`, `"{:a b}"`, `"clojure.lang.LazySeq@fe2"` passed to docker run | refused |
| `claude_shared_paths` entry | null | warns, then crash at launch: NullPointerException in `user-share-entries` | refused |
| `claude_shared_paths` entry | number, map, nested list | warns "Invalid claude_shared_paths entry", loads | refused |
| `pi_packages` entry | number, map, nested list, null | warns "Invalid pi_packages entry", reader skips it | refused |
| `playbooks` entry | null, number, map with unknown keys, nested list | late: `playbook/resolve` errors name the entry; `aishell check` reports them | unchanged (the Playbook entry grammar lives in `aishell.playbook`) |
| `pre_start` | number, boolean, map | silent: dropped (`normalize-pre-start` returns nil) | refused: must be a string or a list of strings |
| `pre_start` entry | map, nested list | silent: `"{:a b}"`, `"clojure.lang.LazySeq@fe2"` joined into the command | refused |
| `resources` | string, number, boolean, list | late: "Invalid resources: 5" at launch, no file named | refused at load: must be a map |
| `resources.memory` | boolean, float, list, map | late: "Invalid resources.memory: ..." at launch | refused at load (shape: a string or integer); the value checks stay at launch |
| `resources.cpus` | boolean, list, map | late: "Invalid resources.cpus: ..." at launch | refused at load (shape: a string or number); the value checks stay at launch |
| `claude_isolation` | number, boolean, list, map | warns "Invalid claude_isolation", then crash at launch: ClassCastException in `resolve-claude-isolation` (`name` of a Long) | refused: must be a string |
| `claude_isolation` | null | warns "Invalid claude_isolation in <file>: " (empty), resolves to shared | null is no value, no warning |
| `security_profile` | number, boolean, list, map | late: "Invalid security_profile: 5" at launch, no file named | refused at load: must be a string; unknown strings keep the launch refusal |
| `update_check` | string, number, `true`, list, map with unknown keys | silent: defaults | refused, except `true` (enabled) |
| `update_check.enabled` | string, number, list, map | silent: any truthy value enables | refused: must be true or false |
| `update_check.interval_days` | string, boolean, list, map | silent: `check-due?` throws inside `maybe-check-for-update`'s catch, so the check never runs again | refused: must be a positive integer |
| unknown keys | top level, `resources.*`, `harness_args.*` | warn | warn, key shown as YAML |
| unknown keys | `detection.*`, `update_check.*`, allowlist entry, custom pattern map | silent | warn, as at the top level |

Keys already correct and kept: a number, boolean or map in `mounts`, `ports`, `pi_packages`, `claude_shared_paths`, `playbooks`, `docker_args`, `detection.allowlist`, `harness_args.<h>`, or a number or boolean in `env` (aix-01m8v4x1k96w); a null value anywhere is no value. A number or boolean as an entry of a string list (`docker_args: [--cpus, 2]`, `env: {N: 5}`) is stringified today and stays so; an integer `ports` entry keeps its launch hint.

Other places that read user YAML: `aishell.update-check` re-reads `update_check` from the Global config on its own and never throws by design (`maybe-check-for-update`); `playbook/skill-md-name` reads SKILL.md frontmatter and takes only a map's `name`, catching parse errors; `handle-playbooks-prune` calls `load-yaml-config` on the Global config, so it gets the same checks. No other YAML reader (`rg 'yaml/parse' src`).

The "must be a list" warnings in `validate-pi-packages`, `validate-claude-shared-paths` and the playbooks check in `validate-config` can no longer fire during a load (aix-01m8v4x1k96w refuses those shapes first).

### What to build

Every config file aishell loads (`load-yaml-config`, so Global, Project and Local, and the prune command's Global read) is checked against one per-key shape spec before normalisation and merge. A value of the wrong shape at any level in the table stops the load with `<key path> in <file> must be <shape>, got <value>`, the value printed as flow-style YAML (`{a: b}`, `[[a, b]]`, `5`, `abc`). No wrong-shaped value reaches `merge-configs`, a normaliser or a reader, so none crashes, prints "Invalid YAML" for a file that parses, or loads silently. aix-01m8v4x1k96w's existing refusals switch to the YAML value format. Values the code accepts today keep loading and merging as before.

### Decisions

Settled by the user (2026-12-02T11:48Z, answer "1. agree" and "2. yes. Make sure do include a sweep for possible other related places this problem occurs, so we fix all of them for good"):

- A refusal prints the offending value as the YAML the user wrote, flow style, e.g. `{a: b}` instead of `#ordered/map ([:a "b"])`. This amends aix-01m8v4x1k96w's assumed pr-str wording. A value YAML 1.1 already turned into a number (unquoted `22:22`) prints as that number (`1342`), with the existing quote hint.
- One ticket fixes every wrong-shaped value the sweep finds, in every place aishell reads config YAML.

Settled earlier (aix-01m8v3xbc2m9, aix-01m8v4x1k96w): a string in a list key is one entry, never split; `docker_args` splits a string on whitespace; a wrong-shaped value is refused at load with an error naming the key, the file and the value; an env map is valid; a null value is no value.

Settled by the user (2026-12-02T13:43Z, answer "all as recommended"):

1. Wrong-shaped entries inside lists: every null, map or nested-list entry in `mounts`, `ports`, `docker_args`, `pre_start`, `env`, `harness_args.<h>`, `claude_shared_paths`, `pi_packages` and `detection.allowlist` is refused at load, in the same error format. The entry warnings in `validate-pi-packages`, `validate-claude-shared-paths` and the allowlist check become refusals. A number or boolean entry is still turned into a string (assumed decision below).
2. A string `extends` other than `global` or `none` is refused at load: `extends in <file> must be global or none, got nonee`.
3. Unknown keys keep warning; the same warning is added for every nested map in the spec (`detection`, `update_check`, an allowlist entry, a custom pattern map); a non-string key is printed as YAML in the warning and no longer crashes.

Assumed:

- The spec lives in `aishell.config` as one private data structure: key path to shape (string, string-or-list, map-of, list-of entry shape, boolean, enum), checked by one function `load-yaml-config` calls on the parsed YAML before `normalize-config-lists`. It replaces `list-value-errors`; `known-keys` and the "Valid keys" text derive from it, so a new key cannot skip the check. Depth: it hides the per-key rules behind the existing `load-yaml-config` interface and adds no public function.
- The value printer is `clj-yaml`'s `generate-string` with flow style, trimmed; used by every refusal, and by the existing `validate-*` warnings that print a value.
- The refusals exit through `output/error` outside the "Invalid YAML" catch, all errors of one file in one message, as `list-value-errors` does today.
- The dead "must be a list" branches in `validate-pi-packages`, `validate-claude-shared-paths` and `validate-config`'s playbooks check are removed, with the tests that call them directly for that branch.
- Value checks stay where they are: `claude_isolation` and severity strings warn, `security_profile` and `resources` values are refused at launch, Playbook entries by `playbook/resolve`. Shape checks move to load.
- `update_check: true` loads as enabled. `aishell.update-check` keeps its never-throw reader; the load-time check reports the shape on any command that loads config.
- A number or boolean entry of a string list, and a number or boolean env value, keep loading and are stringified as today.
- `detection.allowlist[].reason` stays optional in the shape, as docs/CONFIGURATION.md says; the "Missing 'reason'" warning is unchanged.
- Tests in `aishell.config-test` through `load-config` over the three layers with `output/exit!` stubbed, one refused case per table row and layer, plus the YAML value format; the existing refusal tests change to the YAML format.
- Docs: docs/CONFIGURATION.md lines the fix makes false (an invalid value "warns" where it now refuses) are corrected; CHANGELOG gets a Fixed entry under Unreleased.

Door sweep (the slice adds an ingress rule: what a config file may hold before aishell acts on it):

- Rule: a config value whose shape the spec does not allow, at any key path, stops the load with an error naming the key path, the file and the value as flow-style YAML; nothing of that file reaches a normaliser, `merge-configs` or a reader.
- Doors to the same asset (the parsed config map): `load-yaml-config` through `load-config` for the Global, Project and Local config (`run`, `vscode`, `check`, `info`, `cli` callers); `handle-playbooks-prune`'s direct `load-yaml-config` of the Global config. All pass through `load-yaml-config`, so all are inside the slice. Refused-case tests: one per table row and layer through `load-config`, plus one through `load-yaml-config` on the Global path for the prune door.
- Variants (`rg -n 'yaml/parse' src`: `config.clj:430`, `update_check.clj:62`, `playbook.clj:80`): `update_check.clj` re-reads `update_check` from the Global config and never throws by design; out of the slice, because the load-time check refuses the same shapes on every command that loads config, and the reader's defaults stay its documented fallback (assumed decision). `playbook.clj:80` reads SKILL.md frontmatter, takes only a map's `name`, and catches parse errors; out of the slice, the code shows every shape is already handled.
- What the fix reads from untrusted input: the parsed YAML value at each key path, its keys and entries, and the value printed back through the YAML generator.
- Cost one caller can make the fix pay: one walk over the parsed document, linear in its size; a config file is the user's own and no bound is claimed.
- What aishell trusts: nothing in a config file until its shape check passes; after it, each key holds its spec shape.
- Boundary: the YAML file on disk to the config map, at `load-yaml-config`.
- Where the check lives: `load-yaml-config`, before `normalize-config-lists`, where aix-01m8v4x1k96w's `list-value-errors` already sits; the code fixes the site, every door passes through it.
- Mechanism: a check, not a mechanism, since the input is a file the user writes; one spec drives the check and `known-keys`, so a new key cannot skip it.

## Notes

**2026-12-02T14:05:10.964620052Z**

Proposed amendments found while landing (code follows the Decisions; the record needs these corrections):
- Table rows "claude_shared_paths entry | number, map, nested list | refused" and "pi_packages entry | number, ... | refused": the refine at 13:43Z filled these from "open decision on entries" too widely. Decision 1 (option A, "refuse every non-scalar or null entry") and its line "A number or boolean entry is still turned into a string" stringify a number or boolean entry; the code does that and refuses null, map, nested-list and blank entries. AC3 already says so.
- Table row "update_check | ... map with unknown keys | refused" contradicts Decision 3; the code warns, per Decision 3.
- Door sweep cost field: "one walk over the parsed document, linear in its size" was false for YAML aliases (a 363-byte file expanded to a 61 MB error). The printed value is now cut to print-limits (10 items, depth 3, 200 characters); the walk itself only follows spec structure and list entries, so the cost is linear in the file's written entries.
- Brought inside the slice under the settled rule "a wrong-shaped value is refused at load": a non-string env map key (`env: {5: x}`, `ON: x`, `~: x`) crashed build-env-args at launch and is now refused; an unquoted date is refused with a quote hint; allowlist and custom pattern `reason`/`description` take any scalar.
- A null detection.enabled now counts as unset (detection on), per the settled "a null value is no value"; at HEAD it turned detection off.

**2026-12-02T14:09:25.914059694Z**

Config files are checked against one shape spec at load: a wrong-shaped value at any level stops aishell with an error naming the key path, the file and the value as flow YAML; unknown keys warn at every level; docs, CHANGELOG and tests updated.

**2026-12-07T14:12:04.488693718Z**

Amendment after the pre-push review (finding S1): update_check.interval_days now accepts any number, not only a positive integer. 0, a fraction and a negative number loaded before this ticket (0 or less checks on every run, 0.5 every 12 hours), so refusing them broke AC 8. The table row's "refused: must be a positive integer" now reads "refused: must be a number" for a string, boolean, list or map. Also: a project whose config says extends: none no longer reads the Global config, so a shape error in it cannot stop that project.
