---
id: aix-01m8qpzeteee
title: Deliver folder Playbook Skills through one root mount, linked inside the Sandbox
status: closed
type: task
priority: 2
mode: afk
created: '2026-12-01T02:29:41.326192768Z'
updated: '2026-12-01T15:55:43.142819352Z'
closed: '2026-12-01T15:55:43.142819352Z'
tags:
- ready-for-agent
- settled
acceptance:
- title: The docker argv for a folder Playbook holds no per-Skill host bind
  done: true
- title: Each folder Playbook gets exactly one read-only root bind at a container-only path
  done: true
- title: The entrypoint block links each selected Skill to ~/.agents/skills/<name> (entrypoint block test)
  done: true
- title: A link inside skills/ pointing at a host path outside the Playbook does not expose that path (test across resolve, argv and entrypoint fixtures)
  done: true
- title: The argv with no Playbook is unchanged
  done: true
- title: docs/CONFIGURATION.md recipe section states the guarantee
  done: true
- title: 'docs/adr/0014-playbooks-pinned-by-sha-and-delivered-through-agents-skills.md carries the approved amendment verbatim (Edits A and B and the new "## Amendment: folder Playbooks are delivered through one root bind" section, as quoted under ### Decisions)'
  done: true
- title: 'A Playbook name outside the Agent Skills name rule, given or default, folder or git, stops the start with an error naming the Playbook (refused-case tests: a name with /, : or .., a folder basename and a git basename outside the rule)'
  done: true
- title: A folder Playbook whose root lies inside a read-write mounts source gets a warning naming the Playbook and the mounts entry, and the start goes on; a mounts source equal to the root does not warn
  done: true
- title: docs/CONFIGURATION.md lists the Playbook name error and the read-write layout warning
  done: true
links:
- aix-01m8s420hahn
---

## Description

### Problem

The writable-Skills recipe (commit c1f8fed: a folder declared as a Playbook and also mounted read-write through `mounts`) lets an agent change links inside that Playbook's `skills/` on the host. Today each Skill is delivered as its own `-v <host skill folder>:~/.agents/skills/<name>:ro`, and Docker resolves each source path on the host when it mounts it.

That opens two holes:

- **Swap race.** An agent in a running Sandbox can replace a checked Skill folder with a link (for example to `~/.ssh`) between aishell's check and the `docker run` of a second Sandbox. The second Sandbox then gets that host folder mounted read-only.
- **Link at check time.** A link already present at check time, pointing at a folder outside the Playbook, is delivered too. Folder Playbooks get no containment check; git Playbooks do, through `contained-skills`.

Follow-up to the Playbooks epic aix-01m8q3rdwhj4 and ADR 0014 (docs/adr/0014-playbooks-pinned-by-sha-and-delivered-through-agents-skills.md), not a child of the epic.

### Behavior

When a start delivers Skills from a folder Playbook, aishell binds that Playbook's root folder once, read-only, at `/aishell/playbooks/<name>`, and binds no Skill folder of it on its own. The entrypoint links each selected Skill of that Playbook into `~/.agents/skills/<skill>`, pointing at `/aishell/playbooks/<name>/skills/<skill>`. Docker then resolves one host path per folder Playbook, and every link under `skills/` resolves inside the container, where a link to a host path that is not mounted dangles. Git Playbooks keep one read-only mount per Skill. A start with no Playbook Skills builds the same docker argv as today.

A Playbook whose name (given, or the folder's or repository's basename) breaks the Agent Skills name rule stops the start, and `aishell check` reports it as an error. A folder Playbook whose root lies inside a `mounts` source mounted read-write (a mount of a folder above it) gets a warning, and the start goes on.

### Decisions

