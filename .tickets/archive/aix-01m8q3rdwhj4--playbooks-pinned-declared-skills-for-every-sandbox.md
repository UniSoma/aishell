---
id: aix-01m8q3rdwhj4
title: 'Playbooks: pinned, declared Skills for every Sandbox'
status: closed
type: epic
priority: 2
mode: afk
created: '2026-11-30T20:53:48.049339715Z'
updated: '2026-12-01T11:57:05.603684126Z'
closed: '2026-12-01T11:57:05.603684126Z'
tags:
- ready-for-agent
acceptance:
- title: The user reruns host check 1 cases B, D and E (wip/land/playbooks-host-check-1.sh) against the built feature and the result is recorded on the epic
  done: true
- title: The user runs host check 3 (wip/land/playbooks-host-check-3.sh) and the result is recorded on the epic
  done: true
- title: The user runs the duplicate mount point host check (`docker run --rm -v /tmp:/x --mount type=tmpfs,destination=/x alpine true`) and the result is recorded on the epic
  done: true
---

## Problem Statement

A project's Skills are not part of its declared environment. Today a Skill reaches a **Sandbox** only by being in the user's own host folders (`~/.claude/skills`, a host-mounted `~/.agents`, …), so two people on the same project get different Skills, a Skill can change under a project without anyone noticing, and a team has no way to say "this project uses these Skills, at this version". A user who keeps personal Skills in a host folder and lets agents edit them has no supported way to do that alongside shared ones.

## Solution

A project (or a user, globally) lists **Playbooks** in `config.yaml`: git repositories held at a **Playbook pin** (a full commit sha), or local folders. Each Playbook carries **Skills** under `skills/<name>/SKILL.md`. On start, aishell fetches missing pins on the host into a shared cache and makes every selected Skill visible to every enabled **Harness** in the Sandbox, without writing to the user's host folders or the project. Mounting a folder Playbook's host folder read-write through `mounts` lets agents edit and create personal Skills from inside the Sandbox, while every Playbook mount stays read-only. `aishell check` shows what a Sandbox will get, `aishell playbooks pin` turns a tag into a pin, and `aishell playbooks prune` trims the cache.

See ADR 0014 for why pins are shas only and why aishell owns `~/.agents/skills`.

## User Stories

