---
id: aix-01m8rs1azx1v
title: Stop documenting `--env KEY=value` for Harness keys
status: closed
type: task
priority: 3
mode: afk
created: '2026-12-01T12:24:54.524949029Z'
updated: '2026-12-01T15:22:39.236616531Z'
closed: '2026-12-01T15:22:39.236616531Z'
tags:
- ready-for-agent
- settled
acceptance:
- title: docs/HARNESSES.md shows no `--env KEY=value` example for a Harness key; each key section shows export then a bare `aishell <harness>`.
  done: true
- title: docs/HARNESSES.md shows no `--env` or `--mount` CLI flag anywhere, since aishell has neither; the OpenCode Vertex AI example uses config `mounts:` and `env:`, and the Gemini CLI Vertex AI example shows export then a bare `aishell gemini`.
  done: true
- title: Where a key needs config `env:`, the docs show the passthrough form (bare `KEY` or `KEY:` with no value), never a literal value.
  done: true
links:
- aix-01m8qcxs1b3g
---

## Description


docs/HARNESSES.md tells users to pass a Harness key on aishell's command line with `--env KEY=value` (the Claude Code and Gemini CLI API key sections, and the "API key not recognized" troubleshooting line), and shows `--mount`/`--env` flags in both Vertex AI examples. aishell has neither flag: `global-spec` in src/aishell/cli.clj lists help, version, json, verbose, base-image, unsafe, unsafe-docker-args and name, and the dispatch drops an unknown opt without a word. So the documented command puts the key in aishell's argv, readable by any host user through `ps` or /proc/<pid>/cmdline (the exposure aix-01m8qcxs1b3g closed for docker's argv), and still does not deliver it.

### What to build

A docs-only change to docs/HARNESSES.md:

- Each API key section shows `export KEY=...` on the host, then a bare `aishell <harness>`, and no `--env` alternative. The Harness's env passthrough forwards the key by name.
- The troubleshooting line tells the user to export the key on the host before `aishell <harness>`, and, for a key the Harness does not pass through, to add it to config `env:` in the passthrough form: a bare `KEY` in the list form or `KEY:` with no value in the map form. Never a literal value.
- The OpenCode Vertex AI example uses config: `mounts:` with the service-account file as a source-only entry (same path in the container), and `env:` with `GOOGLE_APPLICATION_CREDENTIALS` in the passthrough form, so the host path the variable holds is valid inside the container.
- The Gemini CLI Vertex AI example shows `export GOOGLE_APPLICATION_CREDENTIALS=...` then a bare `aishell gemini`: when Gemini CLI is enabled, aishell passes the variable through and mounts the file it names read-only at the same path.

### Out of scope

- Adding an `--env` CLI flag. If one is ever wanted, it should accept a name only.
- Code changes to how keys reach docker (aix-01m8qcxs1b3g).

### Decisions

- The Gemini Vertex AI example needs no config: the Gemini descriptor's `:credentials-file-env` (src/aishell/harness.clj) makes `build-gcp-credentials-mount` (src/aishell/docker/run.clj) mount the file at its host path, read-only, and `GOOGLE_APPLICATION_CREDENTIALS` is in Gemini's `:env-passthrough`.
- The OpenCode example says that with Gemini CLI also enabled, aishell already mounts the file and passes the variable, so the config entries can be left out: passthrough and the credentials mount follow enabled harnesses, not the one being run.
- OpenCode's config uses a source-only mount at the file's host path rather than a fixed container path such as `/creds/gcp.json`, so the passthrough value needs no rewrite and no literal `env:` value appears.
- The Vertex AI troubleshooting table rows stay as they are; they carry no `--env` or `--mount` flag.
- No door sweep: the slice adds no rule that refuses or allows anything, and docs/agents/landing.md leaves the door-sweep slots empty.

## Notes

**2026-12-01T15:20:57.203331245Z**

Proposed amendment (land review): the OpenCode Vertex AI recipe relies on a source-only mount landing at the same path, which holds on Unix only; on Windows util/mount-dest puts it under /home/developer/<name>, so the passed-through GOOGLE_APPLICATION_CREDENTIALS path would not resolve in the container. Options: scope the recipe to Unix in the doc, or give Windows its own recipe. Landed as the Decision states.

**2026-12-01T15:22:39.236616531Z**

docs/HARNESSES.md no longer shows the nonexistent --env/--mount flags: API key sections show export then a bare aishell <harness>, the OpenCode Vertex AI example uses config mounts: and env: passthrough, the Gemini one relies on aishell's own credentials mount, and troubleshooting points to the env: passthrough form.
