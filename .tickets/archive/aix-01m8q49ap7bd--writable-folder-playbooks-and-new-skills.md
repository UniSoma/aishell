---
id: aix-01m8q49ap7bd
title: Writable folder Playbooks and new Skills
status: closed
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:01.822572628Z'
updated: '2026-12-01T01:48:50.188221732Z'
closed: '2026-12-01T01:48:50.188221732Z'
parent: aix-01m8q3rdwhj4
tags:
- wontfix
acceptance:
- title: 'writable: true mounts each Skill whose real path lies inside its Playbook''s real skills/ folder read-write; on a git Playbook it is refused'
  done: false
- title: Writable skills/ folders are mounted at /aishell/playbooks/<name>/skills/ and listed in AISHELL_PLAYBOOKS_WRITABLE
  done: false
- title: ~/.agents/skills is writable by the Sandbox user so ln -s works
  done: false
- title: Writable wins over read-only when duplicates collapse
  done: false
- title: CONFIGURATION.md documents writable Playbooks, the env var, the ln -s bridge and the ~/.agents migration
  done: false
- title: With no bind covering ~/.agents, ~/.agents inside the Sandbox is owned by the Sandbox user
  done: false
- title: A writable Playbook's Skill whose real path lies outside its own Playbook's real skills/ folder (a link to a cache Skill, another Playbook's Skill or a Harness host skills folder) mounts :ro
  done: false
- title: A writable Playbook whose name holds / or :, or is . or .., is refused, naming the Playbook
  done: false
- title: aishell check shows a writable Playbook as writable
  done: false
- title: A writable Playbook whose skills/ is a link, is not directly under its real root, or lies in the Playbook cache is delivered read-only with a warning naming it; every Playbook mount passes a real path resolved once
  done: false
- title: The project mount counts as covering ~/.agents for owned-dirs, and a failed chown in the entrypoint warns instead of stopping the start
  done: false
deps:
- aix-01m8q49a95e8
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## Description







A user marks a folder Playbook writable so agents can edit its **Skills** and create new ones from inside the **Sandbox**; the motivating case is declaring host `~/.agents` as a global writable Playbook. Today a map entry with `writable` is refused as an unknown key, every Skill is mounted read-only inside the container-only `~/.agents/skills`, and Docker leaves `~/.agents` owned by root when no bind covers it.

- `writable: true` in map form, folder Playbooks only; on a git Playbook (a `pin` key or a `#` in `source`) it is a config error that names the Playbook and stops the start. `writable` takes `true` or `false`; anything else is an error.
- Each Skill of a writable Playbook whose real path lies inside that Playbook's real `skills/` folder is mounted read-write; edits reach the host. A Skill reached through a link to anywhere else (a cached pin, another Playbook, a Harness's host skills folder) is mounted read-only. Git Playbook Skills stay read-only.
- A writable Playbook keeps its read-write mounts only when its `skills/` is a real folder (not a link) directly under the Playbook's real root and outside the Playbook cache. Otherwise it is delivered read-only, with a warning naming it. Every Playbook mount passes the real path, resolved once at the start.
- A writable Playbook whose name holds `/` or `:`, or is `.` or `..`, is a config error that names the Playbook and stops the start.
- The writable Playbook's whole `skills/` folder is also mounted read-write at `/aishell/playbooks/<name>/skills/`, `<name>` being the Playbook's name; `AISHELL_PLAYBOOKS_WRITABLE` lists those paths.
- The container-only `~/.agents/skills` is writable by the Sandbox user, so a new Skill can be linked in with `ln -s /aishell/playbooks/<name>/skills/<new> ~/.agents/skills/<new>` and used in the same session; it is mounted normally from the next start. When no bind covers `~/.agents`, `~/.agents` itself is owned by the Sandbox user.
- A linked Skill that breaks the layout rules is caught (and refuses) at the next start, by the layout checks every folder Skill already gets.
- The project mount counts as a bind covering `~/.agents`, so a host folder is never made Sandbox-user owned through it. A `chown` the entrypoint cannot make prints a warning naming the folder and the start goes on.
- When duplicates collapse, writable wins over read-only.
- `aishell check` shows a writable Playbook as writable.
- Docs: writable Playbooks, the env var, the `ln -s` bridge, migrating host `~/.agents` to a global Playbook; CHANGELOG entry.

