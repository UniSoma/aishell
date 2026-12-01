---
id: aix-01m8q49a95e8
title: Map entries, filters, names, collisions and warnings
status: closed
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:01.405324973Z'
updated: '2026-12-01T00:08:55.981317076Z'
closed: '2026-11-30T23:45:45.341402249Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
- settled
acceptance:
- title: A filter naming a missing Skill stops the start
  done: true
- title: Duplicate Playbook names stop the start; names default to the folder or repo basename
  done: true
- title: Exact duplicates collapse and union their filters
  done: true
- title: Two Playbooks providing the same Skill name stop the start naming both
  done: true
- title: Hidden host ~/.agents mount and Harness-native name clash each produce a warning
  done: true
- title: CONFIGURATION.md documents the map form, filters, names, collisions and warnings
  done: true
- title: While the plan has Skills, a mounts entry whose container target is exactly ~/.agents/skills is dropped from the docker argv and the start prints a warning naming it
  done: true
- title: A Playbook folder with no skills/ folder prints a warning naming the Playbook and the start continues
  done: true
- title: 'Map form with source, pin, skills and name is accepted; unknown keys, ref among them, are refused (amended 2026-12-01T00:08Z, user approved: "1. (b)")'
  done: true
deps:
- aix-01m8q4996myy
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## Description

A user can write a `playbooks:` entry as a map, pick some of a Playbook's **Skills**, name a Playbook, and get a clear stop or warning when entries clash. Today `aishell.playbook/resolve` reads only string entries (`url#sha` or a folder path) and skips every map entry with no message; it delivers every Skill of every Playbook, checks no names, and warns about nothing.

