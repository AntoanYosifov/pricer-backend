---
name: defend-this
description: Gives the user the context of the current branch, then checks that they can defend it in their own words, on the code itself or on one fundamental taken from it. Use once per branch before the PR opens (a step of branch-close), or whenever the user says /defend-this or asks to be quizzed on the branch.
---

# Defend this

Goal: before a PR opens, the user can explain *why* the branch is built the way it is, and owns the fundamental it rests on.
Claude writes the code and gives the context; the user defends it.

## 1. Pick the form

Read the branch: `git log --oneline <main>..HEAD`, `git diff <main>...HEAD --stat`, the diffs that carry decisions, and the issue.

- **On the code:** the user can take in the deciding code in one sitting (about 150 lines or 3 classes). Ask 2-3 questions.
- **On a fundamental:** it is bigger than that. Pick **one** concept from the branch, and ask about it in a smaller case.

A concept qualifies only if all three hold:
1. the branch breaks, or loses data, without it;
2. it is useful outside this project (language, database, framework, architecture, CS), so not an API name, a flag or syntax;
3. it is not already closed in the understanding-gaps file. A gap that is open or has come back goes first.

If no concept qualifies, ask on the code after all, about the one part that carries the riskiest decision.

Say in one line which form you chose, which concept, and why it is worth knowing.

## 2. Give the context

- **Always:** what was built, which problem it solves, the path from input to result, and the decisions with the option not taken.
  If the bigger picture was already shown (`branch-close`), don't repeat it.
- **Open with a picture of the branch:** the `visualize` skill in the IDE, where a click opens the class at the exact spot. If this
  session has no IDE, ask one that has. Otherwise an interactive web page, or plain excerpts. For a fundamental, the picture shows
  where the concept sits in the branch.
- **On the code:** show the few excerpts the questions are about, with file and line.
- **On a fundamental:** a self-contained case of at most 20 lines, in another domain, with everything needed to reason about it.
- **Never give the answer away**, in the picture either: leave out a label or comment that states it.
  If the context has to explain the mechanic you want to ask about, ask about another one.

Wait until the user has read it and asked their questions.

## 3. Ask

- One question at a time. No hints, no rephrasing towards the answer.
- **On the code:** open and concrete. "Why is `X` `@Transactional`, and what breaks if you remove it?" Aim at a mechanic, a trade-off,
  or "what happens if it fails halfway?"
- **On a fundamental:** first *predict* the outcome of the small case, then *why*, then *where in our branch does this decide
  something?* The last one is never skipped: it ties the concept back to the code.
- After each answer, say what was solid and what was missing or wrong. Be specific and neutral.
- A follow-up the user asks is answered in full before the next question.

## 4. Gaps

- **A missing or wrong mechanic is a gap:** hand it to `understanding-gaps` right there. The practice happens in the user's separate
  gap session, so close it briefly here and don't turn it into a lesson.
- **Imprecise wording with the right model is not a gap.** Note the sharper phrasing and move on.

## Close

One short summary in chat: form, each question, ✅ solid / ⚠️ gap logged. Nothing about the result goes into commits, PRs, issues or
any committed file. If called from `branch-close`, return there.