Tests use temp folders and the existing argv fixtures; no Docker.

### Decisions

Carried from the earlier refine (both still needed):

- Host check 3 (`wip/land/playbooks-host-check-3.sh`: OpenCode follows a symlinked Skill folder; needs a harness volume with OpenCode) moved to the epic's close, so this ticket lands without a host check. If it fails, OpenCode sees linked Skills only after the next start; that is documented, not fixed ("agree with (a)", user, 2026-11-30T22:43Z).
- When no bind covers `~/.agents`, Docker creates it inside the Sandbox as the parent of the `~/.agents/skills` tmpfs, owned by root; aishell makes it owned by the Sandbox user. Item 3 ("1. (a) 2. yes 3. yes", user, 2026-11-30T23:17Z).

Carried from the epic (aix-01m8q3rdwhj4): the map form is `{source, pin, skills, writable, name}` (story 5 and Entry forms, amended 2026-12-01T00:08Z, user approved: "1. (b)"); dedupe makes writable win; Playbook mounts are never Refused entries ("declaring one means trusting it"). CONTEXT.md and ADR 0014 are not touched: ADR 0014 already names writable folder Playbooks and the `ln -s` bridge.

Implementation (assumed):

- `aishell.playbook` owns the rules. `writable` joins `map-keys` and the unknown-key message ("a map entry takes source, pin, skills, writable and name"). `entry-spec` checks it is a boolean when present; `playbook-of` refuses `writable true` once the spec is known to be git, so both git spellings are caught, with "Playbook <label>: writable applies only to folder Playbooks; a git Playbook is always read-only". `writable: false` on a git Playbook is accepted (it is the default). Only the folder branch of `playbook-of` sets `:writable`, so no git Skill can carry it.
- `dedupe-playbooks` ORs `:writable` of collapsed entries, beside the filter union.
- The plan gains: `:writable` on each `:skills` entry; `:writable-folders`, one `{:playbook :name :host-path <path>/skills :target /aishell/playbooks/<name>/skills}` per writable Playbook whose `skills/` folder exists, in entry order; and `:owned-dirs`, the container folders the entrypoint makes owned by the Sandbox user: `~/.agents/skills` always, plus `~/.agents` when no kept `mounts` bind has a container path of `~/.agents` or an ancestor of it (read with `covering-binds`, so a dropped `~/.agents/skills` bind does not count). All three are empty when the plan has no Skills: with no Skills aishell starts exactly as before (CONFIGURATION.md), so a writable Playbook with an empty `skills/` gets no mount and its first Skill is made on the host. A writable Playbook with no `skills/` keeps today's warning and gets no writable mount: creating it would be a host write the docs and ADR 0014 rule out.
- `build-playbook-args` mounts a Skill with `:rw` dropped (`-v src:target`) when `:writable`, and adds one `-v <host skills>:<target>` per writable folder after the Skill mounts, through `normalize-mount-source` like the others. `AISHELL_PLAYBOOKS_WRITABLE` holds the targets joined with `:` (PATH-style), set only when there is at least one; `AISHELL_PLAYBOOK_OWNED_DIRS` holds `:owned-dirs` joined with `:`. Both go beside `AISHELL_CLAUDE_ADD_DIR`, after config `env`, so config cannot override them. With no writable Playbook there is no writable mount and no `AISHELL_PLAYBOOKS_WRITABLE`; with no Playbook Skills the argv is unchanged (amended 2026-12-01T00:54Z, user approved: "All as recommended.").
- The entrypoint gains a block beside the `AISHELL_CLAUDE_ADD_DIR` one: for each folder in `AISHELL_PLAYBOOK_OWNED_DIRS` that exists, `chown -h "$USER_ID:$GROUP_ID"` on that folder alone, never `-R` (read-write Skill mounts sit inside `~/.agents/skills`, and a recursive chown would change host files). This makes `~/.agents/skills` Sandbox-user owned without relying on Docker's tmpfs default mode.
- Playbook names reach the path as they are, as Skill folder names already do; a writable Playbook's name is held to the name rule settled below (amended 2026-12-01T00:54Z, user approved: "All as recommended."). Names are unique (aix-01m8q49a95e8), so the writable paths are too.
- Docs: CONFIGURATION.md's `playbooks` section gains writable Playbooks (map key, folders only, what is mounted where, edits reaching the host), `AISHELL_PLAYBOOKS_WRITABLE`, the `ln -s` bridge (same session; mounted normally from the next start; a broken link refuses at the next start; OpenCode may see it only after the next start), and migrating a host `~/.agents` mount to a global writable Playbook (`- source: ~/.agents` with `writable: true` in `~/.aishell/config.yaml`). The map-form line in the section adds `writable`. One CHANGELOG entry. HARNESSES.md is not touched.
- Tests: `playbook_test.clj`: the two `unknown key writable` cases become: writable on a git map entry with `pin` and with `#` in source is refused (refused-case tests, written first); a non-boolean `writable` is refused; a writable folder marks its Skills `:writable` and lists its `:writable-folders`; a duplicate with one writable entry is writable; a writable Playbook with no `skills/` warns and has no writable folder; `:owned-dirs` with no bind, with a `~/.agents` bind, with a home bind, and with a dropped `~/.agents/skills` bind. `run_playbook_test.clj`: writable Skill mounts carry no `:ro`, the writable `skills/` mount and both env vars appear, a git Skill stays `:ro`, and a plan with no writable Playbook gives the same argv as before. `templates_test.clj`: the owned-dirs block run with a temp home leaves a file inside an owned folder untouched (no recursion) and does nothing without the env var. Runtime checks stub `run/host-env` and `playbook`'s host env; no test prints the docker argv or the environment.
- Depth: no new public function. `resolve`'s plan gains three keys, each one rule `aishell.playbook` already owns (writability, the mounts it implies, which folders `~/.agents` covering leaves root-owned); `aishell.docker.run` only renders them, as it renders `:skills` today. The bind-coverage reading stays in one place (`covering-binds`).
- Door sweep. Rule: a git Playbook is never mounted writable, so the **Playbook cache** stays an exact copy of the pin. Doors to the same asset: (1) a map entry with `pin` and `writable: true` — inside, refused-case test; (2) a map entry whose `source` holds `#` with `writable: true` — inside, refused-case test; (3) a global config map entry, anchored by `anchor-global-entries` (anchoring skips sources with `#`, so it reaches the same check) — inside, covered by (1)/(2) through `resolve`; (4) duplicates collapsing — writable is ORed only among entries that each passed the check, and git entries never carry `:writable`; (5) a folder entry, or a `mounts` entry, that points into `~/.aishell/cache/playbooks/` — a writable folder entry whose `skills/` lies in the cache is delivered read-only by the rule settled 2026-12-01T01:22Z below; a read-only entry or a `mounts` entry stays out: the user names that folder outright, and the epic's Trust decision ("declaring one means trusting it") leaves the user's own config unchecked. Not an ingress rule or a fault fix, so no variant search. The fix reads only the merged config. Cost: one mount per writable Playbook, bounded by the config. Design fields: (1) trusts the merged config, per the epic's Trust decision; (2) the boundary is the host folder entering the Sandbox through a bind mount; (3) the check lives in `playbook-of`, inside `resolve`, before any mount is built; (4) mechanism: `:writable` is set only on the folder branch of `playbook-of`, so a git Skill is rendered `:ro` even if the check were bypassed.
- No third-party workaround; no bound on a derived quantity.

