# Playbooks are pinned by sha and delivered through an aishell-owned ~/.agents/skills

A git **Playbook** is pinned by a full commit sha and nothing else. When a
project or user declares any Playbook, aishell owns `~/.agents/skills` inside
the **Sandbox**: a container-only folder holding one mount per selected
**Skill**, which hides whatever a host mount would otherwise put there. Claude
Code, which does not read `~/.agents/skills`, sees the same folder through an
`--add-dir` directory whose `.claude/skills` links to it.

## Context

Playbooks exist to make a project's Skills part of its declared, reproducible
environment. A tag or branch can move after the config is written, so the same
config could deliver different Skills on different days.

Each **Harness**'s own config folders (`~/.claude`, `~/.codex`, `~/.pi`, …)
are bind mounts of the user's host home. Putting Playbook Skills into any of
them writes into the user's real host folders: a nested bind mount makes
Docker create an empty mountpoint folder in the host source. Mounting into the
project tree leaves the same residue in the repository.

`~/.agents/skills` is read by OpenCode, Codex, Gemini, Copilot, pi and omp,
and aishell does not mount `~/.agents` itself. Several users do mount their
host `~/.agents` through `mounts`, and keep personal Skills in
`~/.agents/skills`. In such a mount, the mountpoint of the aishell-owned
folder lies inside the host source. When `~/.agents/skills` is missing there,
Docker creates it, and `~/.agents` too when the bind covers a higher folder
such as the whole home, owned by root under rootful Linux Docker; on a
read-only bind, Docker cannot create it and the start fails.

## Considered options

- **Accept tags and record the sha they first resolved to (rejected).** This
  is a lockfile in all but name, and it only detects a moved tag after the
  fact. A full sha cannot move, is the cache key as it stands, and can be
  checked against the checkout. `aishell playbooks pin` turns a tag into a sha
  for the person writing the config.
- **Layer Playbook Skills into a host-mounted `~/.agents/skills`
  (rejected).** Each per-Skill mount would leave an empty folder in the host
  directory.
- **Overlay-mount host and Playbook Skills together (rejected).** It needs
  extra privileges or daemon-side volume options that only work on Linux, and
  writes would go to a scratch layer instead of the host.
- **Per-Harness skill folders (rejected).** They are host mounts too, and two
  Harnesses offer no other configurable skill path.
- **Writable folder Playbooks (dropped).** A `writable` key mounted a folder
  Playbook's Skills and its `skills/` read-write, so agents could edit and add
  Skills on the host. Links an agent made in that read-write host folder
  widened the Sandbox's mounts three ways (a link as a Skill, `skills/` itself
  as a link, a link swapped in after the check), so every Playbook mount is
  read-only. Writable Skills come from an ordinary `mounts` entry of the same
  host folder, under the safeguards of `mounts`, plus `ln -s` for a new Skill.

## Consequences

- A user who mounts host `~/.agents` and declares Playbooks loses sight of
  their host `~/.agents/skills` in the Sandbox unless they declare that folder
  as a Playbook. aishell warns when this happens. To edit them from inside the
  Sandbox, keep personal Skills in a folder of their own, or mount host
  `~/.agents` at a container path other than `~/.agents`.
- When the plan has Skills and a `mounts` entry binds a host folder that
  covers `~/.agents/skills` but lacks it, aishell creates the missing folders
  there before the start, owned by the user. It replaces the root-owned folders
  Docker would make, and it lets a read-only bind start. aishell leaves the
  folders in place afterwards. The other write Playbooks make on the host is
  the **Playbook cache** under `~/.aishell/cache/playbooks/`, which a start
  fills on the host with the user's own git and credentials, outside the
  Sandbox's Network mode.
- To edit Skills from inside the Sandbox, a user declares a folder as a
  Playbook and also mounts the same host folder read-write through `mounts`
  (`- ~/my-skills` under `playbooks`, `- ~/my-skills:~/my-skills` under
  `mounts`). Edits made at the mount path show at once through the read-only
  per-Skill mounts. `~/.agents/skills` itself stays read-only, so agents edit
  at the mount path.
- Because the owned folder is built at start, a Skill created during a session
  is visible only after a link is made by hand (`ln -s ~/my-skills/skills/new
  ~/.agents/skills/new`; the owned folder is world-writable with the sticky
  bit) or after the next start. A linked Skill skips validation until that
  next start, which can refuse it.
- Updating a Playbook means editing a sha, which reads worse in config than a
  tag; a trailing YAML comment carries the human label.
- Projects with no Playbooks are unaffected: aishell mounts nothing at
  `~/.agents/skills`.
