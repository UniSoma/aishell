---
id: aix-01m8q49a95e8
title: Map entries, filters, names, collisions and warnings
status: open
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:01.405324973Z'
updated: '2026-11-30T21:03:01.616727556Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: Map form with source, ref, skills and name is accepted; unknown keys are refused
  done: false
- title: A filter naming a missing Skill stops the start
  done: false
- title: Duplicate Playbook names stop the start; names default to the folder or repo basename
  done: false
- title: Exact duplicates collapse and union their filters
  done: false
- title: Two Playbooks providing the same Skill name stop the start naming both
  done: false
- title: Hidden host ~/.agents mount and Harness-native name clash each produce a warning
  done: false
- title: CONFIGURATION.md documents the map form, filters, names, collisions and warnings
  done: false
deps:
- aix-01m8q4996myy
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## What to build

Users can write Playbooks in map form, pick Skills, name Playbooks, and get clear errors and warnings when entries clash.

- Map form `{source, ref, skills, name}` (`writable` arrives in a later ticket); unknown map keys are a config error.
- `skills:` filter selects Skills; a filter naming a Skill the Playbook doesn't contain stops the start.
- `name` defaults to the folder or repo basename; two Playbooks with the same name stop the start.
- Exact duplicates after the merge (same source and same pin or path) collapse into one; their `skills:` filters union, no filter meaning all.
- The same repository at two different pins counts as two Playbooks.
- Two Playbooks providing the same Skill name stop the start, naming both; the `skills:` filter resolves it.
- Warnings (start continues): a `mounts` entry covering host `~/.agents` or `~/.agents/skills` that no declared Playbook is ("hidden by Playbooks; declare it as a Playbook to keep those Skills"); a Playbook Skill sharing a name with one in an enabled Harness's own host skills folder, naming both paths.
- Docs: map form, filters, names, collision rules, warnings.