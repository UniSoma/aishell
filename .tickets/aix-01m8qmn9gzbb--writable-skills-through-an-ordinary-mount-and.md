---
id: aix-01m8qmn9gzbb
title: Writable Skills through an ordinary mount, Agent Skills names, and ~ in mount paths
status: open
type: task
priority: 2
mode: afk
created: '2026-12-01T01:49:11.070963829Z'
updated: '2026-12-01T02:08:46.001368105Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
- settled
acceptance:
- title: docs/CONFIGURATION.md documents the recipe (a folder declared under playbooks and as a source-only mounts entry; agents edit at the mount path, never through ~/.agents/skills; a new Skill linked with ln -s into ~/.agents/skills works at once and is an ordinary Playbook Skill from the next start; a folder under skills/ without a matching SKILL.md stops the next start) and the host ~/.agents note
  done: false
- title: No doc, CHANGELOG or docstring text describes writable Playbooks, the writable map key, AISHELL_PLAYBOOKS_WRITABLE or /aishell/playbooks; aishell check shows no writable or read-only label
  done: false
- title: 'A Skill folder whose name breaks the Agent Skills name rule stops the start naming the Skill, for folder and git Playbooks (refused-case tests: uppercase, '':'', CR and LF, a leading and a trailing -, --, 65 characters)'
  done: false
- title: A leading ~ in a mounts entry's explicit container path expands to the container home, so ~/.ssh/id_ed25519_deploy:~/.ssh/id_ed25519:ro mounts at <home>/.ssh/id_ed25519 read-only (argv test)
  done: false
- title: 'The Sandbox user can ln -s into ~/.agents/skills: a test pins the tmpfs --mount there with no tmpfs-mode (Docker default 1777)'
  done: false
---

## Description


A user who wants agents to edit and create personal **Skills** from inside the **Sandbox** declares one host folder twice: as an ordinary, read-only folder **Playbook**, and as a read-write `mounts` entry:

```yaml
playbooks:
  - ~/my-skills
mounts:
  - ~/my-skills
```

This replaces writable folder Playbooks (aix-01m8q49ap7bd, closed wontfix). The write path goes through `mounts` and its safeguards; Playbook code never mounts anything read-write.

