---
name: session-sync
description: Use at the start of a session or after /clear when there is no concrete task yet, or when the user asks whether you're up to date. Reads the project's status docs and repo state and reports where work stands and what comes next.
---

# Session sync

Goal: before any work, the user and Claude agree on where things stand. It's a read-only report and changes nothing.

A session that starts with a task skips this: check the branch and uncommitted work, then start. An explicit question about
where things stand always gets the full report.

## Steps

1. **Status docs.** Read the files CLAUDE.md lists under *Read at session start*. For each one, read only its status / "start here" / "next" block first, and go further only if that block points there.
2. **Repo state**, in one command:
   `git branch --show-current; git status --short; git log --oneline <main>..HEAD` (main branch name from CLAUDE.md or `git remote show origin`).
3. **Active issue.** If the branch name carries an issue number (`feat/14-…`), `gh issue view <n>` for the goal and acceptance criteria. Skip if offline or none.
4. **Check the docs against the repo.** If the status docs disagree with git (the docs say "next: X" but X is already committed, the commit count differs, a different branch), say so. Don't paper over it. Stale docs are a finding.

## Report (short, scannable)

- **Branch / issue:** name, issue title, commits on branch, pushed or not, working-tree state.
- **Done:** units already committed, one line each.
- **Next:** the next unit as the docs define it, plus what follows.
- **Waiting on the user:** manual steps outside the code (GitHub UI settings and the like).
- **Mismatches:** docs vs repo, if any.
- End with **one** concrete proposal for what to do next. The user picks the task; how to build it is Claude's.
