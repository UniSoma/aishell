---
id: aix-01m8q499wkem
title: Git Playbooks at a Playbook pin
status: closed
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:01.003388252Z'
updated: '2026-11-30T23:51:52.531488042Z'
closed: '2026-11-30T23:25:21.990220954Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
- settled
acceptance:
- title: url#sha entries (https and scp-style) are delivered like folder Playbooks
  done: true
- title: Tags, branches and short shas are refused with a full-sha error
  done: true
- title: An uncached pin is fetched into the cache; a cached pin is reused without network
  done: true
- title: A failed direct sha fetch falls back to a full clone; the checked-out commit is verified against the pin
  done: true
- title: An unfetchable pin stops the start naming the Playbook and the git error
  done: true
- title: CONFIGURATION.md documents git entries and the cache
  done: true
deps:
- aix-01m8q4996myy
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## Description

A user lists `<url>#<full-sha>` in `playbooks:` (project or global config) and the next start fetches that **Playbook pin** on the host, if the cache lacks it, and delivers its **Skills** exactly as a folder Playbook's: same layout rules, same read-only per-Skill mounts under `~/.agents/skills`, same Claude `--add-dir` folder. Today `aishell.playbook/resolve` skips every entry that holds a `#` with no message; this ticket makes those entries work.

- A string entry with a `#` is a git Playbook: the URL is everything before the last `#`, the pin everything after. Any URL git accepts works, https and scp-style (`git@host:path`) included; `file://` serves the tests.
- The pin must be a full 40-hex commit sha. A tag, a branch, a short sha, an empty pin or an empty URL stops the start with an error naming the Playbook and saying a full commit sha is needed.
- Cache: `~/.aishell/cache/playbooks/<url-hash>/<sha>/`, one immutable checkout per pin, filled on the host with the user's own git and credentials, before `docker run`, so it works under every **Network mode**.
- Only uncached pins are fetched. A direct fetch of the sha comes first; when it fails, a full clone follows. The checked-out commit must equal the pin.
- A cached pin is reused without touching the network, so starts work offline once the cache holds the pin.
- A pin that cannot be fetched (offline, auth failure, unknown sha) stops the start, naming the Playbook and git's error.
- Layout errors in a fetched pin (Skill folder without `SKILL.md`, `name` missing or not matching its folder) stop the start as they do for folder Playbooks.
- Git Playbooks are always read-only.
- Every start path that builds the docker argv fetches and refuses alike: `aishell <harness>` and bare `aishell`, `aishell exec`, the `vscode` Sandbox.
- Docs: CONFIGURATION.md's `playbooks` section covers git entries, pins and the cache location; CHANGELOG entry.

Tests use local `file://` repos built in the test; no network, no Docker.

### Decisions

Carried from the epic (aix-01m8q3rdwhj4) and the first slice (aix-01m8q4996myy):

- `aishell.playbook` owns every Playbook rule; `resolve` reads the filesystem and the cache, never the network, and returns data. `fetch!` fills the cache for the pins the plan reports as uncached.
- Start order: resolve, refuse on errors, fetch missing pins (refuse on failure), resolve again, build the argv. The first four steps live in `aishell.playbook/prepare!`, called once from `build-docker-args-internal` (`aishell.docker.run`), which every start path shares, so run, exec and vscode fetch and refuse alike (amended 2026-11-30T23:51Z, user approved). `run.clj`'s second `resolve` (for `--add-dir`) runs after the builder and finds the pins cached.
- Every Skill mount stays read-only; writable Playbooks are aix-01m8q49ap7bd and never apply to git entries.

Implementation (assumed):

