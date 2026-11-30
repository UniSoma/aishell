---
id: aix-01m8q49bph3x
title: 'The aishell playbooks commands: pin and prune'
status: open
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:02.857363293Z'
updated: '2026-11-30T21:03:02.999879897Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: playbooks pin prints <url>#<sha> with the ref as a comment, resolving annotated tags; an unknown ref errors
  done: false
- title: pin neither edits config nor fetches
  done: false
- title: Every start stamps last use on the pins it mounts
  done: false
- title: prune removes pins unused for 30 days after confirmation, sparing declared and running-Sandbox pins
  done: false
- title: prune --all drops the age limit but still spares pins in use
  done: false
- title: Both commands appear in help and docs
  done: false
deps:
- aix-01m8q499wkem
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## What to build

A new `aishell playbooks` command group, mirroring `aishell volumes`, with two commands.

**`aishell playbooks pin <url> <ref>`**: resolves a tag or branch through `git ls-remote` on the host (annotated tags to their commit) and prints a ready-to-paste entry, `- <url>#<sha>  # <ref>`. It does not edit config and does not fetch. A ref that resolves to nothing is an error.

**`aishell playbooks prune [--all]`**: every start stamps last use on each cached pin it mounts. `prune` removes pins unused for 30 days, after listing them and asking for confirmation the way `volumes prune` does. It never removes a pin the current project's or the global config declares, or one a running Sandbox has mounted (read from Docker and passed to the selection as data). `--all` drops the age limit but still spares pins in use. Nothing prunes on its own.

- Docs: both commands in CONFIGURATION.md (or the CLI reference) and in the top-level help.