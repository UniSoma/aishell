---
id: aix-01m9thvyzxv2
title: Write a Reference entry for every command, Global flag and environment variable
status: open
type: task
priority: 2
mode: hitl
created: '2026-12-14T15:13:49.041003987Z'
updated: '2026-12-14T15:13:49.041003987Z'
parent: aix-01m9thvy4an9
tags:
- needs-triage
acceptance:
- title: Every command, Global flag and env var has exactly one entry
  done: false
- title: Coverage test fails on a missing or stale entry
  done: false
- title: README and CONFIGURATION.md link to entries instead of restating them
  done: false
deps:
- aix-01m9thvybqjj
---

## Description

Today commands are described across README Usage, CONFIGURATION.md ("Setup Options", "Update Command") and HARNESSES.md; no command has one entry. --json (cli.clj:37) is documented nowhere; volumes prune --yes only in TROUBLESHOOTING.md. Env var tables live in the README.

One entry per command (setup, update, upgrade, check, exec, ps, attach, vscode, volumes, info, the harness subcommands), per Global flag, and per environment variable, each linking to the concept behind it. Move setup/update out of CONFIGURATION.md and leave links behind.

Add a coverage check both ways against the dispatch in cli.clj, the global flag spec, and the harness descriptors' passthrough and fixed env vars.

Open decision: one docs/CLI.md plus docs/ENVIRONMENT.md, or another layout.
