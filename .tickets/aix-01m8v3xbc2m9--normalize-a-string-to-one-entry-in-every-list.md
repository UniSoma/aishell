---
id: aix-01m8v3xbc2m9
title: Normalize a string to one entry in every list-valued config key
status: open
type: bug
priority: 1
mode: afk
created: '2026-12-02T10:13:27.042844388Z'
updated: '2026-12-02T10:13:27.042844388Z'
acceptance:
- title: A string in ports, pi_packages, claude_shared_paths, playbooks, env, a harness_args harness or detection.allowlist loads as a one-entry list in the Global, Project and Local config
  done: false
- title: Each such string merges with another layer's list as one entry
  done: false
- title: Tests cover each key; bb pre-commit passes
  done: false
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

After the fix, a string in any list-valued key above, in any layer, loads as a one-entry list, merges with other layers' lists as one entry, and reaches every reader as that one entry. A blank string loads as no value.
