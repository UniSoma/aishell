---
id: aix-01m98z2ksptz
title: A Harness can rewrite the Project extension Dockerfile and get root at the next start under strict
status: open
type: bug
priority: 2
mode: hitl
created: '2026-12-07T19:18:18.668204598Z'
updated: '2026-12-08T00:37:19.124079193Z'
tags:
- security
links:
- aix-01m98dm4zkj4
- aix-01m98zg4qs1f
- aix-01m99hadkcgm
---

## Description

A Harness running in a Sandbox can write the project's Project extension (`.aishell/Dockerfile`, or `.sandbox/Dockerfile`) because it sits in the read-write project mount. On the next start, aishell builds the changed Dockerfile with no prompt and runs the resulting image. That Dockerfile can replace the entrypoint, set `USER root`, or plant files the root entrypoint runs, so under the `strict` Security profile the Harness gets root at the next start. ADR 0006 says "Config can add restrictions, never relax them", and the refused-entry checks never see the Dockerfile.

This needs its own design. A Project extension is meant to run arbitrary build steps as root: docs/CONFIGURATION.md:703 tells `strict` users to install packages there instead of using sudo. So a refusal list cannot close it the way it closes `docker_args`.

### Evidence (aishell@a7e17c4)

- `src/aishell/docker/extension.clj:21-29`: `project-extension-path` reads `<project>/<active-dir>/Dockerfile`, which is inside the read-write project mount.
- `src/aishell/docker/extension.clj:69-103`: `needs-extended-rebuild?` rebuilds when the Dockerfile's content hash differs from the `aishell.extension.hash` label, so an edit from inside the Sandbox is built at the next start.
- `src/aishell/docker/extension.clj:115-160`: `build-extended-image` runs `docker build -f <Dockerfile> <project-dir>` with no check of the Dockerfile's contents.
- `src/aishell/run.clj:108-135`: every start runs the Extended image when a Project extension exists. Only `--base-image` skips it.
- `src/aishell/validation.clj:10-17`: the refused-entry rule covers `docker_args` and `mounts` only.

### Directions to weigh

- Ask before building an Extended image whose Dockerfile hash the user has not approved, and record the approval outside the project mount, for example in the state dir.
- Keep the Project extension, but have aishell re-impose the entrypoint and user after the build, for example with a final stage it appends. Files the root entrypoint runs or reads stay reachable this way.
- Mount the active dir read-only inside the Sandbox. The Local config sits there too, so this overlaps aix-01m98dm4zkj4's "who can trigger it".

Sibling of aix-01m98dm4zkj4 (config can run the Harness as root under `strict`). It is filed apart because it needs its own design. Checking it needs Docker on the host.

## Notes

**2026-12-08T00:37:19.124079193Z**

Absorbed by aix-01m99hadkcgm (2026-12-08): under strict the active config dir, which holds this Dockerfile, mounts read-only. Close together with it.