- The pin check lives in `resolve` as a plan error, not in `config/validate-config`: that function only warns and never stops a start, and the folder slice put its refusals in `resolve` too. (The epic's line puts entry-shape validation at config validation; the code forces this move.)
- A pin is 40 characters of `[0-9a-fA-F]`, lowercased for the cache key and the commit comparison. A 64-hex SHA-256 object name is refused like any other non-40-hex pin.
- `resolve` keeps its `[config project-dir home]` signature; the cache root is `<home>/.aishell/cache/playbooks`, from a public `playbook/cache-root` fn, so tests point it at a temp home as the folder tests do.
- `<url-hash>` is the first 16 hex characters of the SHA-256 of the URL exactly as written (before the last `#`). Two spellings of one repository are two cache entries.
- The plan gains `:fetch`, the distinct uncached pins as `{:playbook entry :url :sha :dir}` in entry order, and `:playbooks`-order Skills read from the cache dir with the folder slice's `check-skill` rules. A pin is cached when its `<sha>` folder exists.
- `fetch!` takes the plan's `:fetch` list and returns nil, or the first failure as `{:playbook :error}` with git's stderr; the builder stops on it through `output/error` naming the Playbook. It stops at the first failure; pins fetched before it stay cached.
- Each fetch works in a fresh temp folder beside the target (`<url-hash>/.tmp-<random>`): `git init`, `git fetch --depth 1 -- <url> <sha>`, `git checkout --detach FETCH_HEAD`; on any failure of those, the temp folder is emptied and `git clone --no-checkout -- <url> <tmp>` then `git -C <tmp> checkout --detach <sha>` follow. `git rev-parse HEAD` must equal the pin, else the fetch fails with both shas named. Then `.git` is deleted and the temp folder is renamed to `<sha>`. The temp folder is removed on every failure.
- `--` precedes the URL in every git call, so an entry that starts with `-` cannot pass git an option. The sha is hex-checked before any git call.
- A git Playbook's Skill folder that is a symlink leading outside the checkout is a layout error naming the Skill, so `resolve` can only mount the tree checked out at the declared sha (amended 2026-11-30T23:51Z, user approved).
- Two starts fetching the same pin at once: each fetches into its own temp folder and places it with `Files/move`, which fails when `<sha>` already exists; the loser deletes its own copy and goes on with the cached one, so no second copy lands inside the first. `:fetch` is unique by cache folder (amended 2026-11-30T23:51Z, user approved).
- git runs through `babashka.process` with the user's environment minus the variables that relocate a repository (`GIT_DIR`, `GIT_WORK_TREE`, `GIT_INDEX_FILE` and the like), so a `GIT_DIR` set by a hook cannot redirect a fetch; credential and ssh variables pass (amended 2026-11-30T23:51Z, user approved). stdin is inherited and stdout/stderr captured; git's own credential and ssh prompts use the terminal as they do for the user's git. No aishell timeout wraps git.
- One stderr line per fetched pin, `Fetching Playbook <entry>`, outside verbose mode, since a fetch can take time; silent in JSON mode like `output/warn`. A cached pin prints nothing.
- `folder-entry?`'s docstring loses its pointer to this ticket; `anchor-global-entries` already leaves `#` entries as written.
- Tests: `aishell.playbook` through `resolve` and `fetch!` with `file://` repos built in a temp folder by the test (git in the sandbox, no network): an uncached pin is fetched and its Skills appear in the second plan; a cached pin is reused after the source repo is deleted; an unknown sha fails naming the Playbook and git's error after both attempts ran; a fetch whose direct step fails falls back to the clone and succeeds (the direct step is failed with `with-redefs`, because a local `file://` server under protocol v2 serves any sha: measured with git 2.47.3, a non-tip sha was fetched directly even with `uploadpack.hideRefs` set, and refused only under `protocol.version=0`); a commit mismatch fails the verification (stubbed `rev-parse`). `run_playbook_test.clj` sends a git entry through `build-docker-args` (mounts appear) and an invalid pin through `build-docker-args-for-exec` (refused). Runtime checks stub host-env; no test prints the docker argv or the environment.
- Depth: `fetch!` is the second interface function of `aishell.playbook` the epic names; one call hides two git strategies, verification, atomic placement and concurrent fills. No new module or seam is added. `run.clj` and `docker/run.clj` gain only the fetch-and-re-resolve step.

Door sweep (the slice adds a refuse rule, a host write and a host network fetch; `docs/agents/landing.md` leaves the project slots empty):

- Rule: a git Playbook's Skills reach the Sandbox only from a cache folder named by a full 40-hex pin and created by renaming a checkout verified at that pin; any other pin, or a fetch that fails, stops the start.
- Doors: `aishell <harness>`/bare `aishell` (`run.clj` → `build-docker-args`), `aishell exec` (`build-docker-args-for-exec`), the `vscode` Sandbox (`vscode.clj` → `build-docker-args`); all reach `build-docker-args-internal`. `run.clj`'s second `resolve` only reads the plan after the builder succeeded. `aishell attach` builds no mounts. `aishell check` showing git Playbooks is aix-01m8q49bef2s.
- Variants (search `rg -n '"git"' src`: `docker/run.clj:24` `git config`, `docker/run.clj:46` `git rev-parse --git-common-dir`, `detection/gitignore.clj:22` `git check-ignore`, `check.clj:304` `fs/which "git"`): each runs git on fixed arguments against the project folder and fetches nothing, so no config URL reaches them. Search `rg -n 'cache' src` finds no other host cache aishell fills. All stay out of the slice.
- Read from untrusted input: the entry string (URL and pin), git's exit codes and stderr, the fetched tree's `skills/` folders and `SKILL.md` names. The cache path is built from two hex strings (URL hash, pin), so no entry can place a folder outside the cache root.
- Cost one caller can cause: the config author can make one start clone a repository of any size into the cache (the full-clone fallback fetches every ref). The slice bounds no asset; trimming the cache is `aishell playbooks prune`, aix-01m8q49bph3x.
- 1. Trusted: the merged config (declaring a Playbook means trusting it, epic story 52), the user's git and credentials, and `git rev-parse HEAD` in the checkout. 2. Boundary: remote git server to the host cache over the network, then host cache to container through read-only bind mounts. 3. The pin check lives in `playbook/resolve`, the verification in `playbook/fetch!`; the stop is in `build-docker-args-internal`, before any host folder or argv is built. 4. Mechanism: the pin is the cache key and a `<sha>` folder appears only by renaming a verified checkout, so a cached pin is a verified pin and `resolve` can only mount the tree checked out at the declared sha.
- Refused-case tests, written first: a tag, a branch, a short sha and an empty pin each give a `resolve` error naming the Playbook and "full commit sha", with no git call; an invalid pin sent through `build-docker-args-for-exec` calls `output/error` and returns no argv; an unknown sha stops naming the Playbook and git's error; a commit mismatch leaves no `<sha>` folder.

## Notes

**2026-11-30T23:22:12.055262206Z**

Proposed amendment (land, 2026-11-30): review fixes kept to the Decisions as written, recorded here so their wording can follow. (1) Each fetch works in its temp folder: git runs with the host environment minus the variables that relocate a repository (GIT_DIR, GIT_WORK_TREE, GIT_INDEX_FILE, ...), so a GIT_DIR set by a hook cannot redirect it; credentials and ssh variables pass. (2) The door sweep's mechanism, 'resolve can only mount the tree checked out at the declared sha': a git Playbook's Skill folder that is a symlink leading outside the checkout is a layout error naming the Skill. (3) The start order lives in a new aishell.playbook/prepare! (resolve, fetch!, resolve), called once from build-docker-args-internal (depth-review seam placement). (4) place! uses Files/move, which fails on an existing <sha>; fs/move nested the loser's copy inside it. :fetch is unique by cache folder.

**2026-11-30T23:25:21.990220954Z**

Git Playbooks at a pin: url#<full sha> entries are fetched on the host into ~/.aishell/cache/playbooks/<url-hash>/<sha>/ (direct sha fetch, full-clone fallback, commit verified, atomic placement), reused offline, and delivered like folder Playbooks; non-sha pins and unfetchable pins stop every start path; docs and CHANGELOG.

**2026-11-30T23:51:52.531488042Z**

2026-11-30T23:51Z: the user confirmed the four amendment notes (GIT_DIR-style variables stripped, symlink escape is a layout error, prepare! start order, no double cache copy): "4. yes"
