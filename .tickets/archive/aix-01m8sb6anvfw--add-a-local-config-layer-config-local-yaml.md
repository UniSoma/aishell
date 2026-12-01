---
id: aix-01m8sb6anvfw
title: 'Add a Local config layer: config.local.yaml'
status: closed
type: feature
priority: 2
mode: afk
created: '2026-12-01T17:42:12.410521737Z'
updated: '2026-12-01T22:37:37.521500144Z'
closed: '2026-12-01T22:37:37.521500144Z'
tags:
- ready-for-agent
- settled
acceptance:
- title: A config.local.yaml in the active project config dir merges over global and project config with the existing per-key rules
  done: true
- title: A Local config security_profile cannot relax a stricter Global or Project value
  done: true
- title: extends in a Local config warns and is ignored; the Project config's extends still governs the Global config
  done: true
- title: A Local config applies when no Project config exists
  done: true
- title: pi_packages and update_check in a Local config are dropped with a warning
  done: true
- title: Under the .sandbox alias the file is read from .sandbox/config.local.yaml
  done: true
- title: --verbose names the applied layers in order
  done: true
- title: aishell check lists the Local config only when present and warns when it is not gitignored
  done: true
- title: CONFIGURATION.md and README describe the Local config
  done: true
- title: Tests cover the merge order, stricter-wins, ignored extends, local-without-project, and dropped global-only keys; bb pre-commit passes
  done: true
- title: A refused docker_args or mounts entry in a Local config is refused like one in the Project config
  done: true
---

## Description

One user's uncommitted aishell configuration for one project, layered over the Global config and Project config, the way `.claude/settings.local.json` works for Claude Code. Today a user who wants personal settings for one project has to gitignore the Project config itself, which this repo does.

When a project's active config directory (`.aishell/` or its `.sandbox/` alias) contains `config.local.yaml`, aishell applies it on top of the Global and Project configs. Every command that loads config sees the result: launching a harness, `check`, `info`, vscode, playbooks prune, and the rest. `--verbose` names the layers that applied, in order. `aishell check` lists the Local config when it exists and warns when git would commit it. The configuration reference and README describe the new file.

### Decisions

Settled by the user in a /grill-with-docs session (2026-12-01), carried from the former `## Design`:

- **Scope:** only `config.yaml`. There is no local Dockerfile layer.
- **Location:** `config.local.yaml` in the active project config directory, picked by the existing `.aishell`/`.sandbox` alias logic, so it adds no new conflict case.
- **Order:** Global config, then Project config, then Local config. The Local config merges over the already-merged result with the same per-key rules as Global over Project: lists are joined, `env` and `resources` keys override, single values replace, `harness_args` lists are joined per harness, and `detection` uses its custom merge.
- **Security profile:** the stricter value wins, so a Local config cannot relax a Project config's `strict`. Refused entries still apply.
- **`extends`:** a Local config that sets it gets a warning and the key is ignored. Only the Project config decides whether the Global config applies. With `extends: none` in the Project config, the order is Project, then Local.
- **No Project config:** the Local config still applies (Global, then Local). The Project layer counts as empty.
- **Global-only keys:** `pi_packages` and `update_check` in a Local config are dropped with the same warning the Project config gets.
- **Relative playbook entries:** resolve against the project directory, the same as the Project config's.
- **Reporting:** `--verbose` names the layers actually applied, in order (for example `global + project + local`), instead of a single source label.
- **`aishell check`:** prints `Local config: <path>` only when the file exists, and warns when that file is not gitignored. aishell never edits `.gitignore`.
- **Docs:** add a Local config row to the configuration reference's file table, describe the three-layer order in the merge strategy section, add a short Local config section (stricter wins, `extends` ignored, global-only keys dropped, gitignore advice), and add a one-line pointer in the README.
- **No ADR:** this reuses the existing merge rules and is cheap to reverse. The glossary terms Global config, Project config and Local config are already in CONTEXT.md.

Assumed (refine, 2026-12-01):

- The Local config path comes from a `local-config-path` beside `project-config-path` in `aishell.util` (re-exported from `aishell.config` like the project path), so the alias logic stays in one place.
- `aishell.config` owns the layering: one private loader returns the merged config and the layers it applied; `load-config` keeps its signature and returns only the config, and a `config-layers` fn returns the layer vector (`[:global :project :local]` style) for `--verbose`. `config-source` (used only by `run.clj`'s verbose line) is replaced by it, so the label and the merge cannot drift apart. Depth: callers of `load-config` see no new parameter; the layering stays behind the existing seam.
- The Local layer reuses `load-yaml-config` (non-global path), which already warns on and drops `pi_packages`/`update_check` and leaves relative playbook entries unanchored for `playbook/resolve` to read against the project dir. `extends` is warned on and dissoc'd at the Local layer before `merge-configs` runs.
- The Local layer is applied by calling `merge-configs` with the Global+Project result as its first argument; with no other layer present it merges over `{}`.
- The verbose line reads `Loaded config from: global + project + local` (applied layers joined by ` + `), printed only when a config loaded, as today.
- `aishell check` uses `aishell.detection.gitignore/gitignored?` and warns only when it returns false, the convention `detection.core` follows (nil, not a git repo, gets no warning). The Local config line sits after the Project config line; no "No local config" line is printed.
- Invalid YAML in a Local config exits through `output/error` like the other two files.

Door sweep (refine, 2026-12-01). The project's landing docs leave every door-sweep slot empty.

- Rule: a Local config adds to the merged config but cannot relax the Security profile, cannot choose whether the Global config applies, and cannot set global-only keys; refused `docker_args`/`mounts` entries in it are refused like any other.
- Doors to the merged config: the three config files, all read through `config/load-config` (callers: `run.clj` x2, `vscode.clj` x2, `info.clj`, `cli.clj` x3, `check.clj`). `rg "config.yaml|load-yaml-config|parse-string" src` shows the other readers: `update_check.clj` reads only `~/.aishell/config.yaml`, `cli.clj` prune reads the Global config directly beside `load-config`, and the vscode/cli JSON parses are unrelated files. No door bypasses `load-config` for the project directory.
- Variants: the only merge of config layers is `merge-configs`; the Local layer goes through it, so no second merge exists to diverge.
- What the change reads from input: `config.local.yaml`, at the same trust as the Project config (a cloned repo can already commit either).
- Cost: one more file existence check and YAML parse per command; no new bound.
- 1 Trust: the Local config as much as the Project config, minus `extends` and the global-only keys. 2 Boundary: host YAML file into the merged config map in `aishell.config`. 3 Check lives in `aishell.config`'s load path. 4 Mechanism: the Local layer passes through `merge-configs`, whose `stricter-security-profile` cannot return the laxer value, and `extends` is removed before the merge, so the extends decision reads only the Project config. Refused entries are checked on the merged config by `docker-run/refused-entries` at launch and in `check`, so Local entries need no new check.
- Refused-case tests, red at the fixed point: a Local `security_profile: default` over a Project `strict` yields strict; a Local `extends: none` warns and the Global config still merges; Local `pi_packages`/`update_check` are dropped with a warning; a Local `docker_args: [--privileged]` shows in `refused-entries` of the loaded config.

## Notes

**2026-12-01T22:37:37.521500144Z**

config.local.yaml in the active project config dir merges over the Global and Project configs through merge-configs (stricter security_profile wins, extends warned and dropped, global-only keys dropped); --verbose names the applied layers; aishell check lists the Local config and warns when git tracks it or does not ignore it; CONFIGURATION.md, README and the architecture docs describe it.
