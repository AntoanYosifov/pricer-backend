---
name: defend-this
description: Interview-style check that the user can defend the current branch's decisions in their own words. Use once per branch before the PR opens (a step of branch-close), or whenever the user says /defend-this or asks to be quizzed on the branch.
---

# Defend this

Goal: before a PR opens, the user can explain *why* the branch is built the way it is, without the code or Claude in front of them. It's a check, not a lecture: the user talks, Claude listens.

## Pick the questions

1. Read the branch: `git log --oneline <main>..HEAD` and `git diff <main>...HEAD --stat`, then the diffs that carry decisions. Read the issue too if the branch names one.
2. Choose **2–3 questions** on decisions *this branch* made, where the answer turns on a mechanic, not on recall. Good targets:
   - a framework or database mechanic the code relies on (transaction boundaries, dirty checking, constraint behaviour, test isolation),
   - a trade-off chosen over an obvious alternative,
   - a failure mode: "what happens if X fails halfway?"
3. Phrase each the way an interviewer would: open, concrete, tied to our code. "Why is `X` `@Transactional`, and what breaks if you remove it?", not "What does `@Transactional` do?"
4. No trivia (API names, flags, syntax), no questions about code Claude wrote that the branch doesn't depend on.

## Run it

- **One question at a time.** Wait for the answer before the next one.
- The user answers in their own words. Don't hint, don't rephrase the question towards the answer.
- After each answer, say briefly what was solid and what was missing or wrong. Be specific and neutral.
- **A missing or wrong mechanic is a gap** → hand it to the `understanding-gaps` skill right there (close it, check question, log). A passed check question closes it for this session; the log entry stays open until the user says so.
- **Imprecise wording with the right model is not a gap.** Note the sharper phrasing and move on.
- A follow-up the user asks ("explain propagation") is answered in full before the next question.

## Close

One short summary in chat: each question, ✅ solid / ⚠️ gap logged. Nothing about the result goes into commits, PRs, issues or any committed file.

If called from `branch-close`, return there. If the user ran it alone, stop.