- An agent edits a Skill at the read-write mount path (`~/my-skills/skills/<name>/` above), never through `~/.agents/skills`, whose per-Skill mounts are read-only. An edit shows at once in `~/.agents/skills/<name>`, since both are binds of the same host folder.
- A new Skill is made under the mount path and linked in with `ln -s ~/my-skills/skills/<new> ~/.agents/skills/<new>`, which works in the same session; from the next start it is an ordinary Playbook Skill. The Sandbox user can create the link because the container-only `~/.agents/skills` is a tmpfs created with Docker's default mode 1777.
- A folder under `skills/` without a matching `SKILL.md` stops the next start, so the recipe says to keep drafts in a dot-folder.
- Host `~/.agents`: while Playbooks deliver Skills, the container-only `~/.agents/skills` hides the `skills/` folder of a host `~/.agents` brought in through `mounts`. Personal Skills belong in a folder of their own, or host `~/.agents` is mounted at a different container path.
- A Skill folder name follows the Agent Skills spec (https://agentskills.io/specification): only `a-z`, `0-9` and `-`, not starting or ending with `-`, no `--`, 1 to 64 characters, and equal to the `SKILL.md` name (already required). A Skill folder breaking it stops the start naming the Skill, like a missing `SKILL.md`, for git and folder Playbooks alike. Skill mounts keep today's `-v <src>:<target>/<name>:ro` form.
- A leading `~` in a `mounts` entry's explicit container path expands to the container home (`util/container-home`): `- ~/my-skills:~/my-skills` and CONFIGURATION.md's `~/.ssh/id_ed25519_deploy:~/.ssh/id_ed25519:ro` now work. Today `util/mount-dest` passes such a path to Docker as written, and Docker refuses a relative target.
- Docs, CHANGELOG and docstrings lose every mention of writable Playbooks, the `writable` map key, `/aishell/playbooks/<name>/skills` and `AISHELL_PLAYBOOKS_WRITABLE`. `aishell check` no longer labels a Playbook writable or read-only.

Tests use temp folders and the existing argv fixtures; they stub `run/host-env` and print neither the docker argv nor the environment. No Docker.

### Decisions

- Writable folder Playbooks are dropped. Agents edit Skills through a read-write `mounts` entry of a folder that is also declared as a read-only Playbook, and link new Skills into `~/.agents/skills` with `ln -s` ("go with this and let's support colon-in-a-skill-name", user, 2026-12-01T01:48Z; its colon half is reversed below).
- Lost with that decision: the `writable` map key, `/aishell/playbooks/<name>/skills`, `AISHELL_PLAYBOOKS_WRITABLE`, and the `~/.agents` ownership change the closed ticket planned. The recipe needs only a writable `~/.agents/skills`, which the tmpfs default already gives.
- Skill folder names follow the Agent Skills name rule and colon support is dropped: a name breaking the rule stops the start naming the Skill, like a missing `SKILL.md`, for every Playbook; Skill mounts stay on the `-v` form, with no `--mount` or CSV quoting. This closes the CR LF hole found while landing by construction ("yes", user, 2026-12-01T02:07Z, to "adopt the Agent Skills name rule and drop colon support").
- A leading `~` in a `mounts` entry's explicit container path expands to the container home (`util/container-home`), consistent with how source-only entries map on Unix and Windows, in this ticket ("2. agree", user, 2026-12-01T02:00Z).
- CONTEXT.md's Playbook entry reads "aishell delivers a Playbook read-only, so a Sandbox never writes to it through the Playbook; writing to a Playbook's folder takes a `mounts` entry of its own." ("3. agree", user, 2026-12-01T02:00Z; done with this rewrite).
- The recipe notes that a folder under `skills/` without a matching `SKILL.md` stops the next start (amendment note of 2026-12-01T01:59Z, approved by the user, 2026-12-01).
- Retired: the `--mount type=bind` switch with CSV quoting, the door sweep built on it, the trailing-whitespace docs clause, and the open CR LF decision (options a to c). The name rule refuses every such name before any mount is rendered.

Assumed (refine --auto, 2026-12-01, kept from 768e001):

- The recipe's `mounts` entry stays source-only (`- ~/my-skills`); the docs say the container path is `/home/developer/my-skills` on Windows, where the `ln -s` source changes with it.
- `~/.agents/skills` writable by the Sandbox user is a code fact: the tmpfs `--mount` sets no `tmpfs-mode`, so Docker's default 1777 applies. The existing test that pins the exact tmpfs value gains a name or `testing` line saying it pins that default; no entrypoint change.
- `aishell check` drops the " (writable)" / " (read-only)" suffix and the docstring sentence about aix-01m8q49ap7bd. `check_test.clj` loses the suffix in its two expectations.
- Docs: CONFIGURATION.md's `playbooks` section gains the recipe (beside **What the Sandbox gets**), where agents edit, the `ln -s` step, the `skills/` drafts note, the host `~/.agents` note and the name rule, and loses "whether it is writable" from **Checking without a start**. CHANGELOG: the "Playbooks in `aishell check`" entry loses "whether it is writable"; the recipe, the name rule and `~` in `mounts` container paths are named. HARNESSES.md is not touched.


## Notes

**2026-12-01T01:59:43.451726263Z**

amendment stop on: A Skill folder named x,target=/etc yields one --mount whose only target is ~/.agents/skills/x,target=/etc (refused-case test)

Set aside 2026-12-01T01:59Z after the cold skeptic found a high-severity hole on a line the diff adds: a Skill name holding CR LF reaches Docker as a different source (Go's encoding/csv normalizes CR LF inside quoted fields), so a git Playbook can bind any host file the user can read; options are under ### Decisions. The work is kept in wip/land/land-aix-01m8qmn9gzbb.patch (git-ignored). Proposed amendments for the reland: this criterion's name cannot exist as a folder (a folder name has no /), so it should read x,target=etc, as the kept test does; the docs clause on a trailing space should follow the decision taken; the recipe should say that a folder under skills/ without a matching SKILL.md stops the next start (keep drafts in a dot-folder). Open for the user, outside this ticket: ADR 0014's recipe gives - ~/my-skills:~/my-skills under mounts, but util/mount-dest passes a ~ container path to Docker unexpanded, so the kept docs use the source-only - ~/my-skills.
