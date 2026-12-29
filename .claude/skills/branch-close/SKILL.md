---
name: branch-close
description: Closes a feature branch end to end - contract tests, independent reviews, PR, video, review loop, retro. Use when the branch's implementation units are committed, or the user says /branch-close. Not for trivial, config or docs-only branches, which skip the agent loop.
---

# Branch close

Goal: a branch reaches `main` with independent tests, independent reviews, a video that explains it, and a skill set that learned from it. The agent loop and handoff rules are in CLAUDE.md → *Agent team*. Run it through without stopping: the user's one step is the merge. Stop earlier only for what CLAUDE.md leaves to the user.
Whether a branch needs this loop at all: CLAUDE.md → *Agent team*, *When the agents run*. A rename or a refactor that keeps
behaviour doesn't; it gets main-session tests and the full suite.

## Checklist

1. **Contract tests.** `qa-tester`, mode `contract`. Hand off **only** issue number, mode, and target file paths. No summary, never `fork`. Runs even if a spec-first run happened earlier: fixes made since then aren't covered.
2. **Full suite.** Check Docker is up first: a suite that can't start its containers is not "green". Then run the build/test command from CLAUDE.md.
3. **Red tests.** Read each one: bug or spec gap. A bug is fixed: failing test first, then a `fix` commit and its `test` commit. A spec gap is settled in the issue first (`issue-draft`, the decision record), then in the test. Never weaken or delete a red test to get green: if you think the test itself is wrong, ask the user. Watch for a `qa-tester` test that was weakened to go green ("rejected *or* kept"). That's a finding, not a fix.
4. **Independent reviews.** `critic` and `correctness-reviewer`, started together, each with the issue number only (plus the base branch if not main). Run their findings through `receiving-code-review`. A finding against the issue itself counts as much as one against the code: fix the issue, then the code; if it changes the product or puts stored data at risk, ask the user. **Check every rule they cite against the current CLAUDE.md / docs**: they can quote stale text.
5. **Final build.** Full build, and `verification-before-completion` before saying it's ready.
6. **Push** the feature branch. Never force.
7. **Open the PR** at once, per CLAUDE.md → *Working Style*: Conventional Commits title, the repo's PR template filled in, `Closes #N`, what wasn't tested, backticks around `@Annotation` (labels and milestone copied from the issue, assignee, no project), body via `--body-file` (a scratch file, never an inline heredoc: guard hooks read the whole command). If *Working Style* says the external reviewer needs a manual trigger, post it right after. Never merge.
    Then start a background watch (a `gh` poll every ~20 s, run in the background) that ends on **any** outcome: the reviewer done or
    skipped (CodeRabbit's review limit), a CI check failed, every check passed, or the PR closed. Never wait for two things
    together. The user should never have to report back. CodeRabbit with nothing to say posts no review: it only edits its
    summary comment to "No actionable comments". Restart the watch after every push in step 9.
    Review limit reached (the free plan gives about one review per hour): the summary comment says when the next one is available.
    Ask again after that time, once, and watch for the answer. With several PRs waiting, the riskiest change goes first. Until the
    review is in, say that it's missing; don't call the PR reviewed.
8. **Video.** A short one per feature that explains the path from input to result and the decisions with their reasons, nothing
    held back. The merge doesn't wait for it, and neither does the next piece of work. Add a `Video:` line to the PR body with
    its title, or `Video: missing` when this session can't make one. The weekly `defend-this` session reads that line.
9. **Review loop** (CodeRabbit, human reviewers): `receiving-code-review` for every comment. Per comment:
    - verify it. If it's unclear, probe with a throwaway test. A probe that goes green on the first run gets mutated (e.g. remove the annotation it relies on) and must go red,
    - a real bug: failing test first, then fix and test commits, full suite, push,
    - reply in the thread with what was checked and what changed, and resolve it,
    - review-summary findings that don't sit on a line (architecture, design) get **one** top-level PR comment.
10. **The user merges** (the watch reports it). Update the main branch with a prune, then delete the local branch the safe way
    in a **separate** command: the git guard checks the branch against the main branch as last fetched. If git refuses, ask.
11. **Retro.** Run `skill-retro` on the branch. Note anything an external reviewer caught that `qa-tester` and both reviewers missed: it's evidence for the agent model revisit in CLAUDE.md.

## Rules
- Steps 1–5 happen before anything is pushed. Never run the reviewers ahead of the contract tests: they review the tests too.
- `defend-this` is not a step here. It is a weekly session on the user's schedule.
- A step that finds a bug loops back to the full suite (step 2) after the fix.
- After step 10, offer `handoff`.
