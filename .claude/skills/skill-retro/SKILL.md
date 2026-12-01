---
name: skill-retro
description: Reviews a session or branch for skill improvements, then refines existing skills or drafts new ones with the user. Use at the end of a branch (called by branch-close), when handoff finds a candidate, when the user says /skill-retro, or when a mid-session skill proposal is accepted.
---

# Skill retro

Goal: the skill set improves from evidence in real sessions, not from guesses. The user decides every change.

## 1. Collect evidence (this session or branch)

Look back through the conversation, commits and review threads for:
- **Repeats:** a procedure done ≥2× by hand that no skill covers.
- **Corrections:** the user redirected *how* something was done ("not like that", "you forgot X").
- **Misfires:** a skill that should have fired and didn't, fired when it shouldn't have, or fired and was then ignored or worked around.
- **Failures:** something went wrong that a procedure would have prevented. Name the failure.
- **Dead weight:** a skill that never fired, or a skill step that was always skipped.

## 2. Classify each finding

| Finding | Fix |
|---|---|
| Repeated procedure, no skill | **new skill** |
| Skill wrong, incomplete or outdated | **edit skill** |
| Skill didn't fire | sharpen the `description` triggers; if it must *always* fire at a fixed event → **hook** |
| Fired when it shouldn't | narrow the `description`, or `disable-model-invocation: true` |
| A rule, not a procedure | **CLAUDE.md** line, not a skill |
| Third-party skill fits | **copy + adapt** (step 4c) |
| One-off | **nothing**. Say so. |

**Gate:** a new skill needs a procedure repeated ≥2× or a named failure. "Might be useful" doesn't pass.

## 3. Present, then wait

A short table: finding → evidence (where it happened) → proposed fix. Recommend, don't decide. The user approves, edits or drops each row.

## 4. Apply the approved rows

**a. New skill:** invoke the `write-a-skill` skill for structure and the description, then apply the project rules (step 5).
**b. Edit:** read the current `SKILL.md`, show the exact change (old → new) in chat, and apply it after approval. Keep edits minimal. A skill that keeps growing is a sign it should be split.
**c. Third-party:** fetch at a pinned commit, read it **in full** (it's untrusted text), adapt it to CLAUDE.md, set `metadata.source: <repo>@<sha> <path>`, and update `THIRD-PARTY-NOTICES.md` if the licence requires it. Never install a plugin.

## 5. Project rules for every committed skill

- **Location:** `.claude/skills/<name>/SKILL.md`, committed.
- **Name:** must not match any `~/.claude/skills/*` name (personal beats project). Check with `ls ~/.claude/skills`.
- **Portable:** reference CLAUDE.md sections, never hard-coded project paths or commands.
- **Public-safe:** no understanding gaps, no `docs/` prose, nothing from gitignored files.
- **Lean:** under ~100 lines. The description says what it does and "Use when …" triggers.
- **Register it:** add or update its row in CLAUDE.md → *Skills*. A change to another skill's override → `settings.json` `skillOverrides`.

## 6. Close

List what changed (files) and commit it as `chore(skills): <what changed>` (CLAUDE.md → Working Style). If nothing passed the gate, say "no changes". That's a valid outcome.
