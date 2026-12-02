---
id: aix-01m8v3xbc2m9
title: Normalize a string to one entry in every list-valued config key
status: closed
type: bug
priority: 1
mode: afk
created: '2026-12-02T10:13:27.042844388Z'
updated: '2026-12-02T10:22:29.807363699Z'
closed: '2026-12-02T10:22:29.807363699Z'
acceptance:
- title: A string in ports, pi_packages (Global config), claude_shared_paths, playbooks, env, a harness_args harness or detection.allowlist loads as a one-entry list in the Global, Project and Local config
  done: true
- title: A string mounts still loads as one entry, through the same normalization
  done: true
- title: A string playbooks, claude_shared_paths or pi_packages loads without a must-be-a-list warning; a map in those keys still warns
  done: true
- title: A blank string in those keys, other than a harness_args value, loads as no value
  done: true
- title: Tests cover each case above; bb pre-commit passes
  done: true
- title: A string in any of those keys merges with another layer's list as one entry
  done: true
tags:
- settled
- ready-for-agent
---

## Description

A string where a config key expects a list is split into its characters for every list key except `mounts` (fixed in aix-01m8v1g5b2y8). `merge-configs` runs `(vec (concat ...))` over the string as soon as two layers merge, and readers that get the unmerged string map over its characters too.

### Sweep

Each key below was given a string value in the Global, Project and Local config in turn, alone and with the other layers holding a list, and loaded with `aishell.config/load-config` (bb on HEAD c292889, scratch script `sweep.clj`):

| Key | String today | Fix |
|-----|--------------|-----|
| `mounts` | one entry (normalize-mounts, aix-01m8v1g5b2y8) | fold into the shared normalizer |
| `ports` | `"8080:80"` merges to `[\8 \0 \8 \0 \: \8 \0]`; alone in the Project config it stays a string and `build-port-args` maps over its characters, each failing the port format check and exiting | one entry |
| `pi_packages` (Global only) | warns "must be a list of strings"; merges to characters (a Local or Project config makes the Global one merge); `ensure-pi-packages!` ignores a string | one entry, no warning |
| `claude_shared_paths` | warns "must be a list of strings"; merges to characters; alone, `user-share-entries` maps over characters | one entry, no warning |
| `playbooks` | warns "must be a list"; merges to characters (`anchor-global-entries` passes a string through); alone, `resolve` and `aishell check` drop it | one entry, no warning |
| `env` | `"FOO=bar"` merges through `normalize-env-to-map` to `{:F nil :O nil (keyword "") "" :b nil ...}`; alone, `build-env-args` maps over characters, warning "Skipping unset host variable" per character | one entry, the same as `["FOO=bar"]` |
| `harness_args.<harness>` | `normalize-harness-args` makes a string one entry, but only inside `merge-harness-args`; a string in a lone Project config reaches `run.clj`, `vscode.clj` and the alias builder as a string, and `(vec "--model x")` is its characters | one entry at load time |
| `detection.allowlist` | merges to characters and warns "Invalid allowlist entry" once per character; alone, the same warnings | one entry (still not a map, so one warning) |
| `docker_args` | split on whitespace, as documented ("string (space-separated) or array format") | none: documented behaviour, not a list-of-entries key |
| `pre_start` | a string is the command, as documented | none |
| `playbooks[].skills` | a string stops the start: "skills must be a list of Skill names" | none: a clear error, not a split |

Scalars and maps (`extends`, `claude_isolation`, `security_profile`, `update_check`, `resources`, `detection.enabled`, `detection.custom_patterns`) expect no list. Outside config, the CLI parses no list-valued option (babashka.cli `:coerce` is only `:boolean`/`:string`), and the remaining `concat`/`vec` sites in `src` take values aishell builds itself.

After the fix, a string in `ports`, `pi_packages` (Global config), `claude_shared_paths`, `playbooks`, `env`, a `harness_args` harness or `detection.allowlist`, in the Global, Project or Local config, loads as a one-entry list. It merges with another layer's list as one more entry and reaches every reader (`build-port-args`, `build-env-args`, `user-share-entries`, `ensure-pi-packages!`, the Playbook plan, `aishell check`, the harness defaults in `run`, `vscode` and the alias builder, sensitive-file detection) as that one entry. A string `playbooks`, `claude_shared_paths` or `pi_packages` no longer warns "must be a list"; a value that is neither a string nor a list still does. A blank string loads as no value. `mounts` keeps its one-entry behaviour, now through the same normalization.

