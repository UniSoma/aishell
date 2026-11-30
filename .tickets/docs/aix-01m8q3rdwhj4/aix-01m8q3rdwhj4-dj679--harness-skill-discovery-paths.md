---
id: aix-01m8q3rdwhj4-dj679
ticket: aix-01m8q3rdwhj4
title: Harness skill discovery paths
type: other
created: '2026-11-30T20:53:48.941578618Z'
updated: '2026-11-30T20:53:48.941578618Z'
---

I've covered all seven tools, mostly from each project's own docs plus a read of the loader source where it's public. Anything I couldn't confirm is marked **unverified**. Copilot CLI's source isn't public, so its symlink and name answers rest on the docs and changelog.

## Table

| Tool | User-level dirs | Project-level dirs | `~/.agents/skills` | `.agents/skills` | `.claude/skills` | Extra dirs | Follows symlinks | `name` vs dir name |
|---|---|---|---|---|---|---|---|---|
| **Claude Code** | `~/.claude/skills/`, plus the enterprise managed-settings dir `.claude/skills/` [1] | `.claude/skills/`; nested `<subdir>/.claude/skills/` loads once Claude touches files there [1] | No (the docs never mention it) [1] | No [1] | Yes (native) | `--add-dir` / `/add-dir` (loads `<dir>/.claude/skills`), plugins [1] | Yes: a skill folder may be a symlink, loaded once per target [1] | `name` sets the command; the directory name also invokes it [1] |
| **OpenCode** | `~/.config/opencode/skills`, `~/.claude/skills`, `~/.agents/skills` [2] | `.opencode/skills`, `.claude/skills`, `.agents/skills`, searched from cwd up to the filesystem root [2] | Yes [2] | Yes [2] | Yes, user and project [2] | `skills` array in `opencode.json` (paths or HTTP catalogs) [2] | **Unverified** | The path sets the ID; `name` is only a display label [2] |
| **Codex CLI** | `~/.agents/skills`; `$CODEX_HOME/skills` (`~/.codex/skills`, deprecated); `/etc/codex/skills` (admin) [3][4] | `.agents/skills` in every dir from cwd up to the repo root [3]; also project `.codex/skills` (source only) [4] | Yes [3] | Yes [3] | No [3][4] | No documented config key or flag. `[[skills.config]]` only enables or disables skills [3][5]. The loader takes internal `extra_skill_roots`, but I couldn't find a user-facing way to set them (**unverified**) [4] | Yes [3] | `SKILL.md` must include `name` [3]. Whether the dir name ever stands in is **unverified** |
| **Gemini CLI** | `~/.gemini/skills/`, `~/.agents/skills/` (alias) [6] | `.gemini/skills/`, `.agents/skills/` (alias wins within a tier) [6] | Yes [6] | Yes [6] | No: the loader reads only these four roots, plus built-ins and extensions [7] | No path setting. `gemini skills link <path>` / `/skills link` symlinks skills into the user or workspace dir; extensions can bundle skills [6][8] | Effectively yes: the `link` command creates symlinks [8], and the loader matches `*/SKILL.md` (scans one level deep) [9] | `name` is required and used (sanitized); a skill with no `name` is dropped. The docs say it "should match" the dir [9][10] |
| **Copilot CLI** | `~/.copilot/skills`, `~/.agents/skills` [11][12] | `.github/skills`, `.claude/skills`, `.agents/skills` [11][12] | Yes | Yes | Project only; `~/.claude/skills` is not listed | `/skills add <dir>` / `copilot skill add` [12]; `skillDirectories` setting and `COPILOT_SKILLS_DIRS` env [13]; `--add-dir` dirs get their `.agents/skills` and `.claude/skills` loaded [13]; `--plugin-dir` [13] | Likely yes: the changelog fixes a "skills with sibling symlinks" bug (**partly verified**) [13] | `name` (required) is the invocation name, "typically" the same as the dir [12] |
| **pi** (now `earendil-works/pi`; `badlogic/pi-mono` redirects there) | `~/.pi/agent/skills`, `~/.agents/skills` [14][15] | `.pi/skills`; `.agents/skills` from cwd up through ancestors, stopping at the repo root [14][15] | Yes [14] | Yes [14] | Not listed (**unverified**; a pi package might add it) | `skills` setting (files or dirs) [16], `--skill <path>` flag, `--no-skills` [17], pi packages [14] | Yes: follows symlinked dirs, skips broken links, dedupes by realpath [15] | Frontmatter `name`, falling back to the parent dir; no warning when they differ [14][15] |
| **oh-my-pi (omp)** | Native `.omp` user dir (the doc doesn't name the exact path; `~/.omp/agent/skills` is inferred from `~/.omp/agent/managed-skills`), `~/.agent/skills`, `~/.agents/skills` [18][19] | `.omp/skills`, `.claude/skills`, `.codex/skills`, `.opencode/skills`; `.agent(s)/skills` from cwd up to the repo root [18][19][20] | Yes (`enableAgentsUser` toggle) [18][19] | Yes (`enableAgentsProject` toggle) [18] | Project only. It never reads another tool's home dirs (`~/.claude`, `~/.codex`, `~/.config/opencode`) [18][20] | `skills.customDirectories` (scans one level, outranks provider skills), extensions via `-e`, plugins [18] | Yes: the scanner accepts symlinked entries and dedupes by realpath [18][21] | `name` defaults to the dir name; a `name` containing `/` is rejected. Agent Plugins packages require the name to match the dir [18][21] |

## Notes

- **Shared paths:** `~/.agents/skills` and `.agents/skills` work in every tool here except Claude Code. Claude Code reads only `.claude/skills`, so pointing it at shared skills takes a symlink per skill folder (which it supports) or `--add-dir`.
- **`.claude/skills` compatibility:** OpenCode reads it at user and project level. Copilot and omp read it at project level only. Codex, Gemini and pi don't read it (pi **unverified**).
- **Where `name` and the directory name disagree:**
  - OpenCode always invokes by the path-derived ID and ignores `name` for that.
  - Gemini requires `name` and ignores the directory name.
  - Claude Code accepts both.
  - pi and omp prefer `name` and fall back to the directory.
  - Keeping the two equal is the only choice that works everywhere.
- **Nesting depth:**
  - OpenCode searches up to 6 levels and pi recurses.
  - Gemini and omp look only at `<root>/*/SKILL.md`, so grouping folders hide skills there.
  - Copilot warns about a top-level `SKILL.md` in a skills dir [13].
- **Unverified items:** OpenCode symlinks; Codex `extra_skill_roots` and directory-name fallback; pi `.claude/skills`; omp's exact native user path; Copilot symlink behaviour beyond the changelog line. Gemini's symlink support is an inference from its source and the `link` command, not a documented guarantee.

## Sources
1. https://code.claude.com/docs/en/skills
2. https://opencode.ai/docs/skills/
3. https://developers.openai.com/codex/skills
4. https://github.com/openai/codex/blob/main/codex-rs/ext/skills/src/host_roots.rs
5. https://github.com/openai/codex/blob/main/codex-rs/config/src/skills_config.rs
6. https://github.com/google-gemini/gemini-cli/blob/main/docs/cli/skills.md
7. https://github.com/google-gemini/gemini-cli/blob/main/packages/core/src/skills/skillManager.ts
8. https://github.com/google-gemini/gemini-cli/blob/main/packages/cli/src/utils/skillUtils.ts
9. https://github.com/google-gemini/gemini-cli/blob/main/packages/core/src/skills/skillLoader.ts
10. https://github.com/google-gemini/gemini-cli/blob/main/docs/cli/creating-skills.md
11. https://docs.github.com/en/copilot/concepts/agents/about-agent-skills
12. https://docs.github.com/en/copilot/how-tos/copilot-cli/customize-copilot/add-skills
13. https://github.com/github/copilot-cli/blob/main/changelog.md
14. https://github.com/earendil-works/pi/blob/main/packages/coding-agent/docs/skills.md
15. https://github.com/earendil-works/pi/blob/main/packages/coding-agent/src/core/skills.ts
16. https://github.com/earendil-works/pi/blob/main/packages/coding-agent/docs/settings.md
17. https://github.com/earendil-works/pi/blob/main/packages/coding-agent/src/cli/args.ts
18. https://github.com/can1357/oh-my-pi/blob/main/docs/skills.md
19. https://github.com/can1357/oh-my-pi/blob/main/packages/coding-agent/src/discovery/agents.ts
20. https://github.com/can1357/oh-my-pi/blob/main/README.md
21. https://github.com/can1357/oh-my-pi/blob/main/packages/coding-agent/src/discovery/helpers.ts

I didn't save this anywhere. If it's for a ticket, it would go on that ticket as a knot document; otherwise it would go to the Iris wiki under `~/wikis/aishell/history/`.