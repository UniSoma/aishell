---
id: aix-01m8q49ap7bd
title: Writable folder Playbooks and new Skills
status: open
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:01.822572628Z'
updated: '2026-11-30T23:18:42.062972783Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: 'writable: true mounts each Skill read-write; on a git Playbook it is refused'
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
deps:
- aix-01m8q49a95e8
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## What to build

A user marks a folder Playbook writable so agents can edit its **Skills** and create new ones from inside the **Sandbox**; the motivating case is declaring host `~/.agents` as a global writable Playbook.

- `writable: true` in map form, folder Playbooks only; on a git Playbook it is a config error.
- Each Skill of a writable Playbook is mounted read-write; edits reach the host.
- The writable Playbook's whole `skills/` folder is also mounted read-write at `/aishell/playbooks/<name>/skills/`; `AISHELL_PLAYBOOKS_WRITABLE` lists those paths.
- The container-only `~/.agents/skills` is writable by the Sandbox user, so a new Skill can be linked in with `ln -s /aishell/playbooks/<name>/skills/<new> ~/.agents/skills/<new>` and used in the same session; it is mounted normally from the next start.
- A linked Skill that breaks the layout rules is caught (and refuses) at the next start.
- When duplicates collapse, writable wins over read-only.
- Docs: writable Playbooks, the env var, the `ln -s` bridge, migrating host `~/.agents` to a global Playbook.

### Decisions

- Host check 3 (`wip/land/playbooks-host-check-3.sh`: OpenCode follows a symlinked Skill folder; needs a harness volume with OpenCode) moved to the epic's close, so this ticket lands without a host check. If it fails, OpenCode sees linked Skills only after the next start; that is documented, not fixed ("agree with (a)", user, 2026-11-30T22:43Z).
- When no bind covers `~/.agents`, Docker creates it inside the Sandbox as the parent of the `~/.agents/skills` tmpfs, owned by root; aishell makes it owned by the Sandbox user. Item 3 ("1. (a) 2. yes 3. yes", user, 2026-11-30T23:17Z).