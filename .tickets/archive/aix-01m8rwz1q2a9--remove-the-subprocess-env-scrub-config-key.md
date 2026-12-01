---
id: aix-01m8rwz1q2a9
title: Remove the subprocess_env_scrub config key
status: closed
type: task
priority: 2
mode: afk
created: '2026-12-01T13:33:33.794085745Z'
updated: '2026-12-01T13:46:42.529079778Z'
closed: '2026-12-01T13:46:42.529079778Z'
acceptance:
- title: validate-config warns that subprocess_env_scrub is an unknown config key; a test pins this.
  done: true
- title: With every Harness enabled, the Sandbox launch argv, exec argv and alias argv carry no CLAUDE_CODE_SUBPROCESS_ENV_SCRUB and no ignore_default_excludes, whatever config sets subprocess_env_scrub to.
  done: true
- title: bb pre-commit passes.
  done: true
- title: No line under src/, docs/ or CHANGELOG.md names subprocess_env_scrub, CLAUDE_CODE_SUBPROCESS_ENV_SCRUB or ignore_default_excludes; under test/ only the tests that pin the key's absence do.
  done: true
links:
- aix-01m8qdxxbc1j
tags:
- settled
---

## Description

### Problem

aishell@88568a1 (aix-01m8qdxxbc1j) added the `subprocess_env_scrub` config key: when on, Claude Code gets `CLAUDE_CODE_SUBPROCESS_ENV_SCRUB=1` in its Sandbox env and Codex gets `-c shell_environment_policy.ignore_default_excludes=false` in its launch and alias argv. Claude's scrub needs bubblewrap, and bubblewrap cannot create namespaces in the Sandbox (host check 2026-12-01T13:31Z), so the key works only for Codex. aishell runs several Harnesses, and a Codex-only feature is not wanted.

### What to build

Remove `subprocess_env_scrub` entirely. A config.yaml that sets it gets the ordinary unknown-key warning, and every Harness launches as it did before 88568a1: no scrub env for Claude Code, no scrub flag for Codex, in the container argv and the in-Sandbox aliases alike. The docs, the Harness pages and the CHANGELOG no longer describe the key.

### Decisions

Settled by the user (2026-12-01T13:31Z):

- Remove the key: "We have multiple harnessess. I don't want to support a feature that works only on Codex. Let's go (b) and remove the key." (user, 2026-12-01T13:31Z)
- Ruled out: keeping the key for Codex only; keeping a Claude path.

Assumed by refine (2026-12-01):

- The removal undoes 88568a1's source changes: `known-keys`, the "Valid keys" message, `either-subprocess-env-scrub`, its `merge-configs` branch and docstring line, and `resolve-subprocess-env-scrub` in src/aishell/config.clj; the `:subprocess-env-scrub` descriptor key on Claude Code and Codex, its registry comment and ns docstring words, `harness/runtime-env`, and the `:subprocess-env-scrub?` input to `launch-argv` in src/aishell/harness.clj; the `scrub?` parameter of `build-harness-runtime-env-args` (back to `(mapcat :runtime-env)`), its two callers' `scrub?` bindings and the `subprocess_env_scrub` words in `build-docker-args-internal`'s docstring in src/aishell/docker/run.clj; and the `scrub?` parameter of `container-command` in src/aishell/run.clj.
- 88568a1's neutral test refactors stay: the alias tests stay in test/aishell/docker/harness_alias_test.clj and `exit-outcome` stays in config_test.clj. Only the scrub tests go, with their now-unused helpers (`without-temp-dirs`, `every-harness-enabled` in run_test.clj), and `container-command` / `runtime-env-args` calls drop their scrub argument.
- The CHANGELOG entry is deleted, not answered with a "Removed" entry: the key sits under [Unreleased] and no tag contains 88568a1.
- Doc removals: the TOC line, merge-table row, merge comment, config example block and the `### subprocess_env_scrub` section in docs/CONFIGURATION.md; the two "Opt-in credential scrub" paragraphs in docs/HARNESSES.md; the `:subprocess-env-scrub` row in docs/DEVELOPMENT.md. No ADR or glossary names the key.
- No door sweep: the change removes a key and adds no access rule.

## Notes

**2026-12-01T13:46:42.529079778Z**

Removed the subprocess_env_scrub config key, its Harness registry entries, its docs and its CHANGELOG entry; a config that sets it now gets the unknown-key warning and every Harness launches without a scrub.