1. As a project maintainer, I want to declare git Playbooks in the project's `.aishell/config.yaml`, so that everyone on the project gets the same Skills.
2. As a project maintainer, I want each git Playbook held at a full commit sha, so that the Skills a project gets never change unless someone edits the config.
3. As a project maintainer, I want tags, branches and short shas refused as pins, with an error saying a full sha is needed, so that drift cannot creep in.
4. As a project maintainer, I want to write a Playbook as a short string (`url#sha` or a path), so that the common case is one line.
5. As a project maintainer, I want a map form (`source`, `pin`, `skills`, `name`), so that I can select Skills or name a Playbook (amended 2026-12-01T00:08Z, user approved: "1. (b)"; `writable` dropped 2026-12-01T01:48Z, user decision: "go with this and let's support colon-in-a-skill-name").
6. As a project maintainer, I want a `skills:` filter to pick only some Skills from a Playbook, so that I don't import Skills the project doesn't want.
7. As a project maintainer, I want a filter naming a Skill the Playbook doesn't contain to stop the start, so that a typo doesn't silently drop a Skill.
8. As a user, I want to declare Playbooks in my global `~/.aishell/config.yaml`, so that my personal Skills follow me into every project.
9. As a user, I want global and project Playbooks combined under `extends: global` and the global ones dropped under `extends: none`, so that Playbooks follow the same merge rules as other lists.
10. As a user, I want exact duplicate entries merged (with their `skills:` filters combined), so that listing my global Playbook in a project too is harmless.
11. As a user, I want the same repository at two different pins treated as two Playbooks, so that I can take different Skills from different revisions when they don't collide.
12. As a Playbook author, I want to point a project at a local folder, so that I can try Skills before I commit and pin them.
13. As a Playbook author, I want a relative folder path resolved against the project folder (or `~/.aishell/` in the global config) and `~` expanded, so that paths mean what they look like.
14. As a Playbook author, I want edits in a local folder Playbook visible in the Sandbox at once, so that the authoring loop needs no restart for existing Skills.
15. As a Playbook author, I want a fixed layout (`skills/<name>/SKILL.md`, one level deep, no manifest), so that a Playbook is easy to make and every Harness can discover its Skills.
16. As a Playbook author, I want a Skill folder without `SKILL.md` reported as an error, so that broken Skills are caught.
17. As a Playbook author, I want a `SKILL.md` whose `name` is missing or differs from its folder reported as an error, so that a Skill has the same name in every Harness.
18. As a user, I want missing pins fetched on the host with my own git credentials, so that private Playbooks work and the Sandbox needs no credentials or egress for them.
19. As a user, I want Playbooks fetched on the host regardless of **Network mode**, so that Playbooks work under `allowlist` and `none`.
20. As a user, I want a cached pin reused without touching the network, so that starts are fast and work offline once the cache is filled.
21. As a user, I want aishell to fall back to a full clone when a server won't fetch a sha directly, so that self-hosted git servers work.
22. As a user, I want a pin that can't be fetched (offline, auth failure, unknown sha) to stop the start with the Playbook and the git error named, so that a project never starts with part of its environment missing.
23. As a user, I want a missing local folder to stop the start, so that a moved folder doesn't silently drop Skills.
24. As a Claude Code user, I want Playbook Skills visible in Claude Code, so that Playbooks work for the Harness that doesn't read `~/.agents/skills`.
25. As an OpenCode, Codex, Gemini, Copilot, pi or omp user, I want Playbook Skills visible through `~/.agents/skills`, so that every Harness sees the same Skills.
26. As a user, I want every enabled Harness to see every selected Skill, so that switching Harness doesn't change what the agent can do.
27. As a user, I want Playbooks never to write into my host Harness config folders or my project, and to add nothing to a host bind that covers `~/.agents` beyond the empty `~/.agents/skills` folders Docker would otherwise create, now owned by me, so that using Playbooks leaves no root-owned residue on my machine and a read-only mount still starts.
28. As a user with no Playbooks, I want aishell to behave exactly as it does today, so that the feature costs me nothing until I use it.
29. As a user who mounts host `~/.agents` through `mounts`, I want a warning when Playbooks hide my host `~/.agents/skills` and none of my Playbooks is that folder, so that I know to declare it.
30. As a user who keeps personal Skills in `~/.agents/skills`, I want to declare `~/.agents` as a global folder Playbook, so that my personal Skills come back through the same path as every other Playbook.
31. As a user, I want to declare my Skills folder as a Playbook and also mount the same host folder read-write through `mounts`, so that agents can improve my personal Skills from inside the Sandbox under the safeguards of `mounts`.
32. As a user, I want every Playbook mounted read-only, so that the cache stays an exact copy of the pin and an agent cannot widen the Sandbox's mounts through a Playbook.
33. As a user, I want edits an agent makes at the read-write mount path to show at once in that Playbook's Skills, so that improvements persist on the host and work in the same session.
34. (dropped 2026-12-01T01:48Z: new Skills are created at the `mounts` path)
35. (dropped 2026-12-01T01:48Z: the user's `mounts` entry names the path)
36. As a skill-authoring agent, I want to link a new Skill from the read-write mount into `~/.agents/skills` with `ln -s` (`ln -s ~/my-skills/skills/new ~/.agents/skills/new`), so that Harnesses can use it in the same session.
37. As a user, I want a Skill created in a Playbook's folder during a session to appear on its own after the next start, so that the link is only a bridge.
38. As a user, I want a linked Skill that breaks the layout rules caught at the next start, with the Skill named, so that I can fix it.
39. As a user, I want two Playbooks providing the same Skill name to stop the start with both named, so that which Skill an agent runs is never ambiguous.
40. As a user, I want a warning when a Playbook Skill shares its name with one in a Harness's own host skills folder, so that I know a personal Skill may shadow or be shadowed.
41. As a user, I want Playbooks named (defaulting to the folder or repo basename) and two Playbooks with the same name refused, so that errors and `aishell check` name each Playbook unambiguously.
42. As a user, I want `aishell check` to list each Playbook with its source, pin or path, and selected Skills, so that I can see what a Sandbox will get without starting one.
43. As a user, I want `aishell check` to report layout errors in cached pins and folders and the warnings above, so that problems show before a start.
44. As a user, I want `aishell check` never to touch the network, showing an uncached pin as "will fetch on start", so that a check is fast and side-effect free.
45. As a project maintainer, I want `aishell playbooks pin <url> <ref>` to print a ready-to-paste entry with the sha and the ref as a comment, so that pinning by sha is not a chore.
46. As a project maintainer, I want `pin` to accept a tag or a branch and resolve annotated tags to their commit, so that I can pin whatever I'm looking at.
47. As a project maintainer, I want `pin` not to edit my config or fill the cache, so that my YAML comments survive and the command stays predictable.
48. As a user, I want every start to record when it last used each cached pin, so that pruning knows what's stale.
49. As a user, I want `aishell playbooks prune` to remove pins unused for 30 days after listing them and asking, so that the cache doesn't grow forever.
50. As a user, I want `prune` never to remove a pin the current project or the global config declares, or one a running Sandbox has mounted, so that pruning never breaks a running or about-to-run Sandbox.
51. As a user, I want `prune --all` to drop the age limit but still spare pins in use, so that I can clear the cache in one go.
52. As a user, I want declaring a Playbook to mean trusting it, with no Refused-entry checks or extra prompts, so that Playbooks work like my own Project extension.
53. As an Attached-session user, I want the same Skills as the Owning session, so that `aishell attach` and `aishell vscode` see what the Sandbox got.
54. As a user of either **Claude isolation** mode, I want Playbook Skills delivered the same way, so that isolation and Playbooks are independent.
55. As a Playbook author, I want Skill folder names to follow the Agent Skills spec (a-z, 0-9 and -), with a name that breaks it stopping the start naming the Skill, so that every Harness loads the same Skills (amended 2026-12-01T02:07Z, user decision: "yes").

## Implementation Decisions

- **New module `aishell.playbook`**, the one deep module for this feature. Its interface:
  - `resolve`: merged config, project folder, home folder, cache root → a *delivery plan*. It reads the filesystem and the cache but never the network. The plan holds each Playbook (name, source kind, source, pin or path, selected Skills, cached or not), each selected Skill's host path, the Sandbox mount targets (per-Skill mounts under `~/.agents/skills`, Claude's `--add-dir` folder and its `.claude/skills` link), and the errors and warnings that apply.
  - `fetch!`: fills the cache for every pin the plan reports as uncached; tries a direct sha fetch first and falls back to a full clone; verifies the checked-out commit equals the pin; returns or raises per-Playbook failures with the git error.
  - `pin`: url + ref → the ready-to-paste entry, via `git ls-remote` on the host (annotated tags peeled to their commit); refuses a ref that resolves to nothing.
  - `prune-candidates`: cache contents, now, declared pins, pins mounted by running Sandboxes, `all?` → the pins to remove.
  - Recording last use of a pin at start.
