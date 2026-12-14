---
id: aix-01m9thvzmj9z
title: Decide whether llm.txt is generated from the docs or removed
status: open
type: task
priority: 3
mode: hitl
created: '2026-12-14T15:13:49.701267178Z'
updated: '2026-12-14T15:13:49.701267178Z'
parent: aix-01m9thvy4an9
tags:
- needs-triage
acceptance:
- title: llm.txt is generated or gone
  done: false
deps:
- aix-01m9thvz6dw6
---

## Description

llm.txt is a 710-line hand-kept fourth copy of the docs (it says Version: 4.1.0 while the docs say v3.8.0). After the restructure, either generate it from the docs in the release build or delete it.
