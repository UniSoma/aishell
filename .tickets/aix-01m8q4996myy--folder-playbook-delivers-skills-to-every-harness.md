---
id: aix-01m8q4996myy
title: Folder Playbook delivers Skills to every Harness
status: open
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:00.308811748Z'
updated: '2026-11-30T22:16:31.541592281Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: A folder Playbook's Skills appear under ~/.agents/skills in the docker argv as read-only per-Skill mounts
  done: false
- title: Claude Code launch argv and shell alias argv both carry --add-dir when the plan has Skills, and stay byte-identical to each other
  done: false
- title: With no playbooks key the docker argv is byte-identical to today's
  done: false
- title: 'Global and project playbooks lists concatenate; extends: none replaces'
  done: false
- title: Host-check commands for checks 1 and 2 are given to the user and their results recorded on the ticket
  done: true
- title: CONFIGURATION.md and HARNESSES.md document folder Playbooks
  done: false
- title: A missing folder stops the start naming the Playbook; missing SKILL.md and missing or mismatched name each stop it naming the Skill
  done: false
- title: With Skills and a mounts bind covering ~/.agents/skills whose host folder lacks it, aishell creates the missing folders on the host, owned by the user, before the start; nothing is created with no Skills or when skills/ exists; if a folder cannot be created the start stops naming the path
  done: false
- title: The entrypoint creates the Claude --add-dir folder and its .claude/skills symlink to ~/.agents/skills from the env var aishell passes
  done: false
- title: The user reruns host check 1 cases B, D and E against the built feature and the result is recorded on the ticket
  done: false
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## What to build

A user lists a local folder in `playbooks:` (project or global config) and, on the next start, every enabled **Harness** in the **Sandbox** sees that folder's **Skills**. This is the tracer bullet: it builds the `aishell.playbook` seam (`resolve` → delivery plan) and wires the plan into the docker argv and into Claude Code's launch argv.

- `playbooks` is a known config key holding a list; global and project lists concatenate under `extends: global`, the project list replaces under `extends: none`.
- A string entry with no `#` is a folder path: relative to the project folder in the project config, to `~/.aishell/` in the global config, `~` expanded.
- Layout: `skills/<name>/SKILL.md`, one level deep, no manifest. The Skill's `SKILL.md` must carry a `name` equal to its folder.
- Errors stop the start, naming the Playbook and the Skill: missing folder, Skill folder without `SKILL.md`, `name` missing or not matching the folder.
- When the plan has Skills: a container-only folder at `~/.agents/skills` (hiding any host-mounted `~/.agents/skills`), one read-only mount per Skill inside it; a container-only `--add-dir` folder for Claude Code whose `.claude/skills` is a symlink to `~/.agents/skills`; Claude Code's launch argv gains `--add-dir <folder>` in both the container launch and the shell alias.
- No Playbooks: argv byte-identical to today's.
- Nothing is written to host Harness config folders or the project.
- Docs: CONFIGURATION.md Playbooks section (folder entries, layout, naming rule); HARNESSES.md note on how each Harness sees Playbook Skills.

Host-only checks (no Docker in the agent sandbox; hand the user exact commands): (1) per-Skill mounts inside the container-only `~/.agents/skills` leave no empty folders in a host-mounted `~/.agents`; (2) Claude Code loads Skills through an `--add-dir` folder whose `.claude/skills` is a symlink. If (2) fails, fall back to a second container-only folder carrying the same per-Skill mounts.

See ADR 0014 and the skill-discovery research document on the epic.

### Decisions

- When the plan has Skills and a `mounts` entry binds a host folder that covers `~/.agents/skills` but lacks it, aishell creates the missing folders on the host, owned by the user, before the start. Evidence: the host check 1 note below ("2. (a)", user, 2026-11-30T21:27Z).
- This covers any `mounts` entry whose bind covers `~/.agents/skills`, such as a bind of the whole home, not only an exact `~/.agents` target ("1. (b) 2. (b) 3. (b)", user, 2026-11-30T22:13Z).
- The entrypoint creates the container-only Claude `--add-dir` folder and its `.claude/skills` symlink to `~/.agents/skills`, from an env var aishell passes. The entrypoint change triggers a one-time Foundation rebuild on upgrade, which is accepted. Rejected: a host-written symlink folder under `~/.aishell` (on native Windows, creating a symlink needs Developer Mode or admin, and Docker Desktop's translation is unverified); a second container-only folder with the same per-Skill mounts (host check 2 passed, so it is not needed) ("1. (b) 2. (b) 3. (b)", user, 2026-11-30T22:13Z).
- The host folders are created only when the plan has Skills; with no Skills nothing changes (story 28). A read-only bind is handled too, since `:ro` only limits the container. If a folder cannot be created, the start stops naming the path ("go ahead", user, 2026-11-30T22:15Z).
- Host checks gate the land by running first: checks 1 and 2 are recorded as notes below, and check 2 passed ("go ahead", user, 2026-11-30T22:15Z).
- This ticket's host check is a rerun of host check 1 cases B, D and E (`wip/land/playbooks-host-check-1.sh`) against the built feature ("go ahead", user, 2026-11-30T22:15Z).

## Notes

**2026-11-30T21:19:36.778678685Z**

2026-11-30T21:19Z host check 1 (wip/land/playbooks-host-check-1.sh, run by the user on the host). Host-side results: host ~/.agents bind with skills/ present plus tmpfs or anonymous ~/.agents/skills and per-Skill mounts: host unchanged (cases A, C, F, F read-only). Host ~/.agents WITHOUT skills/: Docker creates an empty skills/ in the host folder (cases B tmpfs, D anon). Host ~/.agents read-only WITHOUT skills/: docker run fails, "make mountpoint .../.agents/skills: read-only file system" (case E). Control G (no inner mount) leaves skills/probe-a and skills/probe-b on the host, so the check detects residue. The in-container lines showed Permission denied on /home/developer (script runs --user without the entrypoint), which does not affect the host-side reading. Verdict: the no-residue claim holds only when host ~/.agents already has skills/.

**2026-11-30T21:22:23.263790747Z**

2026-11-30T21:22Z host check 2 (wip/land/playbooks-host-check-2.sh, run by the user on the host, harness volume aishell-harness-3307a4f294cb): PASS. The stream-json init event listed both aishell-probe-control (plain project .claude/skills) and aishell-probe-addir (reached only through an --add-dir folder whose .claude/skills is a symlink to a tmpfs ~/.agents/skills holding a read-only per-Skill bind mount); the model reply listed both. The symlink design stands; the second-folder fallback is not needed.
