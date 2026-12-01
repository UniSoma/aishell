---
id: aix-01m8q49bph3x
title: 'The aishell playbooks commands: pin and prune'
status: closed
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:02.857363293Z'
updated: '2026-12-01T00:55:25.701735498Z'
closed: '2026-12-01T00:06:31.085135193Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
- settled
acceptance:
- title: playbooks pin prints <url>#<sha> with the ref as a comment, resolving annotated tags; an unknown ref errors
  done: true
- title: pin neither edits config nor fetches
  done: true
- title: Every start stamps last use on the pins it mounts
  done: true
- title: prune removes pins unused for 30 days after confirmation, sparing declared and running-Sandbox pins
  done: true
- title: prune --all drops the age limit but still spares pins in use
  done: true
- title: Both commands appear in help and docs
  done: true
deps:
- aix-01m8q499wkem
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## Description

A new `aishell playbooks` command group, mirroring `aishell volumes`, with two commands. Today aishell fills the Playbook pin cache (`~/.aishell/cache/playbooks/<url-hash>/<sha>/`) on start and never trims it, and a user writing a git Playbook has to look up the full commit sha by hand.

**`aishell playbooks pin <url> <ref>`** resolves a tag or a branch through `git ls-remote` on the host, peeling an annotated tag to its commit, and prints a ready-to-paste entry, `- <url>#<sha>  # <ref>`, on stdout. It does not edit config and does not fetch into the cache. A ref that resolves to nothing is an error naming the URL and the ref; a git failure (network, authentication) is an error carrying git's message.

**`aishell playbooks prune [--all]`**: every start stamps last use on each cached pin it mounts. `prune` removes the pins unused for 30 days, after listing them and asking for confirmation the way `volumes prune` does. It never removes a pin the current project's config or the global config declares, or one a running Sandbox has mounted (read from Docker by the command and passed to the selection as data). `--all` drops the age limit but still spares those pins. Nothing prunes on its own.

- `aishell playbooks` and `aishell playbooks --help` print the group's help.
- Docs: both commands in CONFIGURATION.md's `playbooks` section and in the top-level help; CHANGELOG entry.

Tests use temp folders, a temp cache and local `file://` repos; no network, no Docker.

### Decisions

Carried from the epic (aix-01m8q3rdwhj4) and the earlier slices:

- `aishell.playbook` owns the rules: pin resolution, last-use stamps and prune selection. The CLI handlers sit in `aishell.cli` beside `handle-volumes`; the Docker read sits in the `aishell.docker` namespaces, and its result reaches the selection as data.
- `pin` never writes config (`--write` is out of scope) and never fills the cache. Nothing prunes automatically.
- The CLI argument stays `<ref>`; the map key `ref` and CONTEXT.md / ADR 0014 are not touched by this ticket (the rename to `pin` is a separate question with the user).

Implementation (assumed):

- `pin` runs `git ls-remote -- <url> <ref> <ref>^{}` through the existing `shell-git`/`git-env` path (location variables stripped, the user's credentials kept), in the user's home folder. From the output it takes, in gitrevisions order, the exact refname `<ref>` (a full name such as `refs/heads/x` or `HEAD`), then `refs/tags/<ref>`, then `refs/heads/<ref>`; tail matches such as `refs/tags/foo/<ref>` are ignored. A peeled `^{}` line wins over its tag object. When both a tag and a branch match with different commits, the tag's commit is printed and a warning on stderr names the branch and its sha. A non-zero git exit is an error with git's stderr; an empty match is "<ref> does not name a tag or branch in <url>". The URL is printed as given. Wrong argument count is a usage error naming the form `aishell playbooks pin <url> <ref>`. Only the entry line goes to stdout.
- Last-use stamp: the pin folder's own modification time, set with `fs/set-last-modified-time`. A git checkout in the cache is immutable after `place!`, so nothing else moves that time; a freshly fetched pin starts out recent. No sibling file and no change to the checkout.
- `resolve` adds `:pins` to the plan: the cache folder of each git Playbook, in entry order. `build-docker-args-internal` stamps every `:pins` folder that exists, after the plan has no errors and its host folders are created, before the argv is returned; this covers every start path (`aishell <harness>`, bare `aishell`, `exec`, the `vscode` Sandbox). A git Playbook whose filter selects no Skill is stamped too: it is declared by that project, so sparing it is the safe side. A failed stamp does not stop the start and prints nothing.
- Declared pins: the cache folders of the git entries in `(config/load-config project-dir)` plus those in the global config read on its own (`load-yaml-config` of the global path, already anchored), so `extends: none` still spares global pins. An entry that does not parse declares nothing. Computed through the same entry parsing `resolve` uses, so a map entry and its string form give one folder.
- Running Sandboxes' mounts: a new function in the `aishell.docker` namespaces returns the mount sources of every running container (`docker ps -q`, then `docker inspect --format` over `.Mounts` `.Source`), all containers rather than only aishell ones, which can only spare more. With no `docker` binary or no running daemon (`docker-available?` / `docker-running?`) it returns no sources, since no Sandbox can run. Any other failure of `docker ps` or `docker inspect` stops `prune` with an error before anything is listed, because the epic's "never removes a pin a running Sandbox has mounted" cannot be kept without the read.
- `prune-candidates` (in `aishell.playbook`) takes the home, now, the declared pin folders, the mount sources and `all?`, lists `<cache>/<url-hash>/<sha>` folders (names starting with `.` skipped, so a fetch's `.tmp-` folder and a prune's own folders are never touched), and returns `[{:dir :last-used}]`, oldest first. A pin is spared when it is declared, or when it is a mount source or an ancestor of one (Skill mounts are `<pin>/skills/<name>`), compared both as written and with `fs/real-path` when it resolves. Without `all?`, a pin is a candidate only when its last use is more than 30 × 24 hours before now.
- Removal: each candidate's last-use time is read again just before removal and the pin is skipped when it changed since listing (a start used it meanwhile). It is then renamed within its `<url-hash>` folder to `.prune-<sha>-<random>` and that folder deleted, so a pin folder is either whole or absent and `resolve` never reads a half-deleted checkout. A pin already gone (a second prune) is skipped silently. An `<url-hash>` folder left empty is removed. A failure names the pin and the error on stderr, the rest go on, and the command exits 1 when any failed.
- Prune output (amended 2026-12-01T00:54Z, user approved: "All as recommended."): each candidate line reads `  - <url-hash>/<sha>  last used <yyyy-mm-dd>`, with volumes prune's `  - ` prefix; a pin skipped because a start used it since listing prints `Skipping <url-hash>/<sha> (used since it was listed)`; `pin-label`, which names a pin `<url-hash>/<sha>`, lives in `aishell.playbook`, which owns the cache layout. This supersedes the candidate-line shape in the next line.
- CLI output and flags: no candidates prints "No Playbook pins to prune."; otherwise "The following Playbook pins will be removed:" then one line per pin, `<url-hash>/<sha>  last used <yyyy-mm-dd>` (the cache keeps no URL), then the prompt "Remove these pins? (y/n)" through the existing `prompt-yn`, then "Removed <url-hash>/<sha>" per pin and "Prune complete.". `--yes`/`-y` skips the prompt, as `volumes prune` does; `--all` is a boolean in the same spec. Neither command needs setup state; `--json` stays unsupported for them.
- Dispatch: `"playbooks"` joins `output/non-harness-commands` (so `--unsafe`, `--name`, `--base-image` and `--unsafe-docker-args` before it are refused like for `volumes`) and `do-dispatch*` routes it to `handle-playbooks`; an unknown subcommand errors with "Valid subcommands: pin, prune". The top-level help gains a `playbooks` line after `volumes`.
- Docs: CONFIGURATION.md's `playbooks` section gains a paragraph on both commands (pin's output and its tag-before-branch rule, the stamp, the 30-day rule, what is spared, `--all`, `--yes`); its "Git Playbooks and the cache" paragraph points at `prune`. README and HARNESSES.md are not touched. One CHANGELOG entry.
- Tests: `aishell.playbook` with a temp home and `file://` repos built in the test: `pin` on a lightweight tag, an annotated tag (peeled sha), a branch, a tag and branch of one name at different commits (tag wins, warning), an unknown ref (error), a bad URL (error with git's text); `pin` leaves the cache folder absent. `resolve` reports `:pins`. `prune-candidates` over a temp cache with set modification times: old unused pin selected, recent one spared, declared one spared, one under a mount source spared, `all?` selects the recent one but still spares declared and mounted, `.tmp-` folders ignored. Removal skips a pin whose time changed and removes an emptied `<url-hash>`. `run_playbook_test.clj`: a start through `build-docker-args` with a cached git pin moves its modification time forward. `cli_test.clj`: `playbooks pin` and `playbooks prune` dispatch; prune with stubbed Docker sources, `--yes`, and a "n" answer through `with-in-str` removing nothing; a failing Docker read stops prune; `playbooks` refuses `--name`/`--unsafe`. Runtime checks stub `run/host-env` and `playbook`'s host env where they run git; no test prints the docker argv or the environment.
- Depth: `aishell.playbook` gains `pin`, `prune-candidates`, a removal function and a stamp function, each the one entry for a rule the epic places there; the selection is a pure function over data plus a cache listing, so the CLI's Docker and prompt stay outside. The Docker read is one function next to the other `docker ps`/`inspect` readers. `playbook.clj` is about 570 lines and stays under 1000 with this slice. `all?` is a selection input, not a mode that changes the caller's path.
- No door sweep: the slice adds no access or ingress rule. `prune` deletes only folders it lists under the cache root, never a path built from user input; `pin`'s only untrusted-looking inputs are the user's own URL and ref, passed to git after `--` as data, never to a shell.
- No third-party workaround. The 30-day limit is a check the code runs on the stamp, not a bound on a derived quantity.


## Notes

**2026-11-30T23:59:59.379661860Z**

Proposed amendment (land, 2026-11-30): prune's output keeps volumes prune's shape where the Decisions give none: each candidate line reads `  - <url-hash>/<sha>  last used <date>` (the Decisions name the line without the `  - ` prefix), and a pin skipped because a start used it since listing prints `Skipping <url-hash>/<sha> (used since it was listed)`, as volumes prune prints a skip. `pin-label` (the <url-hash>/<sha> name) lives in aishell.playbook, which owns the cache layout.

**2026-12-01T00:06:07.100969538Z**

aishell playbooks pin <url> <ref> prints a ready-to-paste entry (git ls-remote on the host, annotated tags peeled, tag before branch); every start stamps last use on its cached pins; aishell playbooks prune [--all] [--yes] removes pins unused for 30 days after confirmation, sparing pins the project or global config declares and those a running container mounts; help, CONFIGURATION.md and CHANGELOG.

**2026-12-01T00:06:31.085135193Z**

aishell playbooks pin <url> <ref> prints a ready-to-paste entry (git ls-remote on the host, annotated tags peeled, tag before branch); every start stamps last use on its cached pins; aishell playbooks prune [--all] [--yes] removes pins unused for 30 days after confirmation, sparing pins the project or global config declares and those a running container mounts; help, CONFIGURATION.md and CHANGELOG.

**2026-12-01T00:55:25.701735498Z**

The user confirmed the prune-output amendment note of 2026-11-30 ("All as recommended.", user, 2026-12-01T00:54Z): candidate lines start with "  - ", a pin used since listing prints "Skipping <url-hash>/<sha> (used since it was listed)", and pin-label lives in aishell.playbook. Recorded under ### Decisions as amended.
