---
name: systematic-debugging
description: Use when encountering any bug, test failure, build failure, or unexpected behavior, before proposing a fix. Root cause first, one hypothesis at a time.
metadata:
  source: obra/superpowers@22f0b463e7a5e579904dd6211a520321035526f7 skills/systematic-debugging (MIT, see ../THIRD-PARTY-NOTICES.md). Adapted.
---

# Systematic Debugging

**Iron law: no fix without a root-cause investigation first.** A symptom fix is a failure, even when the test goes green.

Use it for every technical issue: test failures, build failures, a library that boots cleanly but does nothing, wrong data, flaky tests. Use it *especially* when the fix looks obvious, when you're under time pressure, or when a previous fix didn't work.

## Phase 1: root cause

1. **Read the error completely.** The whole stack trace, every `Caused by:`, line numbers, SQL state codes. The answer is often already there.
2. **Reproduce it reliably.** Find the exact command, e.g. `./gradlew test --tests '<Class>'`. If you can't reproduce it, gather more data. Don't guess.
3. **Check what changed.** `git diff`, recent commits, dependency bumps (Dependabot), config and profile changes.
4. **Find where it breaks across component boundaries** (HTTP adapter → parser → writer → DB, or CI → Gradle → Testcontainers). Log what enters and leaves each layer, run once, and see which boundary is broken *before* touching code.
5. **Trace the bad value backwards.** Where does it come from, and who passed it in? Fix it at the source, not where it surfaced.

## Phase 2: compare against something that works

- Find similar code in this repo that works, and list every difference, however small.
- If you're applying a pattern or reference (Boot docs, the BOM, a library's README), read it completely. Partial understanding produces partial fixes.
- List what the broken thing depends on: beans, auto-config modules, profiles, environment, container state.

## Phase 3: one hypothesis at a time

- Say it out loud: "I think X is the root cause because Y."
- Test it with the smallest possible change, one variable at a time.
- Wrong? Form a new hypothesis. Don't stack more fixes on top.
- If you don't understand something, say "I don't understand X." Don't pretend.

## Phase 4: fix

1. **Get a failing test first** that reproduces the bug. It follows the project's testing rules (CLAUDE.md → Testing Rules): its own `test(scope):` commit, and it must fail for *the one reason* it's about.
2. **One fix for the root cause.** No "while I'm here" changes, no bundled refactoring.
3. **Verify** with the `verification-before-completion` skill before saying it's fixed.
4. **If the fix didn't work:** back to Phase 1 with the new information. **After three failed fixes, stop.** Each fix revealing a new problem somewhere else is a sign the design is wrong, not just the hypothesis. Bring it to the user as a design question. They own design decisions.

## Red flags: stop and go back to Phase 1

- "Quick fix now, investigate later" / "Let's just try X and see"
- Several changes at once, then a test run
- "It's probably X" without evidence
- Listing fixes before tracing the data
- "One more attempt" after two failures

The user's signals that you're guessing: "Is that actually happening?", "Stop guessing", "Are we stuck?" When you hear one, go back to Phase 1.

## Genuinely no root cause?

If the cause turns out to be environmental, timing-dependent or external, write down what you investigated, add handling (retry, timeout, a clear error message), and add logging so it can be diagnosed next time. In this project a silent failure is the enemy: an external failure must still leave a trace, e.g. `ingestion_run` with a reason. Most "no root cause" verdicts are an incomplete investigation.