Assumed (refine --auto, 2026-12-01, reconcile after 75f17d8):

- `aishell check` (75f17d8) already renders "(writable)" from a `:writable` key on each `resolve` `:playbooks` entry and reads absent as read-only; CONFIGURATION.md and the CHANGELOG already say `check` shows whether a Playbook is writable. This ticket sets `:writable true` on the `:playbooks` entry of each writable folder Playbook after duplicates collapse, and drops the "until writable Playbooks land" sentence from `check`'s docstring. No other `check` change. Test in `check_test.clj`: a writable folder Playbook prints "(writable)".
- The name rule below is checked on each Playbook after duplicates collapse and names are set, where the Playbook's final name and `:writable` are both known, not only in `playbook-of`: a read-only entry with an explicit bad name collapsing with a writable entry of the same folder ends writable under that name and is refused too. The error still names the Playbook and stops the start. Door sweep for the name rule: (a) explicit `name` on a writable map entry — inside, refused-case test per form; (b) a name derived from the folder — inside, the same check reads the final name; (c) a global config entry — inside through `resolve`; (d) duplicates collapsing (read-only bad name + writable twin) — inside, refused-case test; (e) git Playbooks — cannot be writable, so out by the git rule. Design fields: trusts the merged config; boundary is the `-v` target and the `:`-joined env var; the check sits in `resolve` before any mount is built.

