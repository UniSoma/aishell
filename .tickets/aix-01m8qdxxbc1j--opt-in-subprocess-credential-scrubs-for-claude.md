---
id: aix-01m8qdxxbc1j
title: Opt-in subprocess credential scrubs for Claude Code and Codex
status: open
type: feature
priority: 3
mode: afk
created: '2026-11-30T23:51:33.484522422Z'
updated: '2026-12-01T12:25:09.521581602Z'
tags:
- ready-for-agent
acceptance:
- title: With the key absent, the docker argv and env for every Harness, and the alias argv, are byte-identical to today; a test pins this.
  done: false
- title: With the key on, Claude Code's runtime env holds CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1.
  done: false
- title: With the key on, Codex's launch argv holds -c shell_environment_policy.ignore_default_excludes=false in both the container argv and the harness alias argv.
  done: false
- title: docs/CONFIGURATION.md, docs/HARNESSES.md and CHANGELOG.md describe the key, its default, and the side effects (other KEY/SECRET/TOKEN variables stripped, Claude's Bash PID namespace on Linux and sandbox auto-allow off, GitHub tokens kept).
  done: false
deps:
- aix-01m8qcxs1b3g
---

## Description

### Problem

Claude Code and Codex each ship a switch that strips credential-named variables from the environment their Bash/shell tool children get. aishell sets neither, so a Harness API key that reaches the container (see aix-01m8qcxs1b3g) is also visible to every command the agent runs. The user wants both scrubs available but off unless asked for.

### What to build

A config key, off by default. When on:

- Claude Code gets `CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1` in its runtime env (the `:runtime-env` path, src/aishell/harness.clj descriptors and `build-harness-runtime-env-args` in src/aishell/docker/run.clj at HEAD 6f66280).
- Codex gets `-c shell_environment_policy.ignore_default_excludes=false` in its fixed args (the `:fixed-args` path, src/aishell/harness.clj, read by `launch-argv`), in both the container argv and the harness alias argv.

When the key is absent, argv and env stay byte-identical to today.

Side effects to document in docs/CONFIGURATION.md and docs/HARNESSES.md:

- Both scrubs also strip other variables whose names contain KEY, SECRET or TOKEN, for example an `NPM_TOKEN` passed through config `env:`.
- Claude's scrub gives Bash its own PID namespace on Linux (`ps`/`kill` cannot see processes outside it) and turns off sandbox auto-allow.
- GitHub tokens are kept by both.

### Decisions

Settled by the user (2026-11-30T23:51Z):

- One config key, off by default, opt-in; when on it sets Claude Code's `CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1` (runtime env) and Codex's `shell_environment_policy.ignore_default_excludes=false` (fixed args, `-c`) ("5. let's make off by default, opt-in", user, 2026-11-30).

Settled by the user (2026-12-01T12:24Z, "agree to all"):

- The key is `subprocess_env_scrub`, a top-level boolean in config.yaml, default off.
- Merge: the key is on when either the global or the project config turns it on, in security_profile's stricter-wins style; a project config cannot turn off a global opt-in.

### Out of scope

- Gemini, OpenCode, pi, omp and Copilot: none has a verified scrub.
- Passing keys by name to docker (aix-01m8qcxs1b3g, which this depends on).

### Links

- Research: Iris wiki page `history/2026-11-harness-keys-without-env.md` (the aishell Iris wiki).

## Notes

**2026-11-30T23:51:33.677057379Z**

Host check for the user (not an acceptance criterion; the sandbox has no Docker): with the key on, start a Claude Code session in the Sandbox with a Harness key set, and ask Claude to run in its Bash tool: sh -c 'test -n "$ANTHROPIC_API_KEY" && echo set || echo scrubbed'. Expect "scrubbed". Also confirm ps inside that Bash tool shows only its own processes.
