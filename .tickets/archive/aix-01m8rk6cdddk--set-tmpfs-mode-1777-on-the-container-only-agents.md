---
id: aix-01m8rk6cdddk
title: Set tmpfs-mode=1777 on the container-only ~/.agents/skills
status: closed
type: bug
priority: 2
mode: afk
created: '2026-12-01T10:42:48.365370304Z'
updated: '2026-12-01T10:46:54.801214359Z'
closed: '2026-12-01T10:46:54.801214359Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
- settled
acceptance:
- title: The Playbook argv's tmpfs --mount carries tmpfs-mode=1777, pinned by a test
  done: true
- title: The no-Playbook argv is unchanged
  done: true
- title: The build-playbook-args docstring says why the mode is set explicitly, and no doc or CHANGELOG line claims Docker's default 1777
  done: true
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

### Decisions (assumed)

- The fix stays a literal `,tmpfs-mode=1777` in the one `--mount` string `build-playbook-args` builds; both the Sandbox and exec argv go through it (`run.clj` ~L774), so no other path changes.
- The existing test `playbook-skills-mount-read-only-inside-a-container-only-folder` pins the new value for both builders; `no-playbooks-leaves-the-argv-byte-identical` already covers the no-Playbook argv and stays as it is.
- Doc sweep (reconciled 2026-12-01): no doc or CHANGELOG line claims "Docker's default 1777". ADR 0014 ("world-writable with the sticky bit") and `docs/CONFIGURATION.md` ~L1252 ("lets the Sandbox user create entries") describe the behavior this fix makes true and stay unchanged; only the docstring and the test name carry the wrong claim.

### Note

The host rerun of check 1 cases B and D is already on the epic's (aix-01m8q3rdwhj4) close criteria; it is not a criterion here.

## Notes

**2026-12-01T10:46:54.801214359Z**

The Playbook tmpfs at ~/.agents/skills now sets tmpfs-mode=1777, so the Sandbox user can ln -s into it even when a mounts bind of ~/.agents left a 0755 host skills/ folder at the mountpoint; docstring and test updated, no doc carried the old claim.
