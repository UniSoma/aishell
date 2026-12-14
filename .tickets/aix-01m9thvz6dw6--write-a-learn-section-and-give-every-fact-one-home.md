---
id: aix-01m9thvz6dw6
title: Write a Learn section and give every fact one home
status: open
type: task
priority: 2
mode: hitl
created: '2026-12-14T15:13:49.249094340Z'
updated: '2026-12-14T15:13:49.249094340Z'
parent: aix-01m9thvy4an9
tags:
- needs-triage
acceptance:
- title: Every CONTEXT.md concept a user needs has one Learn heading
  done: false
- title: No concept is used before its home without a link
  done: false
- title: Auth steps, env var tables and multi-container usage each have one home
  done: false
- title: Style review run over the changed pages
  done: false
deps:
- aix-01m9thvyzxv2
---

## Description

Teach the CONTEXT.md concepts to a user in learning-graph order, problem first: why a sandbox -> Sandbox and Harness -> image layers (Foundation, Base, Project extension) -> config layers (Global, Project, Local) -> sessions (Owning, Attached) -> Security profile, Network mode, Refused entry -> Playbooks, Claude isolation. Depth a first reader can skip goes in <details> asides.

Then collapse repetition: README, HARNESSES.md and TROUBLESHOOTING.md link to Learn and Reference instead of restating auth steps, env var tables and multi-container usage. Quick start comes first in the README. ARCHITECTURE.md and DEVELOPMENT.md move under a contributor heading. Drop the stale "Last updated: v3.8.0" stamps. Use glossary terms (Harness, not agent; Sandbox, not container).

Open decision: where Learn lives (README, or docs/LEARN.md with a short README).
