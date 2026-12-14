---
id: aix-01m9thvy4an9-d3j44
ticket: aix-01m9thvy4an9
title: perfect-docs audit
type: other
created: '2026-12-14T15:13:50.036145739Z'
updated: '2026-12-14T15:13:50.036145739Z'
---

# perfect-docs audit, 2026-12-14

See the epic description for findings. Measured:
- config keys: 15 in known-keys, 15 headings in CONFIGURATION.md
- broken links: docs/HARNESSES.md:1012 -> ENVIRONMENT.md
- repeated facts: ANTHROPIC_API_KEY, --device-auth, DISABLE_AUTOUPDATER, extends: none each in README, two docs files and llm.txt
- undocumented: --json; volumes prune --yes only in TROUBLESHOOTING.md
- CI: only release.yml; no doc checks
- stale stamps: four docs say Last updated v3.8.0, llm.txt says 4.1.0