- Deliver folder Playbooks through one read-only root bind per Playbook plus entrypoint links into `~/.agents/skills` ("(c)", user, 2026-12-01T02:29Z). Rejected: (b) a containment check on folder Playbooks alone, which closes the link-at-check case but not the swap race; (a) a docs note only.
- Folder Playbooks only: git Playbooks keep per-Skill mounts, since a pin's checkout is containment-checked and sits in the Playbook cache, which no Sandbox writes ("agree to all as recommended", user, 2026-12-01T12:45Z, decision 1; note of that date).
- Bind each folder Playbook's root, not its `skills/` folder, read-only at `/aishell/playbooks/<name>`, and have the entrypoint link each selected Skill into `~/.agents/skills`. Binding `skills/` alone leaves the swap race open, since in the writable recipe `skills/` sits inside the read-write mount (user, 2026-12-01T12:45Z, decision 2).
- When a folder Playbook's root lies inside a `mounts` source mounted read-write, warn and do not refuse (user, 2026-12-01T12:45Z, decision 3).
- Amend ADR 0014 in place, with wording the user approves before it is written (user, 2026-12-01T12:45Z, decision 4); the approved text follows.
- Amend ADR 0014 with this text, approved verbatim by the user ("all as recommended", user, 2026-12-01T14:45Z). Source: the Iris mandate report 2026-12-01-root-mount-land-and-env-docs-ticket-report.md, section "1) Proposed ADR 0014 amendment". If the land adds a containment check for folder Playbooks, the last bullet ("The start-time checks read the host folder...") is reworded to say such a Skill stops the start; no other wording changes.

  **Edit A, opening paragraph, second sentence.** Replace:

  > a container-only folder holding one mount per selected **Skill**, which hides whatever a host mount would otherwise put there.

  with:

  > a container-only folder holding one entry per selected **Skill** (a read-only mount for a git Playbook's Skill, a link into the Playbook's read-only root bind for a folder Playbook's), which hides whatever a host mount would otherwise put there.

  **Edit B, Consequences, the writable-Skills bullet.** Replace:

  > Edits made at the mount path show at once through the read-only per-Skill mounts.

  with:

  > Edits made at the mount path show at once through the Playbook's read-only root bind.

  **New section, appended at the end of the file** (quoted here so its `##` heading stays inside this ticket section):

  > ## Amendment: folder Playbooks are delivered through one root bind
  >
  > Each folder Playbook's root is bound once, read-only, at the container-only
  > path `/aishell/playbooks/<name>`, where `<name>` is the Playbook's name. The
  > entrypoint links each selected Skill into the aishell-owned folder:
  > `~/.agents/skills/<skill>` points at `/aishell/playbooks/<name>/skills/<skill>`.
  > Git Playbooks keep one read-only mount per Skill.
  >
  > The per-Skill mounts this replaces let a Sandbox reach host folders outside
  > any Playbook. Docker resolves each `-v` source on the host when it mounts it.
  > In the writable-Skills recipe above, an agent can change `skills/` on the
  > host, so:
  >
  > - **Swap race.** An agent in a running Sandbox replaces a checked Skill folder
  >   with a link, for example to `~/.ssh`, between aishell's check and the
  >   `docker run` of a second Sandbox. The second Sandbox gets that host folder.
  > - **Link at check time.** A Skill that is already a link to a folder outside
  >   the Playbook is delivered too. Git Playbooks reject this through their
  >   containment check; folder Playbooks had none.
  >
  > With one root bind, Docker resolves a single host path per Playbook, and every
  > link under `skills/` resolves inside the container. A link to a host path that
  > is not mounted dangles there instead of exposing that path.
  >
  > - **A containment check on folder Playbooks alone (rejected).** It closes the
  >   link at check time but not the swap race.
  > - **A documentation note only (rejected).** It leaves both holes open.
  > - **Bind `skills/` alone (rejected).** In the writable recipe, `skills/` lies
  >   inside the read-write mount, so an agent can still replace it with a link
  >   before the next start. The Playbook root is the mount itself, and an agent
  >   cannot replace it from inside.
  > - **Move git Playbooks to the same delivery (rejected).** A pin's checkout is
  >   containment-checked and sits in the Playbook cache, which no Sandbox writes,
  >   so per-Skill mounts are safe there.
  >
  > Consequences:
  >
  > - The whole Playbook folder is visible read-only at `/aishell/playbooks/<name>`,
  >   including Skills a `skills` list leaves out and files beside `skills/`. Only
  >   the selected Skills are linked into `~/.agents/skills`.
  > - A Playbook root that lies inside a `mounts` source mounted read-write (a
  >   mount of the folder above it, or of the whole home) can still be swapped
  >   from a running Sandbox. aishell warns about that layout and goes on with
  >   the start.
  > - Every folder Playbook Skill in `~/.agents/skills` is a link. Harnesses that
  >   read `~/.agents/skills` must follow a linked Skill folder: OpenCode does
  >   (host check 3), and so does Claude Code through its `--add-dir`
  >   `.claude/skills` link (host check 4).
  > - The start-time checks read the host folder. A Skill that is a link leading
  >   outside the Playbook passes them and shows as a dangling entry in the
  >   Sandbox.
- Refuse a Playbook name outside the Agent Skills name rule (lowercase a-z, 0-9 and `-`, the rule `agent-skills-name?` in `src/aishell/playbook.clj` already applies to Skill folder names). This covers the default name (the folder or repo basename) too, since the name becomes the path segment in `/aishell/playbooks/<name>` ("(1a)", user, 2026-12-01T15:30Z: "agree on the recommendations for aix-01m8qpzeteee"). Rejected: (b) refuse only names holding `/`, `:`, `,`, `.` or `..`; (c) an encoded or index-based path segment, which departs from the approved ADR text.
- The worktree `.git` hole (the project's `.git` file sits in the read-write project mount and `detect-worktree-git-dir` follows it, so an agent can point the next start's read-write git mount at a host repository outside the project) is filed as the separate bug aix-01m8s420hahn, outside this slice ("(2a)", user, 2026-12-01T15:30Z). Rejected: (b) bring it into this slice.
- Claude Code follows a Skill whose `~/.agents/skills` entry is a link into a read-only bind at `/aishell/playbooks/<name>` (host check 4 PASS, 2026-12-01T13:56Z), and OpenCode follows a linked Skill folder (host check 3 PASS, 2026-12-01T11:48Z). Both host checks are done, so landing needs no host step (user decision 5, 2026-12-01T12:45Z).

Assumed:

- The name rule is checked in `aishell.playbook/resolve`, on the name after the default is applied, through `agent-skills-name?`, and its error joins the plan's `:errors`. It applies to git Playbooks too, because their default name is the repository basename; this matches (1a). The error quotes a bad name the way `check-skill` quotes a bad folder name.
- `resolve`'s plan carries what the argv and the entrypoint need: for each folder Playbook with selected Skills, its name, its host root and its selected Skill names. Its `:skills` entries keep `:host-path`, so the start-time checks and the Harness clash warnings are unchanged.
- `build-playbook-args` in `aishell.docker.run` keeps the tmpfs at `~/.agents/skills` and the per-Skill `-v` for git Playbook Skills. It adds one `-v <root>:/aishell/playbooks/<name>:ro` per folder Playbook that has selected Skills, with the root as `resolve` wrote it (normalized, links not resolved).
- The start passes the links to the entrypoint in one env var, `AISHELL_PLAYBOOK_LINKS`, a space-separated list of `<name>/<skill>`. The name rule on both parts keeps the list free of spaces, `/` and `..` inside a part. The entrypoint block runs before the `AISHELL_CLAUDE_ADD_DIR` block, creates each link with `ln -sfn` and sets its owner with `chown -h`.
- No containment check is added for folder Playbooks. A Skill that is a link leading outside the Playbook passes the start-time checks and dangles in the Sandbox, as the amendment's last bullet says, so that bullet goes into the ADR verbatim.
- The read-write layout warning is computed in `resolve`: a `mounts` entry without a trailing `:ro` whose existing source is a strict ancestor of a folder Playbook's root, with paths compared after `fs/normalize`. A source equal to the root does not warn, because the root is the mount itself. The warning names the Playbook and the `mounts` entry.
- Tests: `test/aishell/playbook_test.clj` for the name rule and the warning, `test/aishell/docker/run_playbook_test.clj` for the argv, and `test/aishell/docker/templates_test.clj` for the entrypoint block. The no-exposure criterion is covered by a fixture with a link in `skills/` to a host folder outside the Playbook. It asserts that the argv carries no `-v` with that host path and that the entrypoint links point under `/aishell/playbooks/`.
- Order of side effects is unchanged: `resolve` and the errors come first, then the host folders, then `docker run`. A name error stops the start before anything is written on the host.

Door sweep (the slice adds a refusing rule and changes what a Playbook entry lets a Sandbox reach):

- Rule: a folder Playbook's Skills reach the Sandbox only through one read-only bind of the Playbook root at `/aishell/playbooks/<name>`, and a Playbook name outside the Agent Skills name rule stops the start.
- Doors to the asset (the host folders a Sandbox can see through a Playbook, and the `/aishell/playbooks` path): a map entry's `name`; the default name from a folder's basename; the default name from a git URL's basename; global and project configs, which both reach `playbook-of` (global entries through `anchor-global-entries`); `aishell check`, which runs the same `resolve`; Skill folder names (already held to the name rule by `check-skill`); links under `skills/`, which the root bind resolves inside the container. All are inside the slice. Refused-case tests: a map `name` holding `/`, `:` or `..`; a folder basename outside the rule (for example `My_Skills`); a git basename outside the rule; a link in `skills/` to a host folder outside the Playbook (no `-v` of that path).
- Variants (search `rg -n '"-v"|--mount' src/aishell`, which returns run.clj lines 103, 306, 417, 546, 582, 649, 663, 665, 727, 740 and 767, and pi.clj 77-78): `mounts` (103) and the project mount (727) take paths the user writes by design, under the `mounts` safeguards; the harness volume, harness config, allowlist, credential and VSCode mounts (306, 417, 546, 582, 649, 767, pi.clj) build paths from fixed components or env the user sets on the host, not from Playbook input; the git worktree common dir (740) is left out by the user's (2a) decision and filed as aix-01m8s420hahn.
- What the fix reads from untrusted input: the Playbook entries' `name` and source, the listing of `skills/` and the `mounts` entries (for the warning).
- Cost one caller can impose: one bind and one link per selected Skill, as today; the entries in config bound both.
- Trust: the host path the config declares, and a name that passes the rule. Nothing under `skills/` is trusted to name a host path.
- Boundary: host config, then the docker argv, then the container entrypoint.
- Where the check lives: `aishell.playbook/resolve` for the name and the warning; the bind in `build-playbook-args`.
- Mechanism: the root bind makes a link under `skills/` unable to reach an unmounted host path (a mechanism, not a check). The name rule is an allowlist check, which makes `/`, `:`, `,` and `..` in the path segment impossible.

Retired from the old ticket: the "Open for refine" list. Git Playbook delivery, the root versus `skills/` bind and the path, and the layout warning are settled by the 12:45Z decisions above, and the Claude link question by host check 4.

## Notes

**2026-12-01T02:29:41.499587641Z**

Dependency: host check 3 (wip/land/playbooks-host-check-3.sh: OpenCode follows a symlinked Skill folder in ~/.agents/skills) must PASS before this lands, since every Skill becomes a link. It needs Docker, so it runs on the host.

**2026-12-01T02:29:41.902188051Z**

Blocker: do not land until host check 3 (wip/land/playbooks-host-check-3.sh) reports PASS. If OpenCode does not follow a linked Skill folder, the entrypoint-link delivery fails for OpenCode and the decision must be revisited.

**2026-12-01T12:36:12.205980785Z**

2026-12-01: blocker cleared. Host check 3 (OpenCode follows a symlinked Skill folder in ~/.agents/skills) PASSED on the host at 2026-12-01T11:48Z: in the host batch (wip/land/playbooks-host-batch.sh --rebuild, aishell 4.6.0 from source at 2c5ebf0), OpenCode v2.4.3 listed a Skill linked with ln -s in the same session. The result is recorded on the archived epic aix-01m8q3rdwhj4 (note 2026-12-01T11:56Z). Host check 4 in that batch also showed Claude reads Playbook Skills through the --add-dir .claude/skills link (Claude init lists the Playbook Skill). The tmpfs at ~/.agents/skills now carries tmpfs-mode=1777 (2c5ebf0, aix-01m8rk6cdddk).

**2026-12-01T12:45:24.361870701Z**

2026-12-01T12:45Z the user settled the refine's open decisions ("agree to all as recommended"): (1) folder Playbooks only; git Playbooks keep per-Skill mounts (pins are containment-checked and never writable). (2) Bind each folder Playbook's root read-only at /aishell/playbooks/<name> and have the entrypoint link each selected Skill into ~/.agents/skills (binding skills/ alone leaves the swap race open, since in the writable recipe skills/ sits inside the read-write mount). (3) When a Playbook root lies inside a writable mounts source, warn and do not refuse. (4) Amend ADR 0014 in place, with wording the user approves before it is written. (5) Tag host-needed: a Claude check that it lists a Skill whose ~/.agents/skills entry is a link runs on the host before the land; Iris sends the script first so the ticket can land unattended once it passes. Next refine records these under ### Decisions.

**2026-12-01T14:42:45.928263628Z**

Host check 4 PASS (2026-12-01T13:56Z, host Linux x86_64, aishell 4.6.0 at a427669, Claude Code 2.1.333): Claude lists a Skill whose ~/.agents/skills entry is a link into a read-only bind at /aishell/playbooks/probe; the root bind is not writable; a host-absolute link inside skills/ is not readable in the Sandbox. Script: wip/land/playbooks-host-check-4.sh.

**2026-12-01T15:16:14.948230436Z**

2026-12-01: removed the host-needed tag. It covered host checks 3 and 4, which both passed (notes 2026-12-01T12:36Z and 14:42Z); decision (5) of 2026-12-01T12:45Z has the ticket land unattended once the host check passes.

**2026-12-01T15:55:42.727437253Z**

Proposed amendment (land, 2026-12-01): the read-write layout warning follows decision 3 and covers only `mounts` sources. A folder Playbook inside the project folder (always mounted read-write) or inside a read-write Harness config mount can also be replaced from a running Sandbox before the next start, and gets no warning. The project config sits in the same read-write mount, so an agent there can already add any `mounts` entry; widening the warning to the project and Harness config mounts is the user's call.

**2026-12-01T15:55:43.142819352Z**

Folder Playbooks are bound once, read-only, at /aishell/playbooks/<name>, and the entrypoint links each selected Skill into ~/.agents/skills, so a link under skills/ cannot reach an unmounted host folder; git Playbooks keep per-Skill mounts. Playbook names (given or default) must follow the Agent Skills name rule; a folder Playbook inside a read-write mounts source warns. ADR 0014 carries the approved amendment verbatim.
