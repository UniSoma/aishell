---
id: aix-01m8qmn9gzbb
title: Writable Skills through an ordinary mount, and Skill names with colons
status: in_progress
type: task
priority: 2
mode: afk
created: '2026-12-01T01:49:11.070963829Z'
updated: '2026-12-01T01:59:43.451726263Z'
parent: aix-01m8q3rdwhj4
tags:
- ready-for-agent
acceptance:
- title: docs/CONFIGURATION.md documents the recipe (a folder declared under playbooks and as a source-only mounts entry; agents edit at the mount path, never through ~/.agents/skills; a new Skill linked with ln -s into ~/.agents/skills works at once and is an ordinary Playbook Skill from the next start) and the host ~/.agents note
  done: false
- title: No doc, CHANGELOG or docstring text describes writable Playbooks, the writable map key, AISHELL_PLAYBOOKS_WRITABLE or /aishell/playbooks; aishell check shows no writable or read-only label
  done: false
- title: 'A Skill folder named with : and one named with , are each mounted at ~/.agents/skills/<name> with --mount type=bind ... readonly, the , field quoted, for folder and git Playbooks (argv test)'
  done: false
- title: A Skill folder named x,target=/etc yields one --mount whose only target is ~/.agents/skills/x,target=/etc (refused-case test)
  done: false
- title: A test pins the tmpfs --mount at ~/.agents/skills with no tmpfs-mode, so the Sandbox user can ln -s into it (Docker default 1777)
  done: false
---

## Description



A user who wants agents to edit and create personal **Skills** from inside the **Sandbox** declares one host folder twice: as an ordinary, read-only folder **Playbook**, and as a read-write `mounts` entry:

```yaml
playbooks:
  - ~/my-skills
mounts:
  - ~/my-skills
```

This replaces writable folder Playbooks (aix-01m8q49ap7bd, closed wontfix). The write path goes through `mounts` and its safeguards; Playbook code never mounts anything read-write.

- An agent edits a Skill at the read-write mount path (`~/my-skills/skills/<name>/` above), never through `~/.agents/skills`, whose per-Skill mounts are read-only. An edit shows at once in `~/.agents/skills/<name>`, since both are binds of the same host folder.
- A new Skill is made under the mount path and linked in with `ln -s ~/my-skills/skills/<new> ~/.agents/skills/<new>`, which works in the same session; from the next start it is an ordinary Playbook Skill. The Sandbox user can create the link because the container-only `~/.agents/skills` is a tmpfs created with Docker's default mode 1777.
- Host `~/.agents`: while Playbooks deliver Skills, the container-only `~/.agents/skills` hides the `skills/` folder of a host `~/.agents` brought in through `mounts`. Personal Skills belong in a folder of their own, or host `~/.agents` is mounted at a different container path.
- A Skill folder whose name holds `:` or `,` is delivered at `~/.agents/skills/<name>`, read-only, for git and folder Playbooks alike. Today each Skill mount is `-v <src>:<target>/<name>:ro`, which a `:` in the name breaks.
- Docs, CHANGELOG and docstrings lose every mention of writable Playbooks, the `writable` map key, `/aishell/playbooks/<name>/skills` and `AISHELL_PLAYBOOKS_WRITABLE`. `aishell check` no longer labels a Playbook writable or read-only.

Not this ticket's to edit: the epic's stories 31 to 37 and delivery decision, ADR 0014, and CONTEXT.md. They wait for wording the user approves.

Tests use temp folders and the existing argv fixtures; they stub `run/host-env` and print neither the docker argv nor the environment. No Docker.

### Decisions

- Writable folder Playbooks are dropped. Agents edit Skills through a read-write `mounts` entry of a folder that is also declared as a read-only Playbook, link new Skills into `~/.agents/skills` with `ln -s`, and Skill names holding `:` are delivered correctly ("go with this and let's support colon-in-a-skill-name", user, 2026-12-01T01:48Z).
- Lost with that decision: the `writable` map key, `/aishell/playbooks/<name>/skills`, `AISHELL_PLAYBOOKS_WRITABLE`, and the `~/.agents` ownership change the closed ticket planned. The recipe needs only a writable `~/.agents/skills`, which the tmpfs default already gives.

Assumed (refine --auto, 2026-12-01, reconciled at 768e001):

