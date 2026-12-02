---
id: aix-01m8v9kw9gvp
title: A wrong-shaped value in any config key crashes, misleads or loads silently
status: open
type: bug
priority: 1
mode: afk
created: '2026-12-02T11:53:08.144116215Z'
updated: '2026-12-02T11:53:08.144116215Z'
---

## Description

A sweep of every key the config schema accepts, at every nesting level, finds wrong-shaped values that still crash \`load-config\` or a launch, stop with a misleading "Invalid YAML", or load silently and change behaviour. aix-01m8v4x1k96w closed the list-valued keys; this ticket closes the rest, so a value of the wrong shape anywhere in a config file is refused at load with an error naming the key, the file and the value, and the value is shown as the YAML the user wrote (\`{a: b}\`), not as \`pr-str\` (\`#ordered/map ([:a "b"])\`).

### Repro

Scratch \`sweep2.clj\` (bb on HEAD 08d590e) wrote each key path below with each shape (string \`abc\`, number \`5\`, float \`1.5\`, boolean \`true\`, null, list \`[a]\`, map \`{a: b}\`, nested list \`[[a, b]]\`, and lists holding \`5\`, \`{a: b}\` or null) into the Global, Project and Local config in turn, alone and merged with a layer holding a valid value, ran \`load-config\`, then the key's reader on the result (\`build-mount-args\`, \`build-port-args\`, \`build-env-args\`, \`docker-arg-tokens\`, \`build-resource-args\`, \`detection/scan-project\`, \`user-share-entries\`, \`playbook/resolve\`, \`resolve-claude-isolation\`, \`resolve-security-profile\`, \`config-layers\`, the update check's config reader). Keys come from \`known-keys\`, \`merge-configs\`, \`merge-detection\`, \`validate-*\` and the readers, not the docs.

Outcomes: **crash** (uncaught exception), **misleading** (exits "Invalid YAML in <file>: <Java message>"), **silent** (loads; the value is dropped, defaulted or stringified into garbage), **late** (loads; the launch exits with an error that does not name the file), **ok**.

| Key path | Wrong shape | Today | Intended |
|---|---|---|---|
| (document) | bare list, scalar or string as the whole file | misleading: "contains? not supported on type ..." | refused: the file must be a map of settings |
| (document) | non-string key, e.g. \`5: x\` | misleading: "Integer cannot be cast to clojure.lang.Named" | handled as an unknown key (see decision), no crash |
| (document) | empty, comment-only or \`~\` file | ok: loads as no settings | unchanged |
| \`extends\` | any non-string (\`5\`, \`[none]\`, \`{a: b}\`) | silent: the Global config applies | refused |
| \`extends\` | a string other than \`global\`/\`none\` (\`nonee\`) | silent: the Global config applies | open decision |
| \`harness_args\` | string, number, boolean, list | misleading: "Character cannot be cast to Map$Entry", "Don't know how to create ISeq" | refused: must be a map of Harness names to arguments |
| \`harness_args.<h>\` entry | null, map, nested list | silent: passed into the Harness argv (\`nil\`, map) | refused (open decision on entries) |
| \`detection\` | string, number, boolean, list | Global or Project alone: silent (detection runs as default); Local or any merge: crash, IllegalArgumentException "contains? not supported on type: java.lang.Integer" | refused: must be a map |
| \`detection.enabled\` | string, number, list, map | silent: any truthy value enables detection (\`enabled: "off"\` scans) | refused: must be true or false |
| \`detection.custom_patterns\` | string, number, boolean, list of scalars or maps | misleading: "nth not supported on this type", "Don't know how to create ISeq" | refused: must be a map of glob to severity |
| \`detection.custom_patterns\` | list of strings, nested list | silent: ignored | refused |
| \`detection.custom_patterns.<glob>\` | number, boolean, list, null | silent: pattern skipped | refused: must be a severity string or a map |
| \`detection.custom_patterns.<glob>\` | an unknown severity string (\`hihg\`) | silent: pattern skipped (only the map form's \`severity\` warns) | warns as the map form does |
| \`detection.custom_patterns.<glob>.severity\` | non-string | warns "Invalid severity" | refused (shape); an unknown string keeps the warning |
| \`detection.allowlist\` entry | string, number, null, nested list, map without \`path\` | warns "Invalid allowlist entry"/"Missing 'path'", loads | open decision on entries |
| \`detection.allowlist[].path\` | number, boolean, list, map | silent: used as a glob (\`glob:("a")\`) | refused: must be a string |
| \`env\` list entry | null, map, nested list | silent: becomes a variable named \`clojure.lang.LazySeq@fe2\`, \`{:a b}\` or empty | refused (open decision on entries) |
| \`env.<VAR>\` | list, map, nested list | silent: \`-e FOO=clojure.lang.LazySeq@80\`, \`-e FOO={:a b}\` | refused: must be a string, number, boolean or null |
| \`mounts\` entry | null, map, nested list | silent: \`-v :\`, or a source named \`{\` / \`clojure.lang.LazySeq@fe2\` | refused (open decision on entries) |
| \`ports\` entry | null, map, nested list | late: "Invalid port mapping: clojure.lang.LazySeq@fe2" / \`{:a b}\` | refused (open decision on entries) |
| \`docker_args\` entry | null, map, nested list | silent: \`nil\`, \`"{:a b}"\`, \`"clojure.lang.LazySeq@fe2"\` passed to docker run | refused (open decision on entries) |
| \`claude_shared_paths\` entry | null | warns, then crash at launch: NullPointerException in \`user-share-entries\` | refused (open decision on entries) |
| \`claude_shared_paths\` entry | number, map, nested list | warns "Invalid claude_shared_paths entry", loads | open decision on entries |
| \`pi_packages\` entry | number, map, nested list, null | warns "Invalid pi_packages entry", reader skips it | open decision on entries |
| \`playbooks\` entry | null, number, map with unknown keys, nested list | late: \`playbook/resolve\` errors name the entry; \`aishell check\` reports them | unchanged (the Playbook entry grammar lives in \`aishell.playbook\`) |
| \`pre_start\` | number, boolean, map | silent: dropped (\`normalize-pre-start\` returns nil) | refused: must be a string or a list of strings |
| \`pre_start\` entry | map, nested list | silent: \`"{:a b}"\`, \`"clojure.lang.LazySeq@fe2"\` joined into the command | refused (open decision on entries) |
| \`resources\` | string, number, boolean, list | late: "Invalid resources: 5" at launch, no file named | refused at load: must be a map |
| \`resources.memory\` | boolean, float, list, map | late: "Invalid resources.memory: ..." at launch | refused at load (shape: a string or integer); the value checks stay at launch |
| \`resources.cpus\` | boolean, list, map | late: "Invalid resources.cpus: ..." at launch | refused at load (shape: a string or number); the value checks stay at launch |
| \`claude_isolation\` | number, boolean, list, map | warns "Invalid claude_isolation", then crash at launch: ClassCastException in \`resolve-claude-isolation\` (\`name\` of a Long) | refused: must be a string |
| \`claude_isolation\` | null | warns "Invalid claude_isolation in <file>: " (empty), resolves to shared | null is no value, no warning |
| \`security_profile\` | number, boolean, list, map | late: "Invalid security_profile: 5" at launch, no file named | refused at load: must be a string; unknown strings keep the launch refusal |
| \`update_check\` | string, number, \`true\`, list, map with unknown keys | silent: defaults | refused, except \`true\` (enabled) |
| \`update_check.enabled\` | string, number, list, map | silent: any truthy value enables | refused: must be true or false |
| \`update_check.interval_days\` | string, boolean, list, map | silent: \`check-due?\` throws inside \`maybe-check-for-update\`'s catch, so the check never runs again | refused: must be a positive integer |
| unknown keys | top level, \`resources.*\`, \`harness_args.*\` | warn | open decision |
| unknown keys | \`detection.*\`, \`update_check.*\`, allowlist entry, custom pattern map | silent | open decision |

Keys already correct and kept: a number, boolean or map in \`mounts\`, \`ports\`, \`pi_packages\`, \`claude_shared_paths\`, \`playbooks\`, \`docker_args\`, \`detection.allowlist\`, \`harness_args.<h>\`, or a number or boolean in \`env\` (aix-01m8v4x1k96w); a null value anywhere is no value. A number or boolean as an entry of a string list (\`docker_args: [--cpus, 2]\`, \`env: {N: 5}\`) is stringified today and stays so; an integer \`ports\` entry keeps its launch hint.

Other places that read user YAML: \`aishell.update-check\` re-reads \`update_check\` from the Global config on its own and never throws by design (\`maybe-check-for-update\`); \`playbook/skill-md-name\` reads SKILL.md frontmatter and takes only a map's \`name\`, catching parse errors; \`handle-playbooks-prune\` calls \`load-yaml-config\` on the Global config, so it gets the same checks. No other YAML reader (\`rg 'yaml/parse' src\`).

The "must be a list" warnings in \`validate-pi-packages\`, \`validate-claude-shared-paths\` and the playbooks check in \`validate-config\` can no longer fire during a load (aix-01m8v4x1k96w refuses those shapes first).

### What to build

Every config file aishell loads (\`load-yaml-config\`, so Global, Project and Local, and the prune command's Global read) is checked against one per-key shape spec before normalisation and merge. A value of the wrong shape at any level in the table stops the load with \`<key path> in <file> must be <shape>, got <value>\`, the value printed as flow-style YAML (\`{a: b}\`, \`[[a, b]]\`, \`5\`, \`abc\`). No wrong-shaped value reaches \`merge-configs\`, a normaliser or a reader, so none crashes, prints "Invalid YAML" for a file that parses, or loads silently. aix-01m8v4x1k96w's existing refusals switch to the YAML value format. Values the code accepts today keep loading and merging as before.

### Decisions

Settled by the user (2026-12-02T11:48Z, answer "1. agree" and "2. yes. Make sure do include a sweep for possible other related places this problem occurs, so we fix all of them for good"):

- A refusal prints the offending value as the YAML the user wrote, flow style, e.g. \`{a: b}\` instead of \`#ordered/map ([:a "b"])\`. This amends aix-01m8v4x1k96w's assumed pr-str wording. A value YAML 1.1 already turned into a number (unquoted \`22:22\`) prints as that number (\`1342\`), with the existing quote hint.
- One ticket fixes every wrong-shaped value the sweep finds, in every place aishell reads config YAML.

Settled earlier (aix-01m8v3xbc2m9, aix-01m8v4x1k96w): a string in a list key is one entry, never split; \`docker_args\` splits a string on whitespace; a wrong-shaped value is refused at load with an error naming the key, the file and the value; an env map is valid; a null value is no value.

Open (yours), to settle before this ticket is refined:

1. Wrong-shaped entries inside lists (null, map, nested list in \`mounts\`, \`ports\`, \`docker_args\`, \`pre_start\`, \`env\`, \`harness_args.<h>\`, \`claude_shared_paths\`, \`pi_packages\`, \`detection.allowlist\`). aix-01m8v4x1k96w left "nested lists with the existing entry checks"; today some warn and load, some load silently, \`claude_shared_paths: [~]\` crashes at launch.
   - A: refuse every non-scalar or null entry at load, the same error format; the entry warnings in \`validate-pi-packages\`, \`validate-claude-shared-paths\` and the allowlist check become refusals.
   - B: refuse only entries with no warning today (they crash or load silently); keep the existing warnings.
   - Recommendation: A. One rule for every level, and a warning followed by a load is how \`[~]\` reaches the NPE.
2. A string \`extends\` other than \`global\` or \`none\` (\`extends: nonee\`) applies the Global config silently.
   - A: refuse at load, \`extends in <file> must be global or none, got nonee\`.
   - B: warn and treat as \`global\`.
   - C: leave as is (only non-strings refused).
   - Recommendation: A. A typo of \`none\` silently merges the Global config, the one thing \`none\` exists to stop.
3. Unknown keys. Top-level keys, \`resources.*\` and \`harness_args.*\` warn today; unknown keys under \`detection\`, \`update_check\`, an allowlist entry or a custom pattern map are silent; a non-string top-level key (\`5: x\`) crashes the warning.
   - A: keep warnings, add the same warning for every nested map in the spec, print non-string keys as YAML.
   - B: refuse unknown keys at every level.
   - C: keep today's warnings, fix only the \`5: x\` crash.
   - Recommendation: A. It matches the existing convention and catches \`detection: {enable: false}\` without breaking configs written for a newer aishell.

Assumed:

- The spec lives in \`aishell.config\` as one private data structure: key path to shape (string, string-or-list, map-of, list-of entry shape, boolean, enum), checked by one function \`load-yaml-config\` calls on the parsed YAML before \`normalize-config-lists\`. It replaces \`list-value-errors\`; \`known-keys\` and the "Valid keys" text derive from it, so a new key cannot skip the check. Depth: it hides the per-key rules behind the existing \`load-yaml-config\` interface and adds no public function.
- The value printer is \`clj-yaml\`'s \`generate-string\` with flow style, trimmed; used by every refusal, and by the existing \`validate-*\` warnings that print a value.
- The refusals exit through \`output/error\` outside the "Invalid YAML" catch, all errors of one file in one message, as \`list-value-errors\` does today.
- The dead "must be a list" branches in \`validate-pi-packages\`, \`validate-claude-shared-paths\` and \`validate-config\`'s playbooks check are removed, with the tests that call them directly for that branch.
- Value checks stay where they are: \`claude_isolation\` and severity strings warn, \`security_profile\` and \`resources\` values are refused at launch, Playbook entries by \`playbook/resolve\`. Shape checks move to load.
- \`update_check: true\` loads as enabled. \`aishell.update-check\` keeps its never-throw reader; the load-time check reports the shape on any command that loads config.
- A number or boolean entry of a string list, and a number or boolean env value, keep loading and are stringified as today.
- \`detection.allowlist[].reason\` stays optional in the shape, as docs/CONFIGURATION.md says; the "Missing 'reason'" warning is unchanged.
- Tests in \`aishell.config-test\` through \`load-config\` over the three layers with \`output/exit!\` stubbed, one refused case per table row and layer, plus the YAML value format; the existing refusal tests change to the YAML format.
- Docs: docs/CONFIGURATION.md lines the fix makes false (an invalid value "warns" where it now refuses) are corrected; CHANGELOG gets a Fixed entry under Unreleased.

