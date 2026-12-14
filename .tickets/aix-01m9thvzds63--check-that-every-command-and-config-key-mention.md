---
id: aix-01m9thvzds63
title: Check that every command and config-key mention links to its entry
status: open
type: task
priority: 2
mode: afk
created: '2026-12-14T15:13:49.484942098Z'
updated: '2026-12-14T15:13:49.484942098Z'
parent: aix-01m9thvy4an9
acceptance:
- title: Unlinked mention fails the test
  done: false
- title: Entry without a Learn link fails the test
  done: false
- title: bb pre-commit passes
  done: false
deps:
- aix-01m9thvz6dw6
---

## Description

Cross-links check: in Learn and Guides, every inline-code mention of a command (`aishell <cmd>`) or config key links to its Reference entry; every Reference entry links to at least one Learn heading. Fails bb pre-commit.
