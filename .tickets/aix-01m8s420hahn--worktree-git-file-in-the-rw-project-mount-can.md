---
id: aix-01m8s420hahn
title: Worktree .git file in the rw project mount can point the next start's rw git mount at any host repository
status: open
type: bug
priority: 1
mode: hitl
created: '2026-12-01T15:37:30.922800902Z'
updated: '2026-12-01T15:37:31.133985911Z'
tags:
- needs-triage
links:
- aix-01m8qpzeteee
---

## Description

### Problem

The project's `.git` file sits inside the read-write project mount, so an agent in a running Sandbox can rewrite it. At the next start, `detect-worktree-git-dir` in `src/aishell/docker/run.clj` runs `git rev-parse --git-common-dir` in the project folder, which follows that file. When the result lies outside the project, the start adds a read-write `-v <common-dir>:<common-dir>` (around line 739). An agent can therefore point the next start's read-write git mount at any host repository (or any folder git accepts as a git dir) outside the project.

Found by the refine of aix-01m8qpzeteee (Iris mandate report 2026-12-01-root-mount-land-and-env-docs-ticket-report.md, open decision 2).

### Decisions

- Filed as a separate bug ticket, not brought into aix-01m8qpzeteee's slice ("(2a)", user, 2026-12-01T15:30Z: "agree on the recommendations for aix-01m8qpzeteee"). It is a different asset and mount and needs its own design. Rejected: (b) bring it into the root-mount slice.

Open for refine: how aishell should decide which common dir it trusts (for example a check that the common dir really lists this worktree under `worktrees/`, a mount scoped to what git needs, read-only, or a prompt), and whether the fix belongs at start time only.
