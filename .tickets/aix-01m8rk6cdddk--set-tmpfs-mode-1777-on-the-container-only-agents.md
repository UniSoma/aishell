---
id: aix-01m8rk6cdddk
title: Set tmpfs-mode=1777 on the container-only ~/.agents/skills
status: open
type: bug
priority: 2
mode: afk
created: '2026-12-01T10:42:48.365370304Z'
updated: '2026-12-01T10:42:48.365370304Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: The Playbook argv's tmpfs --mount carries tmpfs-mode=1777, pinned by a test
  done: false
- title: The build-playbook-args docstring and any doc line say why the mode is set explicitly
  done: false
- title: The no-Playbook argv is unchanged
  done: false
---

## Description

### Problem

When a `mounts` bind covers `~/.agents`, aishell creates the host `skills/` folder (0755) before start so Docker does not create it as root. The Playbook tmpfs at `~/.agents/skills` sets no `tmpfs-mode`, and with no mode runc copies the existing mountpoint's mode onto the tmpfs (runc `libcontainer/rootfs_linux.go` L552-563 @7403426: "If the original target exists, copy the mode for the tmpfs mount"). The result is a root-owned 0755 `~/.agents/skills` the Sandbox user cannot write, so the documented `ln -s` bridge for writable Skills fails.

### Evidence

- Host batch 2026-12-01T10:18Z: cases 1B and 1D failed with "ln: ... Permission denied".
- Without a covering bind the folder was `drwxrwxrwt root root`.
- The kernel's default 1777 comes from `mm/shmem.c`; moby adds `mode=` only when `tmpfs-mode` is set.
- `--mount type=tmpfs` accepts only `tmpfs-size` and `tmpfs-mode` (docker/cli `opts/mount.go` L133-140), so setting uid/gid on the tmpfs is not an option.

### Decisions

Settled by the user (2026-12-01T10:42Z, "yes"):

- Add `,tmpfs-mode=1777` to the tmpfs `--mount` in `build-playbook-args` (`src/aishell/docker/run.clj` ~L658), so the mode no longer depends on whether a host folder sits under the mountpoint.
- Fix the `build-playbook-args` docstring, which claims the tmpfs gets "Docker's default 1777"; it should say why the mode is set explicitly.
- Change the test at `test/aishell/docker/run_playbook_test.clj` ~L74-77 that pins the old `--mount` value.
- Correct any doc or CHANGELOG line making the same "default 1777" claim.

### Note

The host rerun of check 1 cases B and D is already on the epic's (aix-01m8q3rdwhj4) close criteria; it is not a criterion here.
