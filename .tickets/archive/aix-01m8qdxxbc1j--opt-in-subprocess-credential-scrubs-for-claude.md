---
id: aix-01m8qdxxbc1j
title: Opt-in subprocess credential scrubs for Claude Code and Codex
status: closed
type: feature
priority: 3
mode: afk
created: '2026-11-30T23:51:33.484522422Z'
updated: '2026-12-01T13:33:34.026126459Z'
closed: '2026-12-01T12:35:41.714275270Z'
tags:
- ready-for-agent
- settled
acceptance:
- title: With the key absent, the docker argv and env for every Harness, and the alias argv, are byte-identical to today; a test pins this.
  done: true
- title: With the key on, Claude Code's runtime env holds CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1.
  done: true
- title: With the key on, Codex's launch argv holds -c shell_environment_policy.ignore_default_excludes=false in both the container argv and the harness alias argv.
  done: true
- title: docs/CONFIGURATION.md, docs/HARNESSES.md and CHANGELOG.md describe the key, its default, and the side effects (other KEY/SECRET/TOKEN variables stripped, Claude's Bash PID namespace on Linux and sandbox auto-allow off, GitHub tokens kept).
  done: true
- title: With subprocess_env_scrub true in either the global or the project config, the merged config has it on, and a project false does not turn off a global true; a test pins this.
  done: true
deps:
- aix-01m8qcxs1b3g
links:
- aix-01m8rwz1q2a9
---

## Description



### Problem

Claude Code and Codex each ship a switch that strips credential-named variables from the environment their Bash/shell tool children get. aishell sets neither, so a Harness API key that reaches the container (see aix-01m8qcxs1b3g) is also visible to every command the agent runs. The user wants both scrubs available but off unless asked for.

### What to build

A config key, off by default. When on:

- Claude Code gets `CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1` in its runtime env (the `:runtime-env` path, src/aishell/harness.clj descriptors and `build-harness-runtime-env-args` in src/aishell/docker/run.clj at HEAD bc0128d).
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

Assumed by refine (2026-12-01):

- The two scrubs are data on their descriptors in the registry (src/aishell/harness.clj), one new descriptor key holding the extra runtime env (Claude) or extra fixed args (Codex) applied only when the key is on; no harness id is named in src/aishell/docker/run.clj.
- `launch-argv` takes one more input, `:subprocess-env-scrub?`, so the container argv (`container-command` in src/aishell/run.clj) and the alias argv (`build-harness-alias-env-args` in src/aishell/docker/run.clj) both get the Codex flag from the one interpreter and cannot drift. The Codex flag sits right after the existing fixed args, before `harness_args` defaults and CLI args.
- Claude's `CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1` is emitted beside `build-harness-runtime-env-args`, after config `env` and before `docker_args`, as ADR 0008 orders `:runtime-env`; the ADR is not changed.
- `merge-configs` in src/aishell/config.clj gets a `subprocess_env_scrub` branch beside `security_profile`'s, and the key joins `known-keys` and the "Valid keys" message.
- A value other than true, false or absent is refused at launch with an error naming the key, as an unknown `security_profile` is, so a typo never leaves a user who asked for the scrub without it.
- The key is not shown in `aishell info` or `aishell check`.
- No door sweep: the key adds no access or ingress rule.

### Out of scope

- Gemini, OpenCode, pi, omp and Copilot: none has a verified scrub.
- Passing keys by name to docker (aix-01m8qcxs1b3g, which this depends on).

### Links

- Research: Iris wiki page `history/2026-11-harness-keys-without-env.md` (the aishell Iris wiki).



## Notes

**2026-11-30T23:51:33.677057379Z**

Host check for the user (not an acceptance criterion; the sandbox has no Docker): with the key on, start a Claude Code session in the Sandbox with a Harness key set, and ask Claude to run in its Bash tool: sh -c 'test -n "$ANTHROPIC_API_KEY" && echo set || echo scrubbed'. Expect "scrubbed". Also confirm ps inside that Bash tool shows only its own processes.

**2026-12-01T12:35:41.714275270Z**

Added the subprocess_env_scrub config key, off by default and on when either config turns it on: Claude Code gets CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1 and Codex gets -c shell_environment_policy.ignore_default_excludes=false in its launch and alias argv; a non-boolean value stops the launch.