- The recipe's `mounts` entry is source-only (`- ~/my-skills`), not `~/my-skills:~/my-skills`: `util/mount-dest` passes an explicit container path to Docker as written, so a `~` there is not expanded and Docker refuses a relative target. A source-only entry mounts at the same path on Unix; the docs say the container path is `/home/developer/my-skills` on Windows, where the `ln -s` source changes with it.
- Skill mounts move from `-v` to `--mount type=bind,source=<src>,target=<target>/<name>,readonly`, rendered in `build-playbook-args` (src/aishell/docker/run.clj), still after the tmpfs `--mount` and through `normalize-mount-source`. A private helper in run.clj renders a `--mount` value from its fields and quotes each field by Docker's CSV rules: a field holding `,`, `"`, CR or LF is wrapped in `"` with each inner `"` doubled; other fields go as they are. The tmpfs `--mount` (`type=tmpfs,destination=<home>/.agents/skills`) goes through the same helper, so a home path with a `,` works too. No new public function; `aishell.playbook` is unchanged.
- Docker's `--mount` parser (docker/cli `opts/mount.go`, read 2026-12-01: `csv.NewReader(...).Read()` with default options, then `strings.Cut(field, "=")`; `readonly` accepted bare; a later duplicate key overwrites an earlier one; a value with surrounding whitespace is refused) is the reason for the quoting. This is Docker's documented syntax, not a workaround of a fault.
- A Skill folder name that ends in whitespace makes Docker refuse the start (surrounding whitespace in a value). This slice adds no check of its own for it; CONFIGURATION.md says so in one clause.
- `~/.agents/skills` writable by the Sandbox user is a code fact: the tmpfs `--mount` sets no `tmpfs-mode`, so Docker's default 1777 applies. The existing test that pins the exact tmpfs value gains a name or `testing` line saying it pins that default; no entrypoint change.
- `aishell check` drops the " (writable)" / " (read-only)" suffix and the docstring sentence about aix-01m8q49ap7bd: a label that cannot vary tells the user nothing, and CONFIGURATION.md already says Playbook Skills are mounted read-only. `check_test.clj` loses the suffix in its two expectations.
- Docs: CONFIGURATION.md's `playbooks` section gains the recipe (beside **What the Sandbox gets**), where agents edit, the `ln -s` step, the host `~/.agents` note, and loses "whether it is writable" from **Checking without a start**. One CHANGELOG change: the existing "Playbooks in `aishell check`" entry loses "whether it is writable", and the "Folder Playbooks" entry (or a new line under Added) names the recipe and Skill names with `:` and `,`. HARNESSES.md does not mention writable Playbooks and is not touched.
- Tests in `run_playbook_test.clj`: the `-v ...:ro` expectations become `--mount` values; a folder Playbook with Skills named `a:b` and `c,d` mounts each at `<target>/<name>` with `readonly`, the `,` field quoted; a git Playbook Skill renders the same form.
- Door sweep. Rule: each Playbook mount reaches Docker as exactly the source, target and `readonly` aishell chose; no Skill name or path adds or overrides a mount option. Doors: (1) a Skill folder name of a folder Playbook, (2) a Skill folder name of a git Playbook (repository content), (3) the Playbook's host path (a folder from config, or a cache path), (4) the home path in each target and in the tmpfs destination. All inside, through the one helper. Refused-case tests, written first: a Skill folder named `x,target=/etc` mounts at `<target>/x,target=/etc` with its field quoted, so no second `target` reaches Docker; a Skill folder name holding `"` renders it doubled inside a quoted field. Variants (search `rg '"-v"' src/aishell/docker/run.clj`: `build-mount-args`, the harness config mounts, the project mount, `.claude` and the git common dir): out, as their paths come from the user's own config or host paths, which the epic's Trust decision ("declaring one means trusting it") leaves unchecked, and none takes a name from Playbook content. The fix reads Skill folder names and paths; it costs nothing per caller beyond today's one mount per Skill. Design fields: (1) trusts no character of a name or path; (2) the boundary is the docker CLI's `--mount` CSV parse; (3) the quoting lives in run.clj's `--mount` helper, the one place Playbook mounts are rendered; (4) mechanism: every field is quoted when it needs it, so a name cannot split into a second field, rather than names being refused.


Open (found while landing, 2026-12-01T01:58Z; needs the user):

- A Skill folder name holding CR LF breaks the door sweep's rule. Docker's `--mount` parser is Go's `encoding/csv`, whose `readLine` turns every CR LF into LF, inside a quoted field too, so no quoting carries it. A git Playbook can commit `skills/a\r\nb/` (a real folder, `SKILL.md` with `name: "a\r\nb"`, which passes `contained-skills`) beside `skills/a\nb`, a symlink to a file outside the checkout (`playbook-skills` lists only folders, so it is never checked). Docker then reads `source=.../skills/a\nb` and binds that host file read-only into the Sandbox. The old `-v` form carried the name byte for byte. The decision above says names are quoted "rather than names being refused", so closing this is a new refusal. Options:
  - (a) `check-skill` in `aishell.playbook` refuses a Skill folder whose name holds a control character (U+0000 to U+001F, U+007F) or ends in whitespace: a config error naming the Skill, so `aishell check` and the start agree. Refused-case test: the git layout above stops the start. This also replaces the "Docker refuses a trailing space" clause, which holds only for docker/cli builds since early 2026.
  - (b) `mount-value` in run.clj stops the start when a field holds a CR, covering home and Playbook paths too; `aishell check` does not see it.
  - (c) Both: (a) for names, (b) as a backstop for paths.
  - Recommended: (c). (a) gives the user a clear error at check time for the one input repository content controls; (b) costs one line and covers the paths no check reads.

## Notes

**2026-12-01T01:59:43.451726263Z**

amendment stop on: A Skill folder named x,target=/etc yields one --mount whose only target is ~/.agents/skills/x,target=/etc (refused-case test)

Set aside 2026-12-01T01:59Z after the cold skeptic found a high-severity hole on a line the diff adds: a Skill name holding CR LF reaches Docker as a different source (Go's encoding/csv normalizes CR LF inside quoted fields), so a git Playbook can bind any host file the user can read; options are under ### Decisions. The work is kept in wip/land/land-aix-01m8qmn9gzbb.patch (git-ignored). Proposed amendments for the reland: this criterion's name cannot exist as a folder (a folder name has no /), so it should read x,target=etc, as the kept test does; the docs clause on a trailing space should follow the decision taken; the recipe should say that a folder under skills/ without a matching SKILL.md stops the next start (keep drafts in a dot-folder). Open for the user, outside this ticket: ADR 0014's recipe gives - ~/my-skills:~/my-skills under mounts, but util/mount-dest passes a ~ container path to Docker unexpanded, so the kept docs use the source-only - ~/my-skills.
