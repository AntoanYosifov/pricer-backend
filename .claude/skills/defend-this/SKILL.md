---
name: defend-this
description: Weekly session in which the user defends the week's features in their own words, on the code itself or on one fundamental taken from it. Use when the user starts the weekly session, says /defend-this or asks to be quizzed on a feature. Never a condition for a pull request or a merge.
---

# Defend this

Goal: the user can explain *why* each feature is built the way it is, and owns the fundamental it rests on.
Claude writes the code and gives the context; the user defends it.

**It runs on the user's schedule and blocks nothing.** Pull requests open and merge without it. Never hold work back for it, and
never start it unasked.

## 0. Pick the features

The user named a feature: take that one, whatever its age, with or without a video.

Otherwise list every feature that hasn't been defended yet: all pull requests since the last session, open or merged (a listing
that stops at a default limit isn't all of them), plus what earlier sessions left over. The private defend-this log
(CLAUDE.md → *Skills*) says what was defended. The `Video:` line in the PR body says whether there is a video; name the features
without one instead of skipping them, and let the user choose. Go through the list one at a time, the riskiest decision first.
The user says when it is enough for the week; the rest stays on the list. For each feature, run steps 1 to 4 and *Close* before
you start the next one.

## 1. Pick the form

Read the pull request: its commits, its diff, the parts that carry decisions, and the issue. No pull request yet: read the branch's
commits and diff against the main branch instead.

- **On the code:** the user can take in the deciding code in one sitting (about 150 lines or 3 classes). Ask 2-3 questions.
- **On a fundamental:** it is bigger than that. Pick **one** concept from it, and ask about it in a smaller case.

A concept qualifies only if all three hold:
1. the feature breaks, or loses data, without it;
2. it is useful outside this project (language, database, framework, architecture, CS), so not an API name, a flag or syntax;
3. it is not already closed in the understanding-gaps file. A gap that is open or has come back goes first.

If no concept qualifies, ask on the code after all, about the one part that carries the riskiest decision.

Say in one line which form you chose, which concept, and why it is worth knowing.

## 2. Give the context

- **Always:** what was built, which problem it solves, the path from input to result, and the decisions with the option not taken.
  If the user watched the feature's video, keep this to a few sentences and ask what was unclear in it.
- **Open with a picture of the feature:** the `visualize` skill in the IDE, where a click opens the class at the exact spot. If this
  session has no IDE, ask one that has. Otherwise an interactive web page, or plain excerpts. For a fundamental, the picture shows
  where the concept sits in the feature.
- **On the code:** show the few excerpts the questions are about, with file and line.
- **On a fundamental:** a self-contained case of at most 20 lines, in another domain, with everything needed to reason about it.
- **Never give the answer away**, in the picture either: leave out a label or comment that states it.
  If the context has to explain the mechanic you want to ask about, ask about another one. The video is the exception: it
  explains everything, so ask for the *why* and the *what if* behind it.

Wait until the user has read it and asked their questions.

## 3. Ask

- One question at a time. No hints, no rephrasing towards the answer.
- **On the code:** open and concrete. "Why is `X` `@Transactional`, and what breaks if you remove it?" Aim at a mechanic, a trade-off,
  or "what happens if it fails halfway?"
- **On a fundamental:** first *predict* the outcome of the small case, then *why*, then *where in our code does this decide
  something?* The last one is never skipped: it ties the concept back to the code.
- After each answer, say what was solid and what was missing or wrong. Be specific and neutral.
- A follow-up the user asks is answered in full before the next question.

## 4. Gaps

- **A missing or wrong mechanic is a gap:** hand it to `understanding-gaps` right there. The practice happens in the user's separate
  gap session, so close it briefly here and don't turn it into a lesson.
- **Imprecise wording with the right model is not a gap.** Note the sharper phrasing and move on.

## Close

Add the feature and the date to the defend-this log. Then one short summary in chat: form, each question, ✅ solid / ⚠️ gap logged. Nothing about the result goes into commits, PRs, issues or
any committed file.
