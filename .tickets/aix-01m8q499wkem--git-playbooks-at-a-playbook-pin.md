---
id: aix-01m8q499wkem
title: Git Playbooks at a Playbook pin
status: open
type: task
priority: 2
mode: afk
created: '2026-11-30T21:03:01.003388252Z'
updated: '2026-11-30T21:03:01.197761961Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: url#sha entries (https and scp-style) are delivered like folder Playbooks
  done: false
- title: Tags, branches and short shas are refused with a full-sha error
  done: false
- title: An uncached pin is fetched into the cache; a cached pin is reused without network
  done: false
- title: A failed direct sha fetch falls back to a full clone; the checked-out commit is verified against the pin
  done: false
- title: An unfetchable pin stops the start naming the Playbook and the git error
  done: false
- title: CONFIGURATION.md documents git entries and the cache
  done: false
deps:
- aix-01m8q4996myy
---

## Parent

Playbooks: pinned, declared Skills for every Sandbox (aix-01m8q3rdwhj4)

## What to build

A user lists `<url>#<full-sha>` in `playbooks:` and the start fetches that **Playbook pin** on the host and delivers its **Skills** like a folder Playbook's.

- String entry `url#sha`; https and scp-style (`git@host:path`) URLs.
- The pin must be a full 40-hex commit sha; tags, branches and short shas are refused with an error saying a full sha is needed.
- Cache: `~/.aishell/cache/playbooks/<url-hash>/<sha>/`, one immutable checkout per pin, filled on the host with the user's own git credentials, under any **Network mode**.
- Fetch only uncached pins; try a direct sha fetch, fall back to a full clone; verify the checkout's commit equals the pin.
- A cached pin is reused without network, so starts work offline.
- An unfetchable pin (offline, auth failure, unknown sha) stops the start naming the Playbook and the git error.
- Git Playbooks are always read-only.
- Docs: git entries, pins, cache location in CONFIGURATION.md.

Tests use local `file://` repos built in the test; no network.