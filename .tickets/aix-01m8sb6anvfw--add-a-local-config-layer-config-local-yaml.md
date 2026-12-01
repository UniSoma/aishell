---
id: aix-01m8sb6anvfw
title: 'Add a Local config layer: config.local.yaml'
status: open
type: feature
priority: 2
mode: afk
created: '2026-12-01T17:42:12.410521737Z'
updated: '2026-12-01T17:42:12.410521737Z'
tags:
- ready-for-agent
acceptance:
- title: A config.local.yaml in the active project config dir merges over global and project config with the existing per-key rules
  done: false
- title: A Local config security_profile cannot relax a stricter Global or Project value
  done: false
- title: extends in a Local config warns and is ignored; the Project config's extends still governs the Global config
  done: false
- title: A Local config applies when no Project config exists
  done: false
- title: pi_packages and update_check in a Local config are dropped with a warning
  done: false
- title: Under the .sandbox alias the file is read from .sandbox/config.local.yaml
  done: false
- title: --verbose names the applied layers in order
  done: false
- title: aishell check lists the Local config only when present and warns when it is not gitignored
  done: false
- title: CONFIGURATION.md and README describe the Local config
  done: false
- title: Tests cover the merge order, stricter-wins, ignored extends, local-without-project, and dropped global-only keys; bb pre-commit passes
  done: false
---

## Description

One user's uncommitted aishell configuration for one project, layered over the Global config and Project config, the way `.claude/settings.local.json` works for Claude Code. Today a user who wants personal settings for one project has to gitignore the Project config itself, which this repo does.

When a project's active config directory (`.aishell/` or its `.sandbox/` alias) contains `config.local.yaml`, aishell applies it on top of the Global and Project configs. Every command that loads config sees the result: launching a harness, `check`, `info`, vscode, and the rest.

## Design

Decisions settled in a /grill-with-docs session:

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
- **No ADR:** this reuses the existing merge rules and is cheap to reverse.

The glossary terms Global config, Project config and Local config are in CONTEXT.md.
