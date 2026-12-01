---
id: aix-01m8qpzeteee
title: Deliver folder Playbook Skills through one root mount, linked inside the Sandbox
status: open
type: task
priority: 2
mode: afk
created: '2026-12-01T02:29:41.326192768Z'
updated: '2026-12-01T14:42:45.928263628Z'
tags:
- ready-for-agent
- host-needed
acceptance:
- title: The docker argv for a folder Playbook holds no per-Skill host bind
  done: false
- title: Each folder Playbook gets exactly one read-only root bind at a container-only path
  done: false
- title: The entrypoint block links each selected Skill to ~/.agents/skills/<name> (entrypoint block test)
  done: false
- title: A link inside skills/ pointing at a host path outside the Playbook does not expose that path (test across resolve, argv and entrypoint fixtures)
  done: false
- title: The argv with no Playbook is unchanged
  done: false
- title: docs/CONFIGURATION.md recipe section states the guarantee
  done: false
---

## Description

### Problem

The writable-Skills recipe (commit c1f8fed: a folder declared as a Playbook and also mounted read-write through `mounts`) lets an agent change links inside that Playbook's `skills/` on the host. Today each Skill is delivered as its own `-v <host skill folder>:~/.agents/skills/<name>:ro`, and Docker resolves each source path on the host when it mounts it.

That opens two holes:

- **Swap race.** An agent in a running Sandbox can replace a checked Skill folder with a link (for example to `~/.ssh`) between aishell's check and the `docker run` of a second Sandbox. The second Sandbox then gets that host folder mounted read-only.
- **Link at check time.** A link already present at check time, pointing at a folder outside the Playbook, is delivered too. Folder Playbooks get no containment check; git Playbooks do, through `contained-skills`.

Follow-up to the Playbooks epic aix-01m8q3rdwhj4 and ADR 0014 (docs/adr/0014-playbooks-pinned-by-sha-and-delivered-through-agents-skills.md), not a child of the epic.

### Behavior

Each folder Playbook's root (or its real `skills/` folder) is bound once, read-only, at a container-only path. The entrypoint links each selected Skill into `~/.agents/skills/<name>`. Docker then resolves one host path per Playbook instead of one per Skill, and links inside `skills/` resolve inside the container, where they cannot reach host paths that are not mounted.

### Decisions

- Deliver folder Playbooks through one read-only root bind per Playbook plus entrypoint links into `~/.agents/skills` ("(c)", user, 2026-12-01T02:29Z). Rejected: (b) a containment check on folder Playbooks alone, which closes the link-at-check case but not the swap race; (a) a docs note only.

Open for refine:

- Whether git Playbooks move to the same delivery for uniformity.
- Whether to bind the Playbook root or its resolved `skills/` folder, and the container-only path.
- Residual: the root bind itself can still be swapped when the Playbook folder lies inside a writable mount of a running Sandbox (the recipe mounts `~/my-skills` rw, but not its parent). Decide whether aishell warns about that layout.
- Confirm Claude follows a linked Skill entry inside `~/.agents/skills`: Claude reads it through its `--add-dir` `.claude/skills` link (host check 2 passed for a linked `.claude/skills`); a linked Skill entry inside it is documented to work for personal skills but is untested here.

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
