---
id: aix-01m98qkk2ht6
title: Add a Playbooks section to llm.txt
status: closed
type: task
priority: 2
mode: afk
created: '2026-12-07T17:07:46.384935831Z'
updated: '2026-12-07T18:06:31.912866995Z'
closed: '2026-12-07T18:06:31.912866995Z'
tags:
- needs-triage
- settled
acceptance:
- title: '`llm.txt` "All Configuration Keys" has a `playbooks` entry covering folder Playbooks (`skills/<name>/SKILL.md`, read-only, linked into `~/.agents/skills` for every enabled Harness), git Playbooks (`<url>#<sha>` with the full 40-character sha, fetched on the host into `~/.aishell/cache/playbooks/`) and the map form keys `source`, `pin`, `skills`, `name`'
  done: true
- title: 'The `playbooks` entry says it can be set in the global, project and Local config, that the lists concatenate in that order, that `extends: none` drops only the global list, and that relative paths resolve against `~/.aishell/` (global) or the project folder (project, Local)'
  done: true
- title: '`llm.txt` "Commands" documents `aishell playbooks pin <url> <ref>` and `aishell playbooks prune` with `--all` and `--yes`'
  done: true
- title: '`llm.txt` "Config Inheritance" names `playbooks` among the list keys that concatenate'
  done: true
- title: '`bb pre-commit` passes'
  done: true
---

## Description

`llm.txt` at the repo root is a single-file reference to aishell written for language models: what it is, how it works, installation, every command, configuration keys, environment variables, security and common workflows. A model reads it to learn how to drive aishell without the rest of the docs.

Today it names the Local config (`.aishell/config.local.yaml`) but says nothing about Playbooks: `playbooks` is missing from "All Configuration Keys" and from the list keys under "Config Inheritance", and the `aishell playbooks` commands are missing from "Commands". After this ticket a model reading only `llm.txt` can declare Playbooks and run the two commands.

### What the section covers

- Folder Playbooks: a local folder holding `skills/<name>/SKILL.md`, mounted read-only and linked into `~/.agents/skills` for every enabled Harness.
- Git Playbooks: a `<url>#<sha>` entry pinned to the full 40-character commit sha, fetched on the host into `~/.aishell/cache/playbooks/`; the map form (`source`, `pin`, `skills`, `name`).
- `aishell playbooks pin <url> <ref>` and `aishell playbooks prune` (`--all`, `--yes`).
- Where `playbooks` can be set: global, project and Local config. The lists concatenate in that order; `extends: none` in the project config drops the global list and keeps the project and Local ones. Relative paths resolve against `~/.aishell/` in the global config and the project folder in the other two.
- `playbooks` among the list keys under "Config Inheritance".

`docs/CONFIGURATION.md#playbooks` is the source of truth; summarize it rather than restating it in full, as the rest of `llm.txt` does for other keys. Where it is silent on the Local config, the code is the source (`config/load-layers`, `playbook/anchor-global-entries`, `playbook/entry-path`).

### Decisions

- The key goes in as `#### playbooks` at the end of "All Configuration Keys", after `detection`, in the shape the other keys use there: one-line purpose, a YAML example, then short bullets.
- The commands go in as `### playbooks` under "Commands", after `### volumes`, as a code block of the command lines with one comment each, then a short paragraph, matching `### volumes`.
- "Config Inheritance" adds `playbooks` to the "Lists" bullet and keeps the rest of that section's wording.
- Facts read in the code at 47420c3: `load-layers` merges global, project, then Local with `merge-configs`, and drops the global layer under the project's `extends: none`; `:playbooks` is in `merge-configs`' list keys; `anchor-global-entries` reads global relative entries against `~/.aishell/` and `entry-path` reads the others against the project folder; `cli.clj` `playbooks-prune-spec` has `--all` and `--yes` (`-y`).
- Doc only: no code or test changes; `bb pre-commit` is the gate.

Class sweep:

- Class: a config key or command aishell accepts that `llm.txt` does not document.
- Searches: the config schema keys in `src/aishell/config.clj` (`[:mounts` ... `[:playbooks`) against `grep -n "^#### " llm.txt`; the `merge-configs` list keys (`:mounts :ports :docker_args :pi_packages :claude_shared_paths :playbooks`) against the "Lists" bullet; `cli.clj` dispatch commands against `grep -n "^### " llm.txt`.
- Mechanism: a section per key, written from `docs/CONFIGURATION.md`.
- `playbooks` key, `playbooks` in the Lists bullet, `aishell playbooks` commands: in.
- `resources`, `security_profile`, `pi_packages`, `update_check`, `claude_shared_paths` keys, and `pi_packages`, `claude_shared_paths` in the Lists bullet: to file, as their own llm.txt ticket; each needs its own summary, outside this ticket's Playbooks scope.
- `docs/CONFIGURATION.md#playbooks` "Merge behavior" and its relative-path line name only the global and project configs: to file; the line is incomplete, not made false by this ticket.

## Notes

**2026-12-07T18:06:31.912866995Z**

llm.txt documents the playbooks key (folder and git Playbooks, map form, layers, relative paths), the aishell playbooks pin/prune commands, playbooks as a list key, and the Playbook cache path.
