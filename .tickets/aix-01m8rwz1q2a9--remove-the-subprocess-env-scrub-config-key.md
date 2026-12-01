---
id: aix-01m8rwz1q2a9
title: Remove the subprocess_env_scrub config key
status: open
type: task
priority: 2
mode: afk
created: '2026-12-01T13:33:33.794085745Z'
updated: '2026-12-01T13:33:34.026126459Z'
acceptance:
- title: No source, test, doc or CHANGELOG line outside .tickets/ names subprocess_env_scrub, CLAUDE_CODE_SUBPROCESS_ENV_SCRUB or ignore_default_excludes.
  done: false
- title: A config.yaml that sets subprocess_env_scrub is reported as an unknown key, like any other unknown key.
  done: false
links:
- aix-01m8qdxxbc1j
---

## Description

### Problem

aishell@88568a1 (aix-01m8qdxxbc1j) added the `subprocess_env_scrub` config key: when on, Claude Code gets `CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1` and Codex gets `-c shell_environment_policy.ignore_default_excludes=false`. Claude's scrub needs bubblewrap, and bubblewrap cannot create namespaces in the Sandbox (host check 2026-12-01T13:31Z), so the key works only for Codex. aishell runs several Harnesses, and a Codex-only feature is not wanted.

### What to build

Remove `subprocess_env_scrub` entirely:

- the config key (`known-keys`, the "Valid keys" message, the `merge-configs` branch, `resolve-subprocess-env-scrub`) in src/aishell/config.clj;
- the `:subprocess-env-scrub` entries on the Claude Code and Codex descriptors in the Harness registry (src/aishell/harness.clj), and the `:subprocess-env-scrub?` input to `launch-argv` and `runtime-env`;
- its callers in src/aishell/docker/run.clj and src/aishell/run.clj;
- its tests;
- its docs (docs/CONFIGURATION.md, docs/HARNESSES.md, docs/DEVELOPMENT.md) and its CHANGELOG entry.

### Decisions

Settled by the user (2026-12-01T13:31Z):

- Remove the key: "We have multiple harnessess. I don't want to support a feature that works only on Codex. Let's go (b) and remove the key." (user, 2026-12-01T13:31Z)
- Ruled out: keeping the key for Codex only; keeping a Claude path.