Settled by the user ("All as recommended.", user, 2026-12-01T00:54Z), on the two questions found while landing on 2026-12-01:

- A Skill of a writable Playbook is mounted read-write only when its real path lies inside its own Playbook's real `skills/` folder; otherwise it is mounted read-only. So a symlink made in a writable `skills/` (by an agent or on the host) to a Skill of a cached pin, of another Playbook or of a Harness's own host skills folder still works, but its target is mounted `:ro`, and a git Playbook is never mounted writable. No new error. The check sits in `aishell.playbook`, on the folder branch that sets `:writable`, comparing `fs/real-path` of the Skill with that of its Playbook's `skills/`. Refused-case tests, written first: a link in a writable `skills/` to a cache Skill, to another Playbook's Skill and to a Harness host skills folder each mounts `:ro`. Door sweep door (6), a symlink inside a writable `skills/`: inside, by this check.
- A writable Playbook whose name holds `/` or `:`, or is `.` or `..` as the whole name, is refused: a config error that names the Playbook and stops the start, checked in `playbook-of` beside the git check. Such a name would escape `/aishell/playbooks/`, collide (`a` and `a/`) or break `-v` and the `:`-joined `AISHELL_PLAYBOOKS_WRITABLE`. This replaces "this slice adds no new name rule" for writable Playbooks; a read-only Playbook's name reaches no path, so it keeps today's rules. Refused-case tests: each of the four name forms on a writable folder Playbook is refused, naming it.

Settled by the user ("agree with both", user, 2026-12-01T01:22Z), on the two questions the cold skeptic found while landing on 2026-12-01T01:20Z (each the recommended option (a)):

- A writable Playbook keeps its read-write mounts only when its `skills/` is a real folder (not a symlink) directly under the Playbook's real root and outside the **Playbook cache** (`~/.aishell/cache/playbooks/`). Otherwise the Playbook is delivered read-only (its Skills `:ro`, no `/aishell/playbooks/<name>/skills` mount, not listed in `AISHELL_PLAYBOOKS_WRITABLE`, not shown writable by `aishell check`) with a warning naming the Playbook; no new error. The check sits in `aishell.playbook`, on the folder branch that sets `:writable`, so a `skills -> <pin>`, `skills -> ~/.claude/skills`, `skills -> /var/run` link, or a Playbook root that is itself inside the cache, keeps every mount read-only. Every Playbook mount (Skill mounts and the writable `skills/` mount) passes the real path resolved once in `resolve`, so Docker does not follow a link swapped in after the check. Refused-case tests, written first: a writable Playbook whose `skills/` links to a cache pin, to a Harness host skills folder and to an arbitrary host folder each mounts `:ro` with no writable mount and warns naming it; a writable Playbook whose root lies in the cache is delivered read-only; mounts carry real paths. Door sweep door (7), a link at or above `skills/`: inside, by this check.
- `:owned-dirs` counts the project mount as a covering bind: when the project folder's container path is `~/.agents` or an ancestor of it, `~/.agents` is left out (no `chown` of a host folder through the project mount). The entrypoint's owned-dirs block turns a failed `chown -h` into a warning naming the folder instead of stopping the start under `set -e`. Tests: `:owned-dirs` with the project folder at `~` and at `~/.agents` leaves out `~/.agents`; the entrypoint block with a `chown` that fails warns and carries on.

Assumed (refine --auto, 2026-12-01T01:25Z, after c28280c):