### Decisions

Settled by the user (2026-12-02), quoted in the coordinator's brief: "agree and make another sweep to make sure we are fixing all places where this happen"; "Confirmed: a string is one entry, never split on spaces"; and "the playbooks and claude_shared_paths warnings become normalization".

- A string is one entry in every key above, never split on whitespace or characters.
- The "must be a list" warnings for a string `playbooks` and `claude_shared_paths` become normalization. `pi_packages` follows the same rule, since the user's sweep covers every list-valued key: a string loads as one entry, so its warning no longer fires.

Assumed (follow the code's existing convention):

- One normalizer: `normalize-mounts` in `aishell.config` becomes a general `normalize-list` (string to a one-entry vector, blank string to nil, list to vector, anything else unchanged). `load-yaml-config` applies it to `mounts`, `ports`, `pi_packages`, `claude_shared_paths`, `playbooks` and `env`, and to `detection.allowlist` when `detection` is a map. An `env` map passes through unchanged. Depth: the branch sits in the module that owns config shape, beside the other normalizers (seam placement passes); one function replaces a per-key copy (reuse and deletion test pass).
- `harness_args`, when it is a map, goes through the existing `normalize-harness-args` in `load-yaml-config`, so a lone layer gets what the merge already gives. Its existing per-value rule stands (a string becomes one entry, nil becomes []); the blank-string rule does not apply to it.
- Normalization runs before `validate-config` and before the Global config's `anchor-global-entries`, so validators and anchoring see the list. The validators keep their checks for a value that is neither string nor list.
- A value that is neither a string nor a list (a map, a number) stays out of this slice, which the user scoped to a string: it is left as it is and still warns where it warns today.
- `docker_args` keeps its documented whitespace split, `pre_start` keeps a string as the command, and a string `playbooks[].skills` keeps its start-stopping error: none of these splits a string into characters.
- No CONFIGURATION.md line becomes false: each key's type stays a list, and documenting the string form is not part of this ticket. CHANGELOG gets a Fixed entry under Unreleased covering `mounts` and these keys, following its existing Fixed section.
- Tests go in `aishell.config-test` through `load-config` over the three layers, as the `mounts` tests do. `playbooks-written-as-a-string-warns` is rewritten: a string loads as one entry without the warning, and a map still warns.

Door sweep (the fix closes a second spelling of inputs existing rules guard; it adds no rule):

- Rules: `validation/check-claude-shared-paths` rejects absolute, `..` and machine-state entries; the port format check; the Playbook entry and name checks.
- Doors: each key as a list or a string in the Global, Project or Local config, merged or alone. Every reader takes the key from `load-config`'s result (`rg ':ports|:pi_packages|:claude_shared_paths|:playbooks|:env|:harness_args|:allowlist' src`), so normalizing at load covers each.
- What the fix reads from untrusted input: the parsed YAML value of each key. Cost: one vector of one entry per key per layer.
- Trust: the parsed config value, as today. Boundary: YAML parse to config map, in `load-yaml-config`. Check lives: no new check; the existing checks see the whole entry. Mechanism: load-time normalization makes a character-split value impossible for every reader.
- Variants: `rg 'concat|sequential\?' src` lists the other list operations; the ones outside `aishell.config` take values aishell builds or already guard with `sequential?`. Inside, `merge-configs`, `merge-detection` and `merge-harness-args` all read normalized values after this fix.

## Notes

**2026-12-02T10:22:29.807363699Z**

A string in mounts, ports, pi_packages, claude_shared_paths, playbooks, env, detection.allowlist or a harness_args harness now loads as one entry in every config layer (normalize-list and normalize-config-lists in load-yaml-config), so no reader splits it into characters; a blank string loads as no value, and the string must-be-a-list warnings are gone. CHANGELOG Fixed entry added.
