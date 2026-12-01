---
id: aix-01m8qcxs1b3g
title: Pass Harness API keys to docker by name, not value
status: closed
type: bug
priority: 2
mode: afk
created: '2026-11-30T23:34:00.491333521Z'
updated: '2026-12-01T12:24:54.717333038Z'
closed: '2026-12-01T12:06:20.351016216Z'
tags:
- ready-for-agent
- settled
acceptance:
- title: The docker argv from build-api-env-args holds only Harness key names (-e KEY) for keys set on the host, never a value; a test asserts no element contains a key's value or KEY=.
  done: true
- title: Harness keys unset on the host are still skipped.
  done: true
- title: Key order is unchanged (registry order); the existing order tests in test/aishell/docker/run_test.clj are updated to the name-only form.
  done: true
- title: Every other path that passes Harness keys to docker (exec, alias, attach) emits names only, or is confirmed to pass none.
  done: true
links:
- aix-01m8rs1azx1v
---

## Description



### Problem

`build-api-env-args` (src/aishell/docker/run.clj, checked at HEAD 674b34b; unchanged since 3b721d6) emits `["-e" "KEY=VALUE"]` for each Harness API key set on the host. As a result, every Harness API key is in the docker client's argv for the whole session. Host `ps` and `/proc/<pid>/cmdline` show it, and so does any output that prints the argv. On 2026-11-30 a subagent printed the argv and leaked a real key into a transcript.

The config `env:` pass-through already does this safely: `build-env-args` emits a name-only `["-e" "KEY"]`, and docker reads the value from its own inherited environment.

### What to build

Make `build-api-env-args` emit a name-only `-e KEY` for each Harness key set on the host. Keep registry order and the rule that skips unset keys (`host-env` stays the seam). Docker inherits aishell's environment: src/aishell/run.clj starts it with `p/exec` on Unix and `p/process {:inherit true}` on Windows, and its detached path uses `p/shell {:inherit true}`. None of these passes `:env` or `:extra-env`.

The paths that carry the keys: `build-docker-args` and `build-docker-args-for-exec` both go through `build-docker-args-internal`, which calls `build-api-env-args`, so one change covers run, exec and vscode. At HEAD, `aishell attach` (attach/invocation.clj) and `build-harness-alias-env-args` pass no API keys. Confirm this still holds when you land the ticket.

### Out of scope

- Key exposure through `docker inspect` or the container's environment.
- Scrubbing keys from subprocess environments.
- A secrets file.
- The credential broker (aix-01m1203e6xrj).

### Links

- Research: Iris wiki page `history/2026-11-harness-keys-without-env.md` (the aishell Iris wiki).

### Decisions

- Granted by the user 2026-11-30T23:33Z ("1. yes"), to land after the Playbooks epic (closed at 674b34b).
- `build-api-env-args` uses `host-env` only to check presence and emits `["-e" var]`. No value read from the host goes into the argv.
- The name-only form applies to every `:env-passthrough` var of an enabled harness, secret or not (`AZURE_OPENAI_ENDPOINT`, `GOOGLE_CLOUD_PROJECT`, `PI_CODING_AGENT_DIR`, ...). This is one rule, and `build-env-args` already uses it for host pass-through.
- A var set to the empty string stays forwarded (name only), which matches the `KEY=` it gets today. Only vars that `host-env` returns nil for are skipped.
- No process call gains `:env` or `:extra-env`, because docker reads values from the environment it inherits.
- Tests stay in test/aishell/docker/run_test.clj: rewrite the existing `api-env-args` expectations (registry order, copilot, omp/pi, enabled-only) to the name-only form, and add one test asserting that no element contains a stubbed value or `KEY=`. Stubs are fake values through `run/host-env`, never real host env.
- The Windows inheritance check is a host check for the user (see Notes), not a criterion. The argv shape is checked in the sandbox.



## Notes

**2026-11-30T23:34:00.687184211Z**

Host check for the user (not an acceptance criterion; the sandbox has no Docker): on native Windows, confirm a name-only -e KEY reaches the container. In PowerShell: $env:AISHELL_PROBE='ok'; docker run --rm -e AISHELL_PROBE alpine sh -c 'echo $AISHELL_PROBE' (expect "ok"). Then start aishell with a Harness key set and check the key is present inside without printing it: docker exec <container> sh -c 'test -n "$ANTHROPIC_API_KEY" && echo set'.

**2026-12-01T12:06:20.351016216Z**

Harness passthrough variables reach docker as name-only -e KEY; docker reads values from its inherited environment, so no key value sits in the argv. run, exec and vscode share build-api-env-args; attach and harness aliases pass none.