- **Config**: `playbooks` joins the known keys and the "Valid keys" message. It is a list, so it concatenates under `extends: global` and is replaced under `extends: none`. Validation of entry shape (string or map, allowed map keys, full 40-hex sha for git) happens at config validation; dedupe and name and Skill collisions happen in `resolve` after the merge.
- **Entry forms**: string `url#sha` (git) or a path with no `#` (folder); map `{source, pin, skills, name}` (amended 2026-12-01T00:08Z, user approved: "1. (b)"). scp-style git URLs (`git@host:path`) are supported, which is why `#` and not `:` separates the pin.
- **Dedupe**: exact duplicates (same source and same pin or path) merge; their `skills:` filters union, where no filter means all.
- **Cache**: `~/.aishell/cache/playbooks/<url-hash>/<sha>/`, one immutable checkout per pin, populated only on the host.
- **Delivery (docker run)**: when the plan has any Skills, `build-docker-args` adds a container-only, Sandbox-user-writable folder at `~/.agents/skills` (a tmpfs at Docker's default mode 1777, hiding any host-mounted `~/.agents/skills`; nothing else of a host `~/.agents` mount is affected), one read-only -v mount per selected Skill inside it, and an env var naming the Claude `--add-dir` folder, which the entrypoint creates with its `.claude/skills` symlink to `~/.agents/skills`. When a `mounts` entry binds a host folder that covers `~/.agents/skills` but lacks it, aishell first creates the missing folders on the host, owned by the user (ADR 0014). With no Playbooks the argv is byte-identical to today's.
- **Writable Skills**: no Playbook mount is read-write. A user who wants agents to edit or add Skills mounts the Playbook's host folder read-write through `mounts`, where the usual `mounts` checks and warnings apply; a new Skill reaches the session through `ln -s` into `~/.agents/skills` and becomes a Playbook Skill at the next start.
- **Claude launch argv**: Claude Code's launch argv gains `--add-dir <folder>` when the plan has Skills, in both the container launch path and the shell alias, which stay byte-identical to each other. The plan's presence must reach the argv builder for both paths.
- **Start sequence**: resolve → refuse on errors → fetch missing pins (refuse on failure) → re-resolve → print warnings → build docker args → record last use. `aishell attach` and `aishell vscode` joining a running Sandbox inherit its mounts; `aishell vscode` starting a Sandbox runs the same sequence.
- **Errors (refuse start)**: invalid entry or pin, missing folder, unfetchable pin, Skill folder without `SKILL.md`, `SKILL.md` with missing or mismatched `name`, a Skill folder name breaking the Agent Skills name rule, filter naming a missing Skill, two Playbooks with the same name, two Playbooks providing the same Skill name.
- **Warnings**: a `mounts` entry covering host `~/.agents` or `~/.agents/skills` that no declared Playbook is; a Playbook Skill sharing a name with one in an enabled Harness's own host skills folder.
- **Trust**: Playbook mounts are never **Refused entries** and bypass the dangerous-mount warnings; declaring one means trusting it.
- **`aishell check`**: a Playbooks section rendering the plan from `resolve` (no fetch): each Playbook with source, pin or path, selected Skills or "will fetch on start", plus errors and warnings. Errors fail the check like other config errors.
- **CLI**: a new `aishell playbooks` command group mirroring `aishell volumes`, with `pin <url> <ref>` and `prune [--all]`. `prune` lists what it will remove and asks for confirmation the way `volumes prune` does; running Sandboxes' mounted pins are read from Docker by the command and passed to `prune-candidates` as data.
- **Docs**: CONFIGURATION.md gains a Playbooks section (entry forms, layout, editing Skills through a `mounts` entry of the Playbook's folder, the `ln -s` bridge, the `~/.agents` migration and mounting host `~/.agents` at another container path to edit its Skills); HARNESSES.md notes how each Harness sees Playbook Skills; CHANGELOG entry.

## Testing Decisions

- Good tests here drive the public interface and assert on observable results: the delivery plan's contents, the docker argv, the launch argv, `check` output, CLI behaviour. They don't assert on helper functions or internal data layout.
- **`aishell.playbook` is the main seam** and carries every rule: entry parsing, dedupe, layout and name validation, collisions, warnings, mount targets (including the Agent Skills name rule), fetch and fallback, pin resolution, prune selection. Tests use temp folders for folder Playbooks and local `file://` git repos built inside the test for git Playbooks (git is available in the sandbox), so they need neither network nor Docker. The "running Sandbox mounts" input to `prune-candidates` is passed as data.
- **Wiring checks at existing seams**, one or two each:
  - `build-docker-args`: plan mounts and env var appear; no Playbooks gives a byte-identical argv (prior art: the shared-mode byte-identical test and the temp-HOME `with-redefs` fixtures in the docker run tests).
  - Claude launch argv: `--add-dir` present with Skills, absent without, alias argv still byte-identical to the container argv (prior art: harness tests and the alias-argv byte-identity test).
  - Config: `playbooks` is a known key; global and project lists concatenate; `extends: none` replaces (prior art: config tests).
  - `check`: the Playbooks section for a plan with cached, uncached and erroring Playbooks (prior art: check tests).
  - CLI: `playbooks pin` and `playbooks prune` dispatch; prune's confirmation with stubbed input (prior art: CLI tests and `volumes prune`).
- **Host-only checks** (no Docker in the agent sandbox; the user runs them on a host at the epic's close, per its acceptance criteria; checks 1 and 2 already ran during refinement):
  1. Per-Skill mounts inside the container-only `~/.agents/skills` leave no empty folders in a host-mounted `~/.agents`.
  2. Claude Code loads Skills through an `--add-dir` folder whose `.claude/skills` is a symlink.
  3. OpenCode follows symlinked Skill folders (if not, OpenCode sees linked Skills only after the next start; documented, not fixed).

## Out of Scope

- Artifact kinds other than Skills (agents, commands, hooks, …).
- `aishell playbooks pin --write` (editing config in place).
- A helper or watcher inside the Sandbox that validates and links new Skills.
- A stable in-Sandbox path for a Playbook's folder (a `mounts` entry gives one).
- A read-write Playbook mount; writable Skills come from a `mounts` entry of the Playbook's folder.
- Per-Harness Skill selection.
- A lockfile, or tag-drift detection.
- Automatic pruning.

## Further Notes

- Domain terms: **Playbook**, **Skill**, **Playbook pin** are in CONTEXT.md.
- ADR 0014 records the sha-only pin and the aishell-owned `~/.agents/skills`.
- The Harness skill-discovery research is attached to this ticket as a document.
- Agents must keep `SKILL.md` `name` equal to the folder name; that is the only naming that works in every Harness.

## Notes

**2026-11-30T23:51:53.018662507Z**

2026-11-30T23:51Z: the user chose to rename the map key ref to pin ("1. (b)"); done in a follow-up commit after aix-01m8q49bph3x lands.

**2026-12-01T00:09:04.353473205Z**

2026-12-01: the Playbook map entry key ref is renamed to pin in code, tests, CONFIGURATION.md, CHANGELOG, story 5, Entry forms and aix-01m8q49a95e8; an old ref key is an unknown-key error, no alias. The CLI argument of aishell playbooks pin <url> <ref> is unchanged.

**2026-12-01T11:56:57.739279778Z**

2026-12-01T11:56Z host batch (wip/land/playbooks-host-batch.sh --rebuild, run by the user on the host, 2026-12-01T11:48Z, aishell 4.6.0 from source at 2c5ebf0, docker 29.9.0): all PASS. 1B, 1D, 1E (check 1 rerun B/D/E against the built feature): host skills/ created empty and owned by the user, Skill visible, ~/.agents/skills writable and ln -s works, read-only ~/.agents starts. 2 (check 3): OpenCode v2.4.3 lists a Skill linked with ln -s in the same session. 3a: Docker refuses --mount tmpfs over a -v bind at the same path ("Duplicate mount point", exit 125). 3b: a mounts entry at exactly ~/.agents/skills is dropped with a warning and the start succeeds. T: ~ in a mounts container path expands. 4 (optional): Claude init lists the Playbook Skill via --add-dir. First run 10:18Z had failed 1B/1D, fixed by aix-01m8rk6cdddk (2c5ebf0).

**2026-12-01T11:57:05.603684126Z**

Playbooks landed: folder and git Playbooks at a pin, map entries, filters and collisions, aishell check, playbooks pin and prune, writable Skills through an ordinary mount, Agent Skills names, ~ in mount paths, tmpfs-mode fix; host batch all PASS 2026-12-01T11:48Z. Gate skipped: ticket files only.
