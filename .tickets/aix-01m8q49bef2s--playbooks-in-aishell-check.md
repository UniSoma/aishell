---
id: aix-01m8q49bef2s
title: Playbooks in aishell check
status: open
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:02.579835243Z'
updated: '2026-11-30T21:03:02.735294389Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: check lists each Playbook with source, pin or path, writable flag and selected Skills
  done: false
- title: An uncached pin shows "will fetch on start" and the check makes no network call
  done: false
- title: Playbook errors fail the check; warnings are shown
  done: false
- title: No Playbooks section when none are declared
  done: false
deps:
- aix-01m8q499wkem
- aix-01m8q49a95e8
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## What to build

`aishell check` shows what a **Sandbox** will get from its **Playbooks**, without touching the network.

- A Playbooks section rendering the delivery plan from `resolve` (no fetch): each Playbook with source, pin or path, writable flag, and its selected Skills, or "will fetch on start" for an uncached pin.
- Layout and config errors fail the check like other config errors; warnings are shown as warnings.
- Nothing is shown when no Playbooks are declared.