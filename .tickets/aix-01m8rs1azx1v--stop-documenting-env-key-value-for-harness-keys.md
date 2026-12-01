---
id: aix-01m8rs1azx1v
title: Stop documenting `--env KEY=value` for Harness keys
status: open
type: task
priority: 3
mode: afk
created: '2026-12-01T12:24:54.524949029Z'
updated: '2026-12-01T12:24:54.717333038Z'
tags:
- ready-for-agent
acceptance:
- title: docs/HARNESSES.md shows no `--env KEY=value` example for a Harness key; each key section shows export then a bare `aishell <harness>`.
  done: false
- title: docs/HARNESSES.md shows no `--env` or `--mount` CLI flag anywhere, since aishell has neither; the Vertex AI examples use config `mounts:` and `env:` instead.
  done: false
- title: Where a key needs config `env:`, the docs show the passthrough form (bare `KEY` or `KEY:` with no value), never a literal value.
  done: false
links:
- aix-01m8qcxs1b3g
---

## Description

### Problem

docs/HARNESSES.md tells users to pass a Harness key on aishell's command line:

- line 121: `aishell --env ANTHROPIC_API_KEY=sk-ant-... claude`
- line 527: `aishell --env GEMINI_API_KEY=... gemini`
- line 988 (troubleshooting): "Pass the key explicitly with `--env`: `aishell --env KEY=value harness`"

That puts the key value in aishell's own argv, readable by any host user through `ps` or /proc/<pid>/cmdline: the same exposure aix-01m8qcxs1b3g (0ad588b) just closed for docker's argv.

The advice is also wrong. aishell has no `--env` flag, with or without a value: `global-spec` in src/aishell/cli.clj lists help, version, json, verbose, base-image, unsafe, unsafe-docker-args and name, and nothing in src/aishell/cli.clj reads `:env` from the parsed opts. babashka.cli parses `aishell --env FOO=bar claude` as `{:args ["claude"], :opts {:env "FOO=bar"}}` (checked in the sandbox with `cli/parse-args` against `global-spec`), and `--env FOO` likewise, and the dispatch drops the opt without a word. So the documented command exposes the key and still does not deliver it. The Vertex AI examples (lines 240 and 539) use `--mount` and `--env`, which are equally absent.

### What to build

A docs-only change:

- Replace the `--env` alternatives at lines 121 and 527 with the path that works: `export KEY=...` on the host, then `aishell <harness>`. The Harness's `:env-passthrough` (src/aishell/harness.clj) forwards the key by name, so the value reaches neither aishell's argv nor docker's.
- For a key the Harness does not pass through, document the config `env:` passthrough form (bare `KEY` in the array form, or `KEY:` with no value in the map form; `build-env-args` in src/aishell/docker/run.clj sends it as `-e KEY`), not a literal `KEY: value` in config.
- Fix the troubleshooting line at 988 the same way.
- Rewrite the Vertex AI examples (lines 240 and 539) to use config `mounts:` and `env:`, since the `--mount` and `--env` flags they show do not exist.

### Out of scope

- Adding an `--env` CLI flag. If one is ever wanted, it should accept a name only.
- Code changes to how keys reach docker (aix-01m8qcxs1b3g).
