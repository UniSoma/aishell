---
id: aix-01m98z2m2wdx
title: docker_args --gpus exposes host devices and is not refused
status: open
type: bug
priority: 3
mode: afk
created: '2026-12-07T19:18:18.961334907Z'
updated: '2026-12-08T00:37:19.215284724Z'
tags:
- security
links:
- aix-01m98dm4zkj4
- aix-01m99hae42gf
---

## Description

`docker_args: [--gpus, all]` exposes the host's GPU devices to a Sandbox, and aishell does not refuse it. The Refused entry rule refuses "a device" (CONTEXT.md, Refused entry), and `refused-docker-flags` holds `--device` and `--device-cgroup-rule`, but not `--gpus`. Through the NVIDIA container toolkit, `--gpus` adds the /dev/nvidia* device nodes and the host driver libraries to the container. The Harness can then reach the host GPU driver's kernel interface, and the device cgroup rule for those nodes allows them. A Harness can set it from the Project or Local config, both in the read-write project mount.

### Evidence (aishell@a7e17c4)

- `src/aishell/validation.clj:10-17`: the docstring says each refused flag "exposes a device" among other things. The set holds `--device` and `--device-cgroup-rule` and has no `--gpus`.
- `src/aishell/validation.clj:26-44`: `refused-docker-arg-entries` refuses only flags in that set, so `--gpus all` and `--gpus=all` pass.
- `src/aishell/docker/run.clj` `build-docker-args-internal`: `docker_args` tokens go onto the docker run argv just before the image tag.

### Fix

Add `--gpus` to `refused-docker-flags`. `--unsafe-docker-args` still lets it through, as for the other refused flags, so a user who wants a GPU in the Sandbox keeps a way to have one. Tests: `[--gpus, all]` and `[--gpus=all]` are refused, and `aishell check` reports them. Update the docs that list the refused flags.

Severity: it widens the kernel attack surface and gives the Sandbox host hardware. It is not root, so priority 3. Related to aix-01m98dm4zkj4 (refused-flag gaps). Confirming the device nodes appear needs Docker and an NVIDIA host.

## Notes

**2026-12-08T00:37:19.215284724Z**

Absorbed by aix-01m99hae42gf (2026-12-08): under strict docker_args becomes an allow-list, which leaves --gpus out. Under default the deny-list fix here still applies; refine decides.