- Door sweep, further doors for links an agent can make in a writable host folder, read against the rule settled 2026-12-01T01:22Z: (7) `skills/` itself a link (to a pin, a Harness skills folder or any host folder) — inside, delivered read-only, refused-case tests above; (8) the Playbook root a link into the cache — inside: the real root lies in the cache, so its `skills/` does too and it is delivered read-only, refused-case test; (9) the Playbook root a link to a folder outside the cache whose `skills/` is a real folder — out: it mounts the same folder a config entry naming that folder outright would, which the Trust decision leaves unchecked, and the mount carries the real path, so a later swap of the link does not move it; (10) a link inside a Skill folder or deeper — not a door: Docker resolves it inside the Sandbox, never on the host; (11) a link an agent puts in the container-only `~/.agents/skills` — not a door: it is gone at the next start, and mounts come only from the declared Playbooks.
- The read-only fallback is decided in `resolve` after duplicates collapse, on the Playbook's real root, so the Skill mounts, `:writable-folders`, `AISHELL_PLAYBOOKS_WRITABLE` and the `check` "(writable)" mark all read one `:writable`. A Playbook delivered read-only this way is still held to the writable name rule only if it stays writable (its `:writable` is false after the fallback).
- The project mount's container path is the project folder on Unix and `/workspace` on Windows (`aishell.docker.run`); `:owned-dirs` reads it from `resolve`'s project folder through `util/container-home`'s rule, beside `covering-binds`.
- The entrypoint warning goes to stderr as "aishell: cannot make <folder> owned by the Sandbox user; skipping" and the block never fails the start.

Open (land, 2026-12-01T01:35Z), found by the cold skeptic; needs the user. Real paths resolved once do not stop a swap made after the check. A writable Skill folder (`skills/<own>`) and a writable Playbook's `skills/` sit in folders the Sandbox can write, and Docker follows a link in a bind source when the container starts. An agent in a running Sandbox A that loops `mv own own.d; ln -s / own; …; mv own.d own` inside `/aishell/playbooks/<name>/skills` gets host `/` mounted read-write at `~/.agents/skills/own` in Sandbox B when the user starts B and Docker mounts in the moment the link is there. The same race reaches read-only Skills that sit under a writable or project-local `skills/` (a read-only leak; already true today for folder Playbooks inside the project). The Docker half is reasoned, not run (no Docker in the sandbox); the check-time half was reproduced against `resolve` (77 of 2628 calls marked a cache Skill writable) and is fixed in the saved patch: Skills are listed from, and compared with, the `skills/` real path resolved once. The settled rule ("All Playbook mounts pass real paths resolved once") does not cover a swap after resolution.

Options:
- (a) Recommended. A writable Playbook's Skills are not bind sources of their own: aishell mounts only its `skills/` folder at `/aishell/playbooks/<name>/skills`, and the entrypoint links each of its Skills into `~/.agents/skills` (the `ln -s` bridge the docs already describe). Criterion 1 becomes "delivers each Skill read-write through the writable `skills/` mount". Cost: OpenCode following a linked Skill folder (host check 3) then decides whether OpenCode sees writable Skills at all, so the check gates this ticket instead of being a doc note. The `skills/` bind source stays open to the same race when the Playbook root lies under the project folder or another read-write bind; closing that too would deliver such a writable Playbook read-only, keeping the global `~/.agents` case.
- (b) Keep per-Skill mounts and accept the race under the epic's Trust decision ("declaring one means trusting it"); narrow the CONFIGURATION.md claim to "aishell checks the real paths at the start; a link swapped in between that check and Docker's mount is not caught".
- (c) Writable Playbooks get only the `/aishell/playbooks/<name>/skills` mount; their Skills in `~/.agents/skills` stay `:ro` mounts, edited through the writable path. The race still leaks read-only.


## Notes

**2026-12-01T00:16:51.944034361Z**

Proposed amendment (land, 2026-12-01): the Decision line 'No writable Playbook gives the argv of today' cannot hold beside the :owned-dirs Decision and the sixth criterion: AISHELL_PLAYBOOK_OWNED_DIRS goes in whenever the plan has Skills, writable or not, so ~/.agents/skills (and an uncovered ~/.agents) is owned by the Sandbox user. The line should read: with no writable Playbook there is no writable mount and no AISHELL_PLAYBOOKS_WRITABLE; with no Playbook Skills the argv is that of today. The code keeps to the :owned-dirs Decision.

**2026-12-01T00:22:59.095401762Z**

