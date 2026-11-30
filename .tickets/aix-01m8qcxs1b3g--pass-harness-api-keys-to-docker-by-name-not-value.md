---
id: aix-01m8qcxs1b3g
title: Pass Harness API keys to docker by name, not value
status: open
type: bug
priority: 2
mode: afk
created: '2026-11-30T23:34:00.491333521Z'
updated: '2026-11-30T23:34:00.687184211Z'
tags:
- ready-for-agent
acceptance:
- title: The docker argv from build-api-env-args holds only Harness key names (-e KEY) for keys set on the host, never a value; a test asserts no element contains a key's value or KEY=.
  done: false
- title: Harness keys unset on the host are still skipped.
  done: false
- title: Key order is unchanged (registry order); the existing order tests in test/aishell/docker/run_test.clj are updated to the name-only form.
  done: false
- title: Every other path that passes Harness keys to docker (exec, alias, attach) emits names only, or is confirmed to pass none.
  done: false
---

## Description

### Problem

`build-api-env-args` (src/aishell/docker/run.clj:618 at HEAD 9f74ba7, unchanged since 3b721d6) emits `["-e" "KEY=VALUE"]` for each Harness API key set on the host. Every Harness API key therefore sits in the docker client's argv for the whole session: visible to host `ps` and `/proc/<pid>/cmdline`, and in any output that prints the argv. On 2026-11-30 a subagent printed the argv and leaked a real key into a transcript.

The config `env:` pass-through already does this safely: `build-env-args` (run.clj:143) emits a name-only `["-e" "KEY"]`, and docker reads the value from its own inherited environment.

### What to build

Make `build-api-env-args` emit a name-only `-e KEY` for each Harness key set on the host. Keep registry order and the skip-when-unset rule (`host-env` stays the seam). Docker inherits aishell's environment: `p/exec` on Unix and `p/process {:inherit true}` on Windows (run.clj:252-261), neither passing `:env`/`:extra-env`; vscode starts its container with `p/shell`, which inherits too.

Paths that carry the keys: `build-docker-args` and `build-docker-args-for-exec` both go through `build-docker-args-internal`, which calls `build-api-env-args` (run.clj:752), so one change covers run, exec and vscode. `aishell attach` (attach/invocation.clj) and the harness alias args (run.clj:338) pass no API keys at HEAD; confirm that holds when landing.

### Out of scope

- Key exposure through `docker inspect` or the container's environment.
- Scrubbing keys from subprocess environments.
- A secrets file.
- The credential broker (aix-01m1203e6xrj).

### Links

- Research: Iris wiki page `history/2026-11-harness-keys-without-env.md` (the aishell Iris wiki).

## Notes

**2026-11-30T23:34:00.687184211Z**

Host check for the user (not an acceptance criterion; the sandbox has no Docker): on native Windows, confirm a name-only -e KEY reaches the container. In PowerShell: $env:AISHELL_PROBE='ok'; docker run --rm -e AISHELL_PROBE alpine sh -c 'echo $AISHELL_PROBE' (expect "ok"). Then start aishell with a Harness key set and check the key is present inside without printing it: docker exec <container> sh -c 'test -n "$ANTHROPIC_API_KEY" && echo set'.
