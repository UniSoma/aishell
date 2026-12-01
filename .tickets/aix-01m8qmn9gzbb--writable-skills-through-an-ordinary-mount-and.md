---
id: aix-01m8qmn9gzbb
title: Writable Skills through an ordinary mount, and Skill names with colons
status: open
type: task
priority: 2
mode: afk
created: '2026-12-01T01:49:11.070963829Z'
updated: '2026-12-01T01:49:11.070963829Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: docs/CONFIGURATION.md documents the recipe (a read-only folder Playbook plus a read-write mounts entry of the same folder, ln -s of a new Skill into ~/.agents/skills, an ordinary Playbook Skill from the next start), the host ~/.agents note, and that agents edit at the read-write mount path, not through ~/.agents/skills; HARNESSES.md too if it mentions writable Playbooks
  done: false
- title: No doc, CHANGELOG or docstring text describes writable Playbooks, the writable map key, AISHELL_PLAYBOOKS_WRITABLE or /aishell/playbooks; aishell check no longer claims to show whether a Playbook is writable
  done: false
- title: 'A Skill folder whose name holds : and one whose name holds , are each delivered at ~/.agents/skills/<name> read-only, for git and folder Playbooks alike (argv test)'
  done: false
- title: ln -s into ~/.agents/skills works for the Sandbox user (a test, or the code fact that the tmpfs takes Docker's default mode 1777, recorded in the docs or a test)
  done: false
---

## Description

A user who wants agents to edit and create personal **Skills** from inside the **Sandbox** declares the folder twice: as an ordinary, read-only folder **Playbook**, and as a read-write `mounts` entry of the same host folder:

```yaml
playbooks:
  - ~/my-skills
mounts:
  - ~/my-skills:~/my-skills
```

This replaces writable folder Playbooks (aix-01m8q49ap7bd, closed wontfix). The write path goes through `mounts` and its safeguards; Playbook code never mounts anything read-write.

- An agent edits a Skill at the read-write mount path (`~/my-skills/skills/<name>/` in the example), never through `~/.agents/skills`, whose per-Skill mounts are read-only. An edit shows at once in `~/.agents/skills/<name>`, since both are binds of the same host folder.
- A new Skill is made under the mount path and linked in with `ln -s ~/my-skills/skills/<new> ~/.agents/skills/<new>`; from the next start it is an ordinary Playbook Skill. This works because the container-only `~/.agents/skills` is a tmpfs that `build-playbook-args` (src/aishell/docker/run.clj) creates with no `tmpfs-mode`, so Docker's default mode 1777 applies and the Sandbox user can create links in it.
- Host `~/.agents`: when Playbooks deliver Skills, the container-only `~/.agents/skills` hides the `skills/` folder of a mounted host `~/.agents`. Personal Skills belong in their own folder, or host `~/.agents` is mounted at a different container path.
- Skill folder names holding `:` (and `,`) are delivered for every Playbook. Today each Skill is mounted with `-v <src>:<target>/<name>:ro`, which a `:` in the name breaks. Skill mounts switch to `--mount type=bind,source=...,target=...,readonly`, with each field quoted by Docker's CSV rules so a `,` or `"` in a path works too.
- Docs and CHANGELOG lose every mention of writable Playbooks, the `writable` map key, `/aishell/playbooks/<name>/skills` and `AISHELL_PLAYBOOKS_WRITABLE`; `aishell check` stops claiming to show whether a Playbook is writable.

Not this ticket's to edit: the epic's stories 31 to 37 and delivery decision, and ADR 0014. They wait for wording the user approves.

Tests use temp folders and the existing argv fixtures; they stub `run/host-env` and print neither the docker argv nor the environment. No Docker.

### Decisions

- Writable folder Playbooks are dropped. Agents edit Skills through a read-write `mounts` entry of a folder that is also declared as a read-only Playbook, link new Skills into `~/.agents/skills` with `ln -s`, and Skill names holding `:` are delivered correctly ("go with this and let's support colon-in-a-skill-name", user, 2026-12-01T01:48Z).
- Lost with that decision: the `writable` map key, `/aishell/playbooks/<name>/skills`, `AISHELL_PLAYBOOKS_WRITABLE`, and the `~/.agents` ownership change the closed ticket planned. The recipe needs only a writable `~/.agents/skills`, which the tmpfs default already gives.
