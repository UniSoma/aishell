---
id: aix-01m9thvyhsah
title: Check config keys and YAML examples in the docs against config.clj
status: open
type: task
priority: 2
mode: afk
created: '2026-12-14T15:13:48.589596297Z'
updated: '2026-12-14T15:13:48.589596297Z'
parent: aix-01m9thvy4an9
tags:
- ready-for-agent
acceptance:
- title: A key added to config-fields without a doc entry fails the test
  done: false
- title: A doc entry for a key not in known-keys fails the test
  done: false
- title: A yaml block with an unknown or misshapen key fails the test
  done: false
- title: bb pre-commit passes
  done: false
deps:
- aix-01m9thvybqjj
---

## Description

Two tests, both run by bb pre-commit:
- Coverage both ways: aishell.config/known-keys equals the set of key entries under "Configuration Options" in docs/CONFIGURATION.md.
- Examples: every ```yaml block in README.md and docs/*.md parses and passes the same shape check real config files get (shape-problems in config.clj) with no errors or unknown-key warnings. A block that is deliberately not a config takes an explicit marker.
