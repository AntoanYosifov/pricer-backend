---
name: verification-before-completion
description: Use when about to say work is done, fixed, passing, or ready, before suggesting a commit message, handing off to the user, or moving to the next unit. Evidence before claims.
metadata:
  source: obra/superpowers@22f0b463e7a5e579904dd6211a520321035526f7 skills/verification-before-completion (MIT, see ../THIRD-PARTY-NOTICES.md). Adapted.
---

# Verification Before Completion

**Iron law: no claim without fresh evidence from this turn.** If the command didn't run in this message, you can't say it passes.

## The gate

Before any statement about the state of the work:

1. **Identify** the command that proves the claim.
2. **Run** it, fresh and complete.
3. **Read** the full output: exit code, failure count, skipped tests.
4. **Compare.** Does the output actually confirm the claim? If not, report the real state with the evidence.
5. Only then make the claim, and quote the evidence (e.g. "`./gradlew test`: 57 tests, 0 failures").

## What counts as evidence

| Claim | Needs | Not enough |
|---|---|---|
| Tests pass | Test run output, 0 failures | An earlier run, "should pass" |
| Build works | `./gradlew build` exit 0 | Tests of one class passing |
| Bug fixed | The original symptom re-run and gone | Code changed, assumed fixed |
| Regression test works | Red → green seen: fails without the fix, passes with it | Passes once |
| Agent finished | Your own check of the diff and a test run | The agent's report |
| Acceptance criteria met | Issue re-read, checked line by line | Tests passing |
| A library is active (Boot 4) | Proof it actually ran (log line, bean present, migration applied) | Context starts cleanly |

## In this project
- **Before suggesting a commit message:** the unit's tests and the tests of its feature context have run green this turn. After new tests land, the full suite runs.
- **qa-tester / critic results** are reports, not facts. Read the files or diff they name. A red test is a finding for the user to judge, never something to weaken.
- **"Done" against an issue** means each acceptance criterion is mapped to the code or test that satisfies it. List any that aren't.

## Red flags
- "Should", "probably", "seems to"
- "Done!", "Perfect!", "All good" before running anything
- Trusting a partial run or an agent's summary
- "Just this once"

If the output and the claim disagree, the output wins. Say so plainly.
