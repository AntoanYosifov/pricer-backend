---
name: issue-draft
description: Drafts a GitHub issue from the project's carry-forward notes, creates it, opens its branch, and keeps the issue's decision record current while the branch runs. Use when the next unit of work has no issue yet, when the user asks to draft or create an issue, or when a decision beyond an issue's acceptance criteria is made mid-branch.
---

# Issue draft

Goal: every branch starts from an issue whose acceptance criteria are the definition of done, and
every decision made later is traceable from that issue.

## Draft

1. **Source.** Read the carry-forward notes for this unit (CLAUDE.md → *Read at session start*
   names the running log) and the docs CLAUDE.md lists for the area. Settled decisions from chat
   count too.
2. **Scope.** One self-contained unit, sized per CLAUDE.md → *Unit size*: reviewable in one pass.
   Too big → propose a split along dependencies. Name what is out of scope and why. If a decision the
   criteria depend on is still open, make it. Ask first only when it is one CLAUDE.md leaves to the user:
   one recommendation, not a survey.
3. **Fill the repo's issue template** (the matching form in the issue templates folder):
   - **Goal:** what exists when it's done, 1–2 sentences.
   - **Why:** the problem or the decision it implements.
   - **Acceptance criteria:** checkable statements, grouped by concern (mapping, failure,
     tests …). Each one is something `qa-tester` can turn into a test without reading the code.
   - **Notes / out of scope:** deferred work, unknowns, and how an unknown is handled until it's
     known (for example "a missing price is a failure until a real payload shows otherwise").
4. **Metadata:** labels and milestone from the template plus the area. Copy them from the most
   recent issue in the same area when unsure.
5. **Question the draft before it exists.** Everything after this trusts the issue. What did you leave out because it works
   today, and what does it cost next month? Fix it now, or write it under *out of scope* with the reason.

## Create

6. `gh issue create` with title, labels, milestone and `--body-file` (a scratch file, never an
   inline heredoc in the command). CLAUDE.md → *Working Style* governs attribution and mentions:
   backticks around `@Annotation`, no AI footer.
7. Create the branch from an up-to-date main branch: `<type>/<issue#>-<short-slug>`. Don't push it yet.
8. Tell the user the issue URL, the 1–2 decisions worth knowing, and any shortcut taken, in plain words. Don't wait for an
   answer.

## While the branch runs: the decision record

- A decision **beyond the criteria** (from a test run, the critic, review) gets an issue comment
  once it's made: what was decided, one-line why, and what was deliberately left unchanged.
- A decision that **reverses** an earlier one gets its own comment that names what it replaces.
  Never edit old comments; the trail is the point.
- A decision CLAUDE.md leaves to the user is posted only after they made it.

## Rules

- Criteria come from the notes and the decisions made, never from code that already exists.
- A claim in the draft about how existing code behaves ("removing it from the seed stops X") is checked in that code
  before the issue is created. A decision built on a wrong claim survives every later reviewer that trusts the issue.
- Once the issue exists, delete the carry-forward notes it absorbed from the running log
  (CLAUDE.md → *Read at session start*: keep the docs pruned).
