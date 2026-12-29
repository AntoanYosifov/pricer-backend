---
name: receiving-code-review
description: Use when handling code review feedback (CodeRabbit, the review agents, GitHub PR threads, or the user's review), before changing code in response. Verify each point against the codebase; no performative agreement, no blind implementation.
metadata:
  source: obra/superpowers@22f0b463e7a5e579904dd6211a520321035526f7 skills/receiving-code-review (MIT, see ../THIRD-PARTY-NOTICES.md). Adapted.
---

# Receiving Code Review

Review feedback gets a technical evaluation, not an emotional reaction. **Verify before implementing. Ask before assuming.**

## For each point

1. **Read** all the feedback before acting on any of it. Points are often related.
2. **Restate** what it asks for in your own words. If it's unclear, stop and ask. Don't implement the clear items and leave the unclear ones for later.
3. **Verify** it against the code. Is the claim actually true here? Check the code, run the test, read the library source if needed.
4. **Evaluate** it for *this* codebase: does it break something, is there a deliberate reason for the current code (CLAUDE.md invariants, `docs/`), is the reviewer missing context?
5. **Recommend** one of: fix / push back with reasons / accept with a note / out of scope → issue.

## Sources
- **The user:** trusted. Implement once it's understood, and ask only if the scope is unclear.
- **CodeRabbit and other external reviewers:** skeptical but careful. It often lacks context: Boot 4 module split, deliberate `@Immutable`, native upsert, inherited `equals`/`hashCode`. Check those before agreeing. It is also sometimes exactly right about things nobody else caught.
- **The review agents (`critic`, `correctness-reviewer`):** independent by design. Treat their findings like an external reviewer's, verified, not rubber-stamped.
- **A suggestion that goes against a decision the user made:** stop and bring it to the user. Don't resolve it yourself.

## YAGNI check
When a reviewer asks to "do it properly" (more abstraction, more features), grep for actual use first. If nothing needs it, propose not doing it.

## Order
Clarify everything unclear first. Then: blocking (correctness, security, data integrity) → simple fixes → larger changes. Test each fix on its own and run the full suite at the end.

## Tone
- No "Great point!", "You're absolutely right!", or thanks. State what was checked and what changed: "Checked: `price` can be null for UNAVAILABLE rows. Added the guard in `X`, test in `XTest`."
- When pushing back: a technical reason, a reference (code, test, doc, BOM line), no defensiveness.
- If your own pushback was wrong: "Verified, you're right because Y. Fixing." No long apology.

## GitHub threads
- Every thread gets a decision (fix, or reply + resolve) before you call the pull request ready. GitHub doesn't enforce it.
- A reply is public: only technical facts, nothing from gitignored files. Post replies inside the thread (`gh api repos/{owner}/{repo}/pulls/{pr}/comments/{id}/replies`), not as a top-level comment.
- A reply has no AI attribution footer. A bare `@Annotation` in reply text pings a real GitHub user, so wrap it in backticks.
