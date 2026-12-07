# Playbooks are pinned by sha and delivered through an aishell-owned ~/.agents/skills

A git **Playbook** is pinned by a full commit sha and nothing else. When a
project or user declares any Playbook, aishell owns `~/.agents/skills` inside
the **Sandbox**: a container-only folder holding one entry per selected
**Skill** (a read-only mount for a git Playbook's Skill, a link into the
Playbook's read-only root bind for a folder Playbook's), which hides whatever
a host mount would otherwise put there. Claude Code, which does not read
`~/.agents/skills`, sees the same folder through an `--add-dir` directory
whose `.claude/skills` links to it.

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
  folders in place afterwards. Playbooks make two other writes on the host:
  the **Playbook cache** under `~/.aishell/cache/playbooks/`, which a start
  fills on the host with the user's own git and credentials, outside the
  Sandbox's Network mode, and the trust entry for Claude Code's `--add-dir`
  folder in `~/.claude.json` (see the last amendment).
- To edit Skills from inside the Sandbox, a user declares a folder as a
  Playbook and also mounts the same host folder read-write through `mounts`
  (`- ~/my-skills` under `playbooks`, `- ~/my-skills:~/my-skills` under
  `mounts`). Edits made at the mount path show at once through the
  Playbook's read-only root bind. `~/.agents/skills` itself stays read-only,
  so agents edit at the mount path.
- Because the owned folder is built at start, a Skill created during a session
  is visible only after a link is made by hand (`ln -s ~/my-skills/skills/new
  ~/.agents/skills/new`; the owned folder is world-writable with the sticky
  bit) or after the next start. A linked Skill skips validation until that
  next start, which can refuse it.
- Updating a Playbook means editing a sha, which reads worse in config than a
  tag; a trailing YAML comment carries the human label.
- Projects with no Playbooks are unaffected: aishell mounts nothing at
  `~/.agents/skills`.

## Amendment: folder Playbooks are delivered through one root bind

Each folder Playbook's root is bound once, read-only, at the container-only
path `/aishell/playbooks/<name>`, where `<name>` is the Playbook's name. The
entrypoint links each selected Skill into the aishell-owned folder:
`~/.agents/skills/<skill>` points at `/aishell/playbooks/<name>/skills/<skill>`.
Git Playbooks keep one read-only mount per Skill.

The per-Skill mounts this replaces let a Sandbox reach host folders outside
any Playbook. Docker resolves each `-v` source on the host when it mounts it.
In the writable-Skills recipe above, an agent can change `skills/` on the
host, so:

- **Swap race.** An agent in a running Sandbox replaces a checked Skill folder
  with a link, for example to `~/.ssh`, between aishell's check and the
  `docker run` of a second Sandbox. The second Sandbox gets that host folder.
- **Link at check time.** A Skill that is already a link to a folder outside
  the Playbook is delivered too. Git Playbooks reject this through their
  containment check; folder Playbooks had none.

With one root bind, Docker resolves a single host path per Playbook, and every
link under `skills/` resolves inside the container. A link to a host path that
is not mounted dangles there instead of exposing that path.

- **A containment check on folder Playbooks alone (rejected).** It closes the
  link at check time but not the swap race.
- **A documentation note only (rejected).** It leaves both holes open.
- **Bind `skills/` alone (rejected).** In the writable recipe, `skills/` lies
  inside the read-write mount, so an agent can still replace it with a link
  before the next start. The Playbook root is the mount itself, and an agent
  cannot replace it from inside.
- **Move git Playbooks to the same delivery (rejected).** A pin's checkout is
  containment-checked and sits in the Playbook cache, which no Sandbox writes,
  so per-Skill mounts are safe there.

Consequences:

- The whole Playbook folder is visible read-only at `/aishell/playbooks/<name>`,
  including Skills a `skills` list leaves out and files beside `skills/`. Only
  the selected Skills are linked into `~/.agents/skills`.
- A Playbook root that lies inside a `mounts` source mounted read-write (a
  mount of the folder above it, or of the whole home) can still be swapped
  from a running Sandbox. aishell warns about that layout and goes on with
  the start.
- Every folder Playbook Skill in `~/.agents/skills` is a link. Harnesses that
  read `~/.agents/skills` must follow a linked Skill folder: OpenCode does
  (host check 3), and so does Claude Code through its `--add-dir`
  `.claude/skills` link (host check 4).
- The start-time checks read the host folder. A Skill that is a link leading
  outside the Playbook passes them and shows as a dangling entry in the
  Sandbox.

## Amendment: Claude Code's `--add-dir` folder is trusted in the host `~/.claude.json`

Claude Code asks before it adds an `--add-dir` folder it has not trusted, and
answering that prompt trusts the folder for one session only. It saves trust
only as `projects["<path>"].hasTrustDialogAccepted: true` in `~/.claude.json`.
Without that entry, every start with Playbook Skills asked about
`/aishell/claude-playbooks`.

On a start with Playbook Skills and Claude Code enabled, aishell sets that key
for `/aishell/claude-playbooks` in the host `~/.claude.json`, once the start
has passed every check that can stop it. The folder is aishell's own and holds
only Skills the config declares, so the config already gives the consent the
prompt asks for. Trust lets the folder's `.claude/` settings, hooks and
plugins load, which a Harness in the Sandbox can already plant in the trusted
project `.claude/`, so the entry adds no reach. On the host, `/aishell` does
not exist.

The write follows three rules:

- **In place.** Each running Sandbox binds `~/.claude.json` as a single file,
  by its inode (ADR 0001). Replacing the file would leave them writing to a
  file the host no longer sees.
- **Only when the key is not already true.** Every Claude Code session on the
  host and in each Sandbox rewrites this file, so a read and write can lose a
  concurrent save. Checking first keeps the write to once per machine.
- **Never stopping the start.** A file that is empty or not exactly one JSON
  object gets a warning, and Claude Code asks as before. A missing file is
  first seeded with `{}`, so it gets the key.

An in-place write cannot be atomic. aishell saves the old bytes to a copy in
its state folder, then writes the new bytes over the file without truncating
it first. A write that fails puts the old bytes back; if that fails too, the
warning names the copy. A Claude Code session that reads the file during the
write can still see a torn file and refuse that one start; writing once per
machine keeps that rare. `aishell exec` never passes `--add-dir`, so it
never writes the file.

- **Document the manual fix only (rejected).** Every user would meet the
  prompt on every start until they found the troubleshooting entry. That entry
  stays as the fallback.
- **Write a temp file and rename it over `~/.claude.json` (rejected).** The
  rename orphans the inode each running Sandbox has bound.
- **Load Playbook Skills with `--plugin-dir` instead of `--add-dir` (not
  taken).** A session-only plugin likely needs no trust, but Claude Code names
  plugin Skills `<plugin>:<skill>`, unlike every other Harness.

Consequences:

- A start with Playbook Skills can write the host `~/.claude.json` once,
  besides filling the Playbook cache.
