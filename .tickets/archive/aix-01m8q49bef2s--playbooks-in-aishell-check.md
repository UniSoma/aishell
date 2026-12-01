---
id: aix-01m8q49bef2s
title: Playbooks in aishell check
status: closed
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:02.579835243Z'
updated: '2026-12-01T01:08:33.006508167Z'
closed: '2026-12-01T01:08:33.006508167Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
- settled
acceptance:
- title: check lists each Playbook with source, pin or path, writable flag and selected Skills
  done: true
- title: An uncached pin shows "will fetch on start" and the check makes no network call
  done: true
- title: Playbook errors fail the check; warnings are shown
  done: true
- title: No Playbooks section when none are declared
  done: true
deps:
- aix-01m8q499wkem
- aix-01m8q49a95e8
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## Description

`aishell check` shows what a **Sandbox** will get from its **Playbooks**, without touching the network. Today `check` says nothing about Playbooks: their errors and warnings show only when a start refuses or prints them.

- When the merged config declares any `playbooks` entry, `check` prints a Playbooks section that renders the delivery plan `resolve` builds (no fetch). Each Playbook gets a line with its name, its source (folder path, or git URL and Playbook pin), whether it is writable, and its selected Skills. A git Playbook whose pin is not in the Playbook cache shows "will fetch on start" instead of Skills, and `check` runs no git and makes no network call.
- Every error in the plan (invalid entry or pin, missing folder, layout and name errors in folders and cached pins, filter naming a missing Skill, name and Skill collisions) is printed as a failure and fails the check, like a refused config entry. Every warning in the plan is printed as a warning and does not fail the check.
- With no `playbooks` entries, there is no Playbooks section and the output is as today.
- Docs: CONFIGURATION.md's `playbooks` section says what `aishell check` shows; one CHANGELOG entry.

Tests use temp folders, a temp home and `file://` URLs; no network, no Docker.

### Decisions

Carried from the epic (aix-01m8q3rdwhj4) and the earlier slices:

- `check` renders the plan from `aishell.playbook/resolve`, which reads the filesystem and the Playbook cache and never the network; `check` never calls `fetch!` or `prepare!`. The epic's `resolve` interface already lists each Playbook (name, source kind, source, pin or path, writable, selected Skills, cached or not) as part of the plan; this slice adds that list.
- Errors fail the check like other config errors; warnings are shown as warnings (epic, "`aishell check`").

Implementation (assumed):

- Writable flag: the plan as it stands has no writable Playbooks (`writable` is not a map key until aix-01m8q49ap7bd lands; it is an unknown-key error today), so every Playbook renders as read-only. `check` reads the flag from the plan entry's `:writable` key (absent means read-only), so the writable ticket only has to set that key in `resolve` for `check` to show "writable". This slice does not add `:writable` to the plan and does not touch aix-01m8q49ap7bd.
- `resolve` adds `:playbooks` to the plan: one map per Playbook after dedupe and naming, in entry order, `{:name :label :kind :source :pin :cached? :skills}`. `:source` is the absolute folder path or the git URL as written; `:pin` is the lowercased sha for git and absent for a folder; `:cached?` is true for a folder and for a git Playbook whose pin folder exists; `:skills` is the names of the Skills selected and delivered from it (empty when uncached). An entry that does not parse is not in `:playbooks`; its error stays in `:errors`. Every existing plan key is unchanged.
- `check` gains a private `check-playbooks` in `aishell.check` taking the merged config, the project folder, the home folder and the setup state (nil allowed). It returns nil without printing when the config's `playbooks` is not a non-empty list; otherwise it prints the section and returns `:fail` when the plan has errors. `run-check` calls it after the Mounts section, under a bold "Playbooks" header printed only when there are entries, and sets the critical failure on `:fail`.
- Output: one `:ok` line per Playbook, `<name>: <path> (read-only)` for a folder and `<name>: <url>#<sha> (read-only)` for git, then an indented line `Skills: a, b` (or `Skills: none` when the Playbook delivers none) or `will fetch on start` for an uncached pin; then one `:fail` line per plan error and one `:warn` line per plan warning, as the plan words them. The full sha is shown, as config writes it.
- Depth: `resolve` gains one key that the epic's interface already names; `check` stays a renderer with no Playbook rules of its own. `playbook.clj` (about 750 lines) stays under 1000.
- No door sweep: the slice adds no rule that refuses or allows; `check` reports the errors `resolve` already raises at start.
- No third-party workaround and no bound on a derived quantity.
- Tests: `playbook_test.clj`: `resolve` reports `:playbooks` for a folder Playbook with a filter, a cached git pin (a `file://` repo fetched in the test) and an uncached git pin (`:cached? false`, no Skills). `check_test.clj`, through `check-playbooks` with a temp home and project: a folder Playbook prints its name, path, "read-only" and its Skills; an uncached `file://` pin prints "will fetch on start" with `playbook/fetch!`, `playbook/prepare!` and `babashka.process/shell` redefined to throw, so any git or network attempt fails the test; a missing folder prints a failure and returns `:fail`; a Playbook without `skills/` prints the warning and does not return `:fail`; a config without `playbooks` prints nothing and returns nil. No test prints the docker argv or the host environment.
- Docs: one sentence or short paragraph in CONFIGURATION.md's `playbooks` section; README and HARNESSES.md are not touched. One CHANGELOG entry under Unreleased, Added.

## Notes

**2026-12-01T01:08:33.006508167Z**

aishell check lists each Playbook from the delivery plan (name, folder or URL and pin, read-only until writable Playbooks land, delivered Skills, or will fetch on start for an uncached pin) without git or network; plan errors fail the check, warnings show; no section without playbooks. resolve gains :playbooks. CONFIGURATION.md and CHANGELOG.
