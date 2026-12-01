---
name: handoff
description: Use when the user wants to wrap up a session, says /handoff, or after a unit is committed and they're pausing. Updates the project's running-log docs so the next session (or /clear) resumes cleanly.
---

# Session handoff

Goal: a fresh session running `session-sync` lands on exactly the right next step, with no stale claims.

## Steps

1. **Collect facts, not memory.** `git branch --show-current; git status --short; git log --oneline <main>..HEAD`, and, if pushed, the PR or issue state via `gh`. The log below records what git shows.
2. **Update the status blocks** of the files CLAUDE.md lists under *Read at session start*:
   - the **date** of the update,
   - **in flight:** branch, issue, units done (by commit), committed / pushed state,
   - **next:** the very next unit, concrete enough to start without re-deriving it, then the steps after it,
   - **waiting on the user:** manual steps outside the code.
3. **Prune** per CLAUDE.md: once a decision is in code (or in CLAUDE.md / `docs/`), delete the prose describing it. Keep the log within its stated size. **Never prune the understanding-gaps file.** Its entries close only when the user says so.
4. **The diary** (if CLAUDE.md lists one): add an entry only if this session produced a real lesson (a mistake, a catch, a decision worth defending), in the diary's existing voice and sections.
5. **Skill candidates:** if the session had a repeated procedure, a user correction of *how* something was done, or a skill misfire, offer `skill-retro` in one line. Don't run it unasked.
6. **Report** to the user: each file touched, one line on what changed in it. Show the new "next" block verbatim so they can correct it.

## Rules
- Record what happened, not what was planned. If something was skipped or is red, the log says so.
- Use absolute dates (2026-12-01), never "today" or "yesterday".
- Don't touch committed files here, and don't suggest commits for these docs. They are local-only.
