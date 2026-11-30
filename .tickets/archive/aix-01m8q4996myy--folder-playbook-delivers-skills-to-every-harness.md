---
id: aix-01m8q4996myy
title: Folder Playbook delivers Skills to every Harness
status: closed
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:00.308811748Z'
updated: '2026-11-30T23:18:50.097050065Z'
closed: '2026-11-30T23:06:50.055397212Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
- settled
acceptance:
- title: A folder Playbook's Skills appear under ~/.agents/skills in the docker argv as read-only per-Skill mounts
  done: true
- title: Claude Code launch argv and shell alias argv both carry --add-dir when the plan has Skills, and stay byte-identical to each other
  done: true
- title: With no playbooks key the docker argv is byte-identical to today's
  done: true
- title: 'Global and project playbooks lists concatenate; extends: none replaces'
  done: true
- title: Host-check commands for checks 1 and 2 are given to the user and their results recorded on the ticket
  done: true
- title: CONFIGURATION.md and HARNESSES.md document folder Playbooks
  done: true
- title: A missing folder stops the start naming the Playbook; missing SKILL.md and missing or mismatched name each stop it naming the Skill
  done: true
- title: With Skills and a mounts bind covering ~/.agents/skills whose host folder lacks it, aishell creates the missing folders on the host, owned by the user, before the start; nothing is created with no Skills or when skills/ exists; if a folder cannot be created the start stops naming the path
  done: true
- title: The entrypoint creates the Claude --add-dir folder and its .claude/skills symlink to ~/.agents/skills from the env var aishell passes
  done: true
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## Description

A user lists a local folder in `playbooks:` (project or global config) and, on the next start, every enabled **Harness** in the **Sandbox** sees that folder's **Skills**. This is the tracer bullet: it builds the `aishell.playbook` module (`resolve` → delivery plan) and wires the plan into the docker argv and into Claude Code's launch argv.

- `playbooks` is a known config key holding a list; global and project lists concatenate under `extends: global`, the project list replaces under `extends: none`.
- A string entry with no `#` is a folder path: relative to the project folder in the project config, to `~/.aishell/` in the global config, `~` expanded.
- Layout: `skills/<name>/SKILL.md`, one level deep, no manifest. The Skill's `SKILL.md` must carry a `name` equal to its folder.
- Errors stop the start, naming the Playbook and the Skill: missing folder, Skill folder without `SKILL.md`, `name` missing or not matching the folder.
- When the plan has Skills: a container-only folder at `~/.agents/skills` (hiding any host-mounted `~/.agents/skills`), one read-only mount per Skill inside it; a container-only `--add-dir` folder for Claude Code whose `.claude/skills` is a symlink to `~/.agents/skills`; Claude Code's launch argv gains `--add-dir <folder>` in both the container launch and the shell alias.
- Every start path that builds the docker argv gets the same Playbook mounts and the same refusals: `aishell <harness>` and bare `aishell`, `aishell exec`, and the `vscode` Sandbox. `aishell attach` joins a running Sandbox and adds nothing.
- With Skills and a `mounts` bind that covers `~/.agents/skills` but whose host folder lacks it, aishell creates the missing host folders, owned by the user, before the start.
- No Playbooks: argv byte-identical to today's.
- Nothing else is written to host Harness config folders or the project.
- Docs: CONFIGURATION.md Playbooks section (folder entries, layout, naming rule); HARNESSES.md note on how each Harness sees Playbook Skills.

See ADR 0014 and the skill-discovery research document on the epic.

### Decisions

Carried from the user's answers:

- When the plan has Skills and a `mounts` entry binds a host folder that covers `~/.agents/skills` but lacks it, aishell creates the missing folders on the host, owned by the user, before the start. Evidence: the host check 1 note below ("2. (a)", user, 2026-11-30T21:27Z).
- This covers any `mounts` entry whose bind covers `~/.agents/skills`, such as a bind of the whole home, not only an exact `~/.agents` target ("1. (b) 2. (b) 3. (b)", user, 2026-11-30T22:13Z).
- The entrypoint creates the container-only Claude `--add-dir` folder and its `.claude/skills` symlink to `~/.agents/skills`, from an env var aishell passes. The entrypoint change triggers a one-time Foundation rebuild on upgrade, which is accepted. Rejected: a host-written symlink folder under `~/.aishell` (on native Windows, creating a symlink needs Developer Mode or admin, and Docker Desktop's translation is unverified); a second container-only folder with the same per-Skill mounts (host check 2 passed, so it is not needed) ("1. (b) 2. (b) 3. (b)", user, 2026-11-30T22:13Z).
- The host folders are created only when the plan has Skills; with no Skills nothing changes (story 28). A read-only bind is handled too, since `:ro` only limits the container. If a folder cannot be created, the start stops naming the path ("go ahead", user, 2026-11-30T22:15Z).
- Host checks 1 and 2 ran before this slice and are recorded as notes below; check 2 passed ("go ahead", user, 2026-11-30T22:15Z).
- The rerun of host check 1 cases B, D and E (`wip/land/playbooks-host-check-1.sh`) against the built feature moved to the epic's close, so this ticket lands without a host check ("agree with (a)", user, 2026-11-30T22:43Z).

Implementation (assumed):

- New namespace `aishell.playbook` owns every Playbook rule. Its interface for this slice is `resolve`: merged config, project folder, home folder → plan `{:playbooks [...] :skills [{:playbook :name :host-path}] :errors [...] :host-dirs [...]}`. It reads the filesystem only and returns data; it writes nothing and exits nothing. Later tickets (git, map entries, check, prune) extend the same plan. Depth: one call hides entry parsing, path resolution, layout and name validation and the covering-bind computation.
- `build-docker-args-internal` (`aishell.docker.run`) calls `playbook/resolve` right after `check-refused-entries!` and before any host write, and stops through `output/error` on the first plan error, naming the Playbook and the Skill. This follows the existing "refuse before anything below creates host config paths" order and makes run, exec and vscode refuse alike because they share that builder.
- Then it creates each `:host-dirs` path with `fs/create-dirs`, beside the existing host pre-creation (`ensure-harness-config-paths!`, `ensure-allowlist-source!`). A failure stops through `output/error` naming the path. A folder created before a later failure stays; it is an empty, user-owned folder, the one residue story 27 allows.
- Covering bind: for each `mounts` entry whose host source exists (`build-mount-args` already skips missing ones), the container target comes from the same rules `build-mount-args` uses (`parse-mount-string`, Windows source-only under `/home/developer`), with a trailing `:ro`/`:rw` option stripped. Of the binds whose target is `<container home>/.agents/skills` or one of its ancestors, the deepest one is used, as Docker does. Its host path is the source joined with the remaining relative path; `:host-dirs` holds it only when it is missing. Results: a bind of `~/.agents` with no `skills/` → creates `~/.agents/skills`; a bind of the whole home with no `~/.agents` → creates `~/.agents/skills`; binds of both home and `~/.agents` → the `~/.agents` bind is used; a bind of `~/.agents/skills` itself or a bind under it → nothing created; no covering bind → nothing created. Two starts at once both run `create-dirs`, which succeeds when the folder already exists.
- Docker argv (in `aishell.docker.run`, after the config `mounts`): `--mount type=tmpfs,destination=<container home>/.agents/skills`, then one `-v <host skill path>:<container home>/.agents/skills/<name>:ro` per Skill, then `-e AISHELL_CLAUDE_ADD_DIR=/aishell/claude-playbooks` when Claude is enabled. Nothing is added when the plan has no Skills.
- The entrypoint, when `AISHELL_CLAUDE_ADD_DIR` is set, creates that folder and `<folder>/.claude/skills` as a symlink to `$HOME/.agents/skills`, owned by the Sandbox user. A `templates_test.clj` test checks the rendered entrypoint text for this block.
- The Claude descriptor gains a presence-based capability `:add-dir-flag "--add-dir"`. `harness/launch-argv` takes one more runtime input, `:playbook-dir`, and places `--add-dir=<dir>` (one token, since Claude Code's `--add-dir` takes several values and a separate value would swallow the next argument; corrected 2026-11-30T23:17Z, user approved: item 2 of "1. (a) 2. yes 3. yes", user, 2026-11-30T23:17Z) after the fixed prefix and before `harness_args` defaults when the descriptor has the capability and the value is non-nil. The branch lives in the interpreter that owns argv, so callers never test which Harness needs it, and the container launch and the alias stay byte-identical by construction. `run.clj`'s `container-command` and `build-harness-alias-env-args` both pass `/aishell/claude-playbooks` when the plan has Skills, else nil.
- `run.clj` calls `playbook/resolve` a second time for the launch argv; a Playbook edited between the two reads during one start can at worst leave `--add-dir` pointing at a folder with fewer Skills. `aishell exec` runs the user's argv as given, so it gets the mounts but no `--add-dir`.
- `SKILL.md` frontmatter is read with clj-yaml, already used by `aishell.config`. A file with no frontmatter counts as `name` missing.
- `playbooks` joins `known-keys`, the "Valid keys" warning text and `merge-configs`'s `list-keys`; `extends: none` already returns the project config alone.
- Tests: `aishell.playbook` through `resolve` with temp folders; `run_test.clj` for the argv (temp-HOME `with-redefs` fixtures, and a byte-identity test with no `playbooks` key); `harness_test.clj` and the existing alias-argv byte-identity test for `--add-dir`; `config_test.clj` for the merge.
- Depth checks: `resolve` passes the depth check (large behaviour, one call); no seam with one adapter is added (`aishell.playbook` is a module, not a protocol); the `--add-dir` branch sits in the argv interpreter that owns the concept; `run.clj` stays under 1000 lines (836 today), so locality passes.

Door sweep (the slice adds refuse rules and a host write; `docs/agents/landing.md` leaves the project slots empty):

- Rule: a Playbook's Skills reach the Sandbox only when its folder exists and each `skills/<name>/` holds a `SKILL.md` whose `name` equals `<name>`; otherwise the start stops. Host writes happen only for the missing folders of the deepest bind covering `~/.agents/skills`, and only when the plan has Skills.
- Doors: `aishell <harness>`/bare `aishell` (`run.clj` → `build-docker-args`), `aishell exec` (`build-docker-args-for-exec`), the `vscode` Sandbox (`vscode.clj` → `build-docker-args`). All three reach `build-docker-args-internal`. `aishell attach` uses `docker exec` on a running Sandbox and builds no mounts. `aishell check` reporting Playbooks is aix-01m8q49bef2s.
- Variants (search `rg -n 'create-dirs|mkdir' src`: `cli.clj`, `vscode.clj`, `util.clj`, entrypoint; search `rg -n 'SKILL|skills' src`: only `run.clj:411`, the Claude share allowlist): the `mounts` key warns and skips a missing source instead of stopping, which is its documented contract, while Playbooks stop by epic story 23. The host `~/.claude/skills` mount is a Harness's own config folder, which ADR 0014 keeps Playbooks out of; its name clash warning is story 40, aix-01m8q49a95e8. Both stay out of the slice.
- Read from untrusted input: `playbooks` entries, `mounts` entries, `skills/` folder names, each `SKILL.md`'s frontmatter `name`. A `:` in a Skill folder name gives a `-v` spec with too many fields, which Docker refuses at `docker run`; no mount different from the plan can be built. Name charset rules belong to aix-01m8q49a95e8.
- Cost one caller can cause: one directory listing per Playbook and one `SKILL.md` read per Skill per start, linear in the user's own Skill count. Host writes: at most one `create-dirs` chain per start. The slice bounds no asset.
- 1. Trusted: the merged config and the host filesystem as read at start; `SKILL.md` content beyond `name` is not read. 2. Boundary: host filesystem to container through bind mounts, plus the host folder creation under a user bind. 3. The check lives in `playbook/resolve` and the stop in `build-docker-args-internal`, before any host write. 4. Mechanism: the plan lists only validated Skills, and the argv is built from the plan alone in the one builder all doors share, so no door can mount an unvalidated Skill. The host write creates exactly the path Docker would otherwise create as root.
- Refused-case tests, written first: missing folder stops naming the Playbook; Skill folder without `SKILL.md`, without `name`, and with a mismatched `name` each stop naming the Skill; each asserts that `output/error` is called with that message and that no argv is returned. One test sends a missing folder through `build-docker-args-for-exec`. Host write: a regular file where a covering folder must go stops naming the path; no Skills creates nothing (regression); an existing `skills/` creates nothing (regression).

## Notes

**2026-11-30T21:19:36.778678685Z**

2026-11-30T21:19Z host check 1 (wip/land/playbooks-host-check-1.sh, run by the user on the host). Host-side results: host ~/.agents bind with skills/ present plus tmpfs or anonymous ~/.agents/skills and per-Skill mounts: host unchanged (cases A, C, F, F read-only). Host ~/.agents WITHOUT skills/: Docker creates an empty skills/ in the host folder (cases B tmpfs, D anon). Host ~/.agents read-only WITHOUT skills/: docker run fails, "make mountpoint .../.agents/skills: read-only file system" (case E). Control G (no inner mount) leaves skills/probe-a and skills/probe-b on the host, so the check detects residue. The in-container lines showed Permission denied on /home/developer (script runs --user without the entrypoint), which does not affect the host-side reading. Verdict: the no-residue claim holds only when host ~/.agents already has skills/.

**2026-11-30T21:22:23.263790747Z**

2026-11-30T21:22Z host check 2 (wip/land/playbooks-host-check-2.sh, run by the user on the host, harness volume aishell-harness-3307a4f294cb): PASS. The stream-json init event listed both aishell-probe-control (plain project .claude/skills) and aishell-probe-addir (reached only through an --add-dir folder whose .claude/skills is a symlink to a tmpfs ~/.agents/skills holding a read-only per-Skill bind mount); the model reply listed both. The symlink design stands; the second-folder fallback is not needed.

**2026-11-30T23:01:55.302443753Z**

Proposed amendment (land, 2026-11-30): the Decision line on harness/launch-argv says it places "--add-dir <dir>"; the code emits one token, "--add-dir=<dir>", because Claude Code declares --add-dir <directories...> (variadic) and a separate value would swallow the user's prompt or subcommand (cold skeptic finding, commander parse of claude 2.1.333). Position and condition are as the Decision states.

**2026-11-30T23:06:50.055397212Z**

Folder Playbooks deliver Skills to every Harness: aishell.playbook/resolve, read-only per-Skill mounts in a tmpfs ~/.agents/skills, Claude --add-dir=<folder> via the registry and entrypoint, user-owned host folders under a covering bind, config merge, docs and CHANGELOG.