Set aside (land, 2026-12-01): the work is saved in wip/land/land-aix-01m8q49ap7bd.patch (apply with git apply on 5c689cf or later). Every acceptance criterion passed its focused tests and the full suite was green (402 tests), but the cold skeptic found a door the sweep missed: a symlink an agent makes in a writable skills/ gets its target mounted read-write at the next start. The fix picks between designs, so it is written under Decisions as an open decision. A second question for the user: Playbook names reach /aishell/playbooks/<name>/skills unchecked, so a name holding / or : (or . or ..) escapes the root, collides (a and a/) or breaks -v and the :-joined AISHELL_PLAYBOOKS_WRITABLE; the Decision 'adds no new name rule' rests on names being like Skill folder names, which cannot hold /. Options: refuse such names for a writable Playbook (recommended), or keep the Decision. Proposed CONTEXT.md draft: wip/land/land-aix-01m8q49ap7bd-CONTEXT.md.draft.

**2026-12-01T00:22:59.492915946Z**

amendment stop on: writable: true mounts each Skill read-write; on a git Playbook it is refused

**2026-12-01T01:10:33.857348488Z**

2026-12-01T01:10Z: status reset to open by the coordinator to resume the set-aside land through refine --auto

**2026-12-01T01:20:02.305715444Z**

Set aside (land, 2026-12-01T01:20Z): the work is saved in wip/land/land-aix-01m8q49ap7bd.patch (made on 0819230; the earlier patch is kept as wip/land/land-aix-01m8q49ap7bd.5c689cf.patch). It adds the two settled rules (Skills whose real path lies outside their Playbook's real skills/ mount :ro; unsafe writable names are refused, checked after duplicates collapse) and shows writable Playbooks in aishell check. Every criterion passed its focused tests (playbook 46, check 24, run-playbook 12, templates 3) and clj-kondo was clean. The cold skeptic found that a skills/ folder which is itself a link moves the read-write mounts to its target (the Playbook cache, a Harness skills folder, or any host folder such as /var/run). That is a security finding against added lines and the fix picks between designs, so it is written under Decisions as an open decision.

**2026-12-01T01:34:58.934458634Z**

Set aside (land, 2026-12-01T01:35Z): the work is saved in wip/land/land-aix-01m8q49ap7bd.patch (made on b13105a; the previous patch is kept as wip/land/land-aix-01m8q49ap7bd.0819230.patch). It adds the read-only fallback for a writable Playbook whose skills/ is a link, is not directly under its real root or lies in the Playbook cache; real paths for every Playbook mount, with Skills listed from and compared with the skills/ real path resolved once; the project mount as a covering bind for owned-dirs; a warning instead of a stop when the entrypoint chown fails; and the docs/ARCHITECTURE.md row. Focused tests passed (playbook 49, run-playbook 13, templates 4, check 24, run 50) and clj-kondo was clean. The cold skeptic found that a Skill folder in a writable skills/ can be swapped for a link after the check, and Docker then mounts the link's target read-write in the next Sandbox. That is a security finding against added lines and the fix picks between designs, so it is written under Decisions as an open decision.

**2026-12-01T01:48:49.754570531Z**

Closed as wontfix by the user's decision (2026-12-01T01:48Z): "go with this and let's support colon-in-a-skill-name". Three land runs each found a security hole made by links an agent can create in a writable host folder (a Skill link, `skills/` itself a link, a link swapped in after the check), so writable folder Playbooks are dropped. The replacement recipe is a read-only folder Playbook plus a read-write `mounts` entry of the same host folder, with new Skills linked into `~/.agents/skills` by `ln -s`; it is filed as its own ticket under aix-01m8q3rdwhj4, together with Skill names holding `:`.

The last land attempt is kept in `wip/land/land-aix-01m8q49ap7bd.patch` (git-ignored), with earlier rounds in `wip/land/land-aix-01m8q49ap7bd.0819230.patch` and `.5c689cf.patch`. Of this ticket's `ln -s` bridge and `~/.agents` ownership fold, the recipe needs only a `~/.agents/skills` the Sandbox user can write to; the container-only tmpfs there is created with Docker's default mode 1777 (`build-playbook-args` in src/aishell/docker/run.clj sets no tmpfs-mode), so nothing of the fold carries over.

**2026-12-01T01:48:50.188221732Z**

wontfix: writable folder Playbooks dropped by the user's decision (2026-12-01T01:48Z); replaced by a read-only folder Playbook plus a read-write mounts entry of the same folder.