- Map form `{source, pin, skills, name}`. `source` is a git URL or a folder path; `pin` is the **Playbook pin**. `{source: X, pin: Y}` means what the string `X#Y` means, and `{source: X}` means what the string `X` means. A map key other than those four (`writable` included, which arrives in aix-01m8q49ap7bd, and `ref`, the key's earlier name) stops the start, naming the Playbook and the key (amended 2026-12-01T00:08Z, user approved: "1. (b)").
- `skills:` lists the Skills to take from the Playbook. A name in the filter that is not a Skill folder of that Playbook stops the start, naming the Playbook and the Skill. With no filter, every Skill is taken.
- Every Playbook has a name: `name` when given, else the basename of the folder or of the repository URL (`.git` dropped). Two Playbooks with the same name stop the start, naming both.
- Exact duplicates after the global and project merge (same folder, or same URL and same pin) collapse into one Playbook. Their `skills:` filters union; an entry with no filter takes every Skill. The same repository at two different pins is two Playbooks.
- Two Playbooks providing the same Skill name stop the start, naming both Playbooks and the Skill; a `skills:` filter resolves it.
- Warnings, after which the start continues:
  - while the plan has Skills, a `mounts` entry whose container target is exactly `~/.agents/skills` is left out of the docker argv, and a warning names that entry;
  - while the plan has Skills, a `mounts` entry that covers `~/.agents/skills` and would show a host `skills` folder there, when no declared Playbook is that folder's parent: "hidden by Playbooks; declare it as a Playbook to keep those Skills", naming the entry and the host folder;
  - a delivered Skill whose name is also a Skill folder in an enabled **Harness**'s own host skills folder, naming both paths;
  - a Playbook whose folder (a local folder or a cached git checkout) has no `skills/` folder delivers nothing, and a warning names the Playbook.
- Every start path that builds the docker argv (`aishell <harness>` and bare `aishell`, `aishell exec`, the `vscode` Sandbox) stops and warns alike.
- Docs: CONFIGURATION.md's `playbooks` section covers the map form, filters, names, duplicates, collision rules and the warnings; CHANGELOG entry.

Tests use temp folders and local `file://` repos; no network, no Docker.

### Decisions

Recorded user answers (commit 3b721d6):

- While the plan has Skills, a `mounts` entry whose container target is exactly `~/.agents/skills` is dropped from the docker argv and the start prints a warning naming that entry, because aishell owns `~/.agents/skills` (ADR 0014). Without the drop, Docker likely refuses the start with "Duplicate mount point", since the aishell tmpfs targets the same path. The epic's close runs a host check that confirms whether Docker refuses; the drop ships either way. Item 1, option (a) ("1. (a) 2. yes 3. yes", user, 2026-11-30T23:17Z).
- A Playbook folder with no `skills/` folder delivers nothing; the start continues and prints a warning naming the Playbook. Item 3 ("1. (a) 2. yes 3. yes", user, 2026-11-30T23:17Z).
- Map entries (`{source ...}`), which the folder slice (aix-01m8q4996myy) skips with no message, work from this ticket on. Item 3 ("1. (a) 2. yes 3. yes", user, 2026-11-30T23:17Z).

Carried from the epic (aix-01m8q3rdwhj4) and the earlier slices:

- `aishell.playbook` owns every Playbook rule. Dedupe, names, filters and collisions are decided in `resolve`, after the merge; the start order stays in `prepare!` (resolve, refuse on errors, fetch, resolve again), called once from `build-docker-args-internal`.
- Refusals are plan `:errors`, stopped by `output/error` in `build-docker-args-internal`, not `config/validate-config`, which only warns (the git slice's precedent).
- Every Skill mount stays read-only; `writable` and `/aishell/playbooks/<name>/skills` are aix-01m8q49ap7bd. The `aishell check` rendering of names, filters and warnings is aix-01m8q49bef2s.

Implementation (assumed):

- A map entry becomes the string it stands for before any other rule runs: with `pin`, `source#pin`; without, `source`. A map whose `source` is missing, blank or not a string, or whose `source` already holds a `#` while `pin` is given, is an error naming the entry. `{source, pin}` always means `source#pin`: no rule tells a folder from a local git URL, so a bad pair fails at the pin check or the fetch (amended 2026-11-30T23:51Z, user approved). The pin rules of the git slice then apply to `pin` unchanged. An entry that is neither a string nor a map (number, list, null) is an error, per the epic's "invalid entry". The map key is `pin`, not `ref`; an old `ref` key is an unknown key like any other (amended 2026-12-01T00:08Z, user approved: "1. (b)").
- `anchor-global-entries` anchors a global map entry's relative folder `source` against `~/.aishell` as it does a string entry.
- `skills` must be a list of strings and `name` a non-blank string, else an error naming the entry. `skills: []` takes no Skills. Name characters are not checked here; aix-01m8q49ap7bd builds paths from names and checks them.
- A filter matches Skill folder names (directories directly under `skills/`, dot-folders skipped). Only selected Skill folders get the layout checks; an unselected broken Skill does not stop the start. For an uncached git pin the filter is checked on the second `resolve`, after the fetch.
- Default name: a folder Playbook's resolved absolute path's basename (`~/.agents` gives `.agents`); a git Playbook's URL with any trailing `/` and `.git` removed, then the part after the last `/` or `:` (`git@host:team/playbook.git` gives `playbook`). Names compare exactly, after dedupe. Two pins of one repository with default names therefore stop on the duplicate name until one is named.
- Duplicate identity: a folder Playbook by its resolved absolute path; a git Playbook by URL as written plus lowercased pin, the same key as the cache. The first entry's position, `name` and spelling are kept; a later duplicate whose explicit `name` differs from the first entry's name (explicit or default) is a duplicate-name error naming both, not a collapse; one with the same name collapses (amended 2026-11-30T23:51Z, user approved). Union of filters: nil when either filter is nil, else the distinct names in first-seen order.
- Plan shape: `resolve` adds `:warnings` (strings, in rule order) and `:dropped-mounts` (the `mounts` entries as written whose cleaned container target is exactly `~/.agents/skills`, read as `covering-binds` reads them, empty without Skills). `:host-dirs` is computed over the mounts that remain. Each `:skills` item keeps its `:playbook` entry and gains the Playbook name as `:playbook-name`, since `:name` already holds the Skill name (amended 2026-11-30T23:51Z, user approved).
- `build-docker-args-internal` removes `:dropped-mounts` from `(:mounts config)` before `build-mount-args`, and prints each plan warning with `output/warn` after the plan has no errors and before the argv is built. A mount target below `~/.agents/skills` (deeper than exact) is left as it is.
- Hidden-mount warning: for the deepest bind covering `~/.agents/skills` among the remaining mounts, the host folder Docker would show there must exist and its parent must not equal any declared folder Playbook's resolved path; a missing folder (the one `:host-dirs` creates) gives no warning. A dropped exact-target entry gets only its drop warning, which names the entry. Results over the set: `~/.agents` mounted and `~/.agents` declared, no warning; `~/.agents` mounted, not declared, `~/.agents/skills` present, warning; the whole home mounted at `~`, same reading; `~/.agents` mounted with no `skills` folder, no warning.
- Harness-native clash: each harness descriptor gains `:skills-path`, home-relative, beside `:config-paths`: Claude Code `.claude/skills`, OpenCode `.config/opencode/skills`, Codex CLI `.codex/skills`, GitHub Copilot CLI `.copilot/skills`, Gemini CLI `.gemini/skills`, Pi `.pi/agent/skills`, omp `.omp/agent/skills` (from the epic's Harness skill discovery document; omp's path confirmed in its `discovery/builtin.ts`, "User-level scan from ~/.omp/agent/skills/"). Only each Harness's own folder counts, not the other tools' folders it also reads. For each enabled Harness and each delivered Skill, a host `<home>/<skills-path>/<name>` that exists gives one warning naming the Playbook Skill's host path and that path. Two enabled Harnesses with a clash give two warnings.
- `resolve` and `prepare!` take the setup state as a fourth argument, from which the enabled Harnesses are read through `aishell.harness`; `build-docker-args-internal` and `run.clj` pass the state they hold, and tests that need no clash pass nil.
- Every error and warning names the Playbook by its entry as written (a map entry by its `source`, with its `name` when given), and the Skill when one is at fault.
- The no-`skills/` warning covers a cached git checkout as well as a local folder: both are the folder a Playbook resolves to. A missing folder stays the existing error.
- Docs: CONFIGURATION.md's `playbooks` section changes its type to "List of strings or maps" and gains the map form, filters, names, duplicate and collision rules, and the four warnings; HARNESSES.md is not touched here. CHANGELOG gets one entry.
- Tests: `aishell.playbook` through `resolve` with temp folders and a temp home: a map entry equals its string form; an unknown key (`ref` among them), a non-map non-string entry, `source#` plus `pin`, and a bad `skills` value each give an error naming the entry (amended 2026-12-01T00:08Z, user approved: "1. (b)"); a filter selects and a missing filter name errors; default names for a folder, an https URL and an scp-style URL; duplicate names error naming both; exact duplicates collapse with unioned filters (nil wins); two pins of one repo with names are two Playbooks; a Skill collision errors naming both Playbooks and is resolved by a filter; each warning case listed above, including no warning for a declared `~/.agents` and none without Skills; the clash warning with a stub state enabling one Harness. `run_playbook_test.clj` sends an exact `~/.agents/skills` mount through `build-docker-args` (no `-v` for it, warning printed) and a map-entry error through `build-docker-args-for-exec` (refused). Runtime checks stub `run/host-env`; no test prints the docker argv or the environment.
- Depth: no new module or seam. `resolve` stays the one deep function; the new rules are private helpers behind it, and the plan gains two keys its one caller reads. `:skills-path` is registry data, the registry's documented home for harness-dependent behavior. Locality: `playbook.clj` is 387 lines and holds one concept, Playbooks; this slice keeps it under 1000. The state argument is input data, not a mode flag.
- No door sweep: the slice adds no access or ingress rule. Its refusals are validation of the user's own config, which the epic treats as trusted (story 52), and no new value builds a host path, cache path or git argv: a map entry is rewritten to the string form, whose pin and path rules the earlier slices already swept; `skills` names only select among existing folders; `name` is compared, not used in a path.
- No third-party workaround and no bound on a derived quantity.

## Notes

**2026-11-30T23:45:45.099142664Z**

Proposed amendment (land, 2026-11-30): code kept to the Decisions except where they could not be read without a new design; wording to follow. (1) "whose ref is given on a folder-looking source, is an error" is not implemented: no rule in the code tells a folder from a local git URL (git accepts local paths), so {source, ref} always means source#ref and a bad pair fails at the pin check or the fetch. Proposed: drop that clause. (2) Each :skills item carries the Playbook name as :playbook-name, since :name already holds the Skill name; aix-01m8q49ap7bd and aix-01m8q49bef2s read :playbook-name. (3) A later duplicate whose explicit name differs from the first entry's name (explicit or default) is an error naming both; same name collapses.

**2026-11-30T23:45:45.341402249Z**

Playbook map entries {source, ref, skills, name}, skills filters, Playbook names, collapse of entries for one Playbook, Skill-name collisions, and warnings (no skills/, exact ~/.agents/skills mount left out, hidden host ~/.agents/skills, Harness-native Skill clash); docs and CHANGELOG.

**2026-11-30T23:51:52.734704719Z**

2026-11-30T23:51Z: the user confirmed the three amendment notes (ref-on-folder-source clause dropped, Skill items carry :playbook-name, a later duplicate with a differing explicit name is an error): "4. yes"

**2026-11-30T23:51:52.875249946Z**

2026-11-30T23:51Z: the user chose to rename the map key ref to pin ("1. (b)"); done in a follow-up commit after aix-01m8q49bph3x lands.
