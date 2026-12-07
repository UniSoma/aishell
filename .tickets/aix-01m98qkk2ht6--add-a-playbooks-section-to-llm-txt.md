---
id: aix-01m98qkk2ht6
title: Add a Playbooks section to llm.txt
status: open
type: task
priority: 2
mode: afk
created: '2026-12-07T17:07:46.384935831Z'
updated: '2026-12-07T17:07:46.384935831Z'
tags:
- needs-triage
---

## Description

`llm.txt` at the repo root is a single-file reference to aishell written for language models: what it is, how it works, installation, every command, configuration keys, environment variables, security and common workflows. A model reads it to learn how to drive aishell without the rest of the docs.

Its Configuration section names the Local config (`.aishell/config.local.yaml`) but says nothing about Playbooks: `playbooks` is missing from "All Configuration Keys" and from the list keys under "Config Inheritance", and the `aishell playbooks` commands are missing from "Commands".

### What the section should cover

- Folder Playbooks: a local folder holding `skills/<name>/SKILL.md`, mounted read-only and linked into `~/.agents/skills` for every enabled Harness.
- Git Playbooks: a `<url>#<sha>` entry pinned to the full 40-character commit sha, fetched on the host into `~/.aishell/cache/playbooks/`; the map form (`source`, `pin`, `skills`, `name`).
- `aishell playbooks pin <url> <ref>` and `aishell playbooks prune` (`--all`, `--yes`).
- Where `playbooks` can be set: global, project and Local config. The lists concatenate in that order; `extends: none` in the project config drops the global list and keeps the project and Local ones. Relative paths resolve against `~/.aishell/` in the global config and the project folder in the other two.
- Add `playbooks` to the list keys under "Config Inheritance".

### Source

`docs/CONFIGURATION.md#playbooks` is the source of truth; summarize it rather than restating it in full, as the rest of `llm.txt` does for other keys.
