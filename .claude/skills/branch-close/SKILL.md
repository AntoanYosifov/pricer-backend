---
name: branch-close
description: Closes a feature branch end to end - contract tests, independent review, defend-this, PR, review loop, retro. Use when the branch's implementation units are committed and the user wants to wrap it up, or says /branch-close. Not for trivial, config or docs-only branches, which skip the agent loop.
---

# Branch close

Goal: a branch reaches `main` with independent tests, an independent review, an author who can defend it, and a skill set that learned from it. The agent loop and handoff rules are in CLAUDE.md → *Agent team*. Every step waits for the user where it says so. Don't run ahead.
Whether a branch needs this loop at all: CLAUDE.md → *Agent team*, *When the agents run*. A rename or a refactor that keeps
behaviour doesn't; it gets main-session tests and the full suite.

## Checklist

1. **Contract tests.** `qa-tester`, mode `contract`. Hand off **only** issue number, mode, and target file paths. No summary, never `fork`. Runs even if a spec-first run happened earlier: fixes made since then aren't covered.
2. **Full suite.** Check Docker is up first: a suite that can't start its containers is not "green". Then run the build/test command from CLAUDE.md.
3. **Red tests → the user.** For each red test, show the test, the failure, and your reading (bug or spec gap). The user decides. A bug is fixed: failing test first, then a `fix` commit and its `test` commit. Watch for a `qa-tester` test that was weakened to go green ("rejected *or* kept"). That's a finding, not a fix.
4. **Critic.** `critic` with the issue number only (plus the base branch if not main). Run its findings through `receiving-code-review`. **Check every rule it cites against the current CLAUDE.md / docs**: it can quote stale text.
5. **Show the bigger picture**, before any question is asked. Run the `visualize` skill on the branch, drawn from the final code
    (after the critic's fixes), as one view with three parts:
    - *the parts:* every new or changed class, what it is for, what calls what, and what isn't built yet,
    - *the chain of logic:* from input to result, with each decision and where it ends,
    - *the methods:* what each important one does and why we need it.
    Parts open their code on a click. Then two sentences in chat. Wait until the user has looked and asked their questions.
    No view available: a short numbered list instead.
6. **Defend this.** Run the `defend-this` skill.
7. **Final build.** Full build, and `verification-before-completion` before saying it's ready.
8. **PR text in chat.** Conventional Commits title, the repo's PR template filled in, `Closes #N`. Follow CLAUDE.md → *Working Style* for attribution and mentions (backticks around `@Annotation`).
9. **Push** the feature branch, after the user approves the PR text. Never force.
10. **Open the PR** per CLAUDE.md → *Working Style* (labels and milestone copied from the issue, assignee, no project), body via `--body-file` (a scratch file, never an inline heredoc: guard hooks read the whole command). If *Working Style* says the external reviewer needs a manual trigger, post it right after. Never merge.
    Then start a background watch (a `gh` poll every ~20 s, run in the background) that ends on **any** outcome: the reviewer done or
    skipped (CodeRabbit's review limit), a CI check failed, every check passed, or the PR closed. Never wait for two things
    together. The user should never have to report back. CodeRabbit with nothing to say posts no review: it only edits its
    summary comment to "No actionable comments". Restart the watch after every push in step 11.
11. **Review loop** (CodeRabbit, human reviewers): `receiving-code-review` for every comment. Per comment:
    - verify it. If it's unclear, probe with a throwaway test. A probe that goes green on the first run gets mutated (e.g. remove the annotation it relies on) and must go red,
    - a real bug: failing test first, then fix and test commits, full suite, push,
    - draft the in-thread reply in chat, post it after approval, resolve the thread,
    - review-summary findings that don't sit on a line (architecture, design) get **one** top-level PR comment, also drafted first.
12. **The user merges** (the watch reports it). Update the main branch with a prune, then delete the local branch the safe way
    in a **separate** command: the git guard checks the branch against the main branch as last fetched. If git refuses, ask.
13. **Retro.** Run `skill-retro` on the branch. Note anything an external reviewer caught that `qa-tester` and `critic` both missed: it's evidence for the agent model revisit in CLAUDE.md.

## Rules
- Steps 1–7 happen before anything is pushed. Never reorder `critic` ahead of the contract tests: the critic reviews the tests too.
- A step that finds a bug loops back to the full suite (step 2) after the fix.
- After step 12, offer `handoff`.
