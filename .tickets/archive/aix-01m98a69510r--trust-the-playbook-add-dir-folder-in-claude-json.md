---
id: aix-01m98a69510r
title: Trust the Playbook --add-dir folder in ~/.claude.json so Claude stops asking on every start
status: closed
type: feature
priority: 2
mode: hitl
created: '2026-12-07T13:13:18.753080200Z'
updated: '2026-12-07T13:28:26.275818221Z'
closed: '2026-12-07T13:28:26.275818221Z'
acceptance:
- title: A start with Playbook Skills and Claude Code enabled sets projects["/aishell/claude-playbooks"].hasTrustDialogAccepted to true in the host ~/.claude.json, keeping every other key and every other field of an existing entry
  done: true
- title: A start whose file already has the key set to true leaves the file untouched (same bytes and mtime)
  done: true
- title: 'The file is written in place: its inode is unchanged after the upsert'
  done: true
- title: A start with no Playbook Skills, or without Claude Code enabled, does not touch ~/.claude.json
  done: true
- title: A non-JSON ~/.claude.json, a non-map projects value or a failed write prints a warning and the start goes on
  done: true
- title: Tests in the bb suite cover each case above against a temp home
  done: true
- title: docs/TROUBLESHOOTING.md says aishell sets the key automatically and keeps the manual steps as a fallback; CHANGELOG has an entry under Unreleased
  done: true
- title: 'Host check: an interactive aishell claude start with Playbooks shows no trust prompt for /aishell/claude-playbooks'
  done: true
tags:
- host-needed
---

## Description

With Playbook Skills, every `aishell claude` start (and the `claude` shell alias) shows Claude Code's "Adding a new directory: /aishell/claude-playbooks ... Is this a directory you created or one you trust?" prompt. aishell passes that folder with `--add-dir` (ADR 0014), and answering the prompt trusts it for that session only. Claude Code saves trust only as `projects["<path>"].hasTrustDialogAccepted: true` in `~/.claude.json`, the key its docs tell users to set by hand when no dialog appears.

`~/.claude.json` is the host file, bind-mounted into every Sandbox in both `claude_isolation` modes, and `/aishell/claude-playbooks` (`playbook/claude-playbook-dir`) is the same path in every project, so one entry silences the prompt everywhere.

### Proposal

On the host, in bb, before `docker run`: when the start has Playbook Skills (`playbook/claude-add-dir plan` is non-nil) and Claude Code is an enabled Harness that gets the `--add-dir` flag, upsert `projects["/aishell/claude-playbooks"].hasTrustDialogAccepted = true` into `~/.claude.json`. Run it after `ensure-harness-config-paths!` seeds a missing file.

### Why automatic is fine

- The folder is aishell's own and holds only Skills the user declared as Playbooks, so the config already expresses the consent the prompt asks for.
- Trust lets the folder's `.claude/` settings, hooks and plugins load. A Harness in the Sandbox can already plant those in the trusted project `.claude/`, so the entry adds no reach. On the host, `/aishell` does not exist.
- aishell already writes this file: it seeds a missing `~/.claude.json` with `{}` (`docker/run.clj` `ensure-harness-config-paths!`).

### Write constraints

- **In place, never temp-and-rename.** Running Sandboxes hold `~/.claude.json` as a single-file bind mount of the current inode. A rename over it leaves them writing to an orphaned inode, and their Claude state never reaches the host again.
- **Only when the key is not already `true`.** The file is shared by every host and Sandbox Claude session and rewritten often; a read-modify-write can lose a concurrent save. Checking first keeps the write to once per machine. An existing entry with `false` (Claude creates entries that way) is updated, keeping its other fields.
- **Never fail the start.** A missing, unreadable or non-JSON file, or a non-map `projects`, skips the write with a warning; the prompt then appears as before.

The manual fix documented in docs/TROUBLESHOOTING.md ("Claude asks to trust /aishell/claude-playbooks on every start") stays as the fallback.

## Notes

**2026-12-07T13:28:26.275818221Z**

aishell marks /aishell/claude-playbooks trusted in the host ~/.claude.json on a start with Playbook Skills and Claude Code, once the start passes its checks: only when the key is not already true, in place, and with a warning instead of a stop when the file is missing, empty, not a JSON object or not writable. ADR 0014 amended; TROUBLESHOOTING keeps the manual fix as the fallback. Host check passed.
