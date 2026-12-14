---
id: aix-01m9thvy4an9
title: Bring the user docs to the perfect-docs target
status: open
type: epic
priority: 2
mode: hitl
created: '2026-12-14T15:13:48.158073147Z'
updated: '2026-12-14T15:13:48.158073147Z'
links:
- aix-01m61f50zynt
---

## Description

The user docs (README.md, docs/CONFIGURATION.md, HARNESSES.md, TROUBLESHOOTING.md, HERDR.md, llm.txt) measured against the perfect-docs skill: quick start, Learn, Guides, Reference; one home per fact; checks that keep the docs true to the code. aishell is a CLI, so its exports are commands, Global flags, config.yaml keys and environment variables.

Findings (audit attached as a document):
- No Learn section. The concepts live only in CONTEXT.md, which is agent-facing.
- Config Reference is complete: all 15 known-keys have a heading in CONFIGURATION.md. Unchecked.
- No command Reference. --json is undocumented; volumes prune --yes appears only in TROUBLESHOOTING.md.
- Facts repeated in up to four files (harness auth, env vars, multi-container); llm.txt is a fourth hand-kept copy.
- None of the five automated checks exists. One broken link: HARNESSES.md:1012 -> ENVIRONMENT.md.

The children land in dependency order; checks first, so the restructure runs under them.
