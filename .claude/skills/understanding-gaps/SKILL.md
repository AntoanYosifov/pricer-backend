---
name: understanding-gaps
description: Use when the user shows a gap in a fundamental concept (language, framework, database, architecture, deployment, CS), e.g. a wrong answer in a defend-this check or a misconception while discussing a design. Close the gap briefly, then log it with a practice idea. Not for trivia like API names, flags or syntax.
---

# Understanding gaps

A gap in a fundamental is never let slide: noticing and closing one is part of the work. Trivia (an API name, a flag, exact syntax) is not a gap. Don't log it.

## When it happens

1. **Pause** the current task at the next natural point, never mid-edit.
2. **Name it** plainly and neutrally: what was said, what's actually true. No judgement.
3. **Close it briefly**: the short, correct mental model, plus one concrete example from *this* codebase if there is one. Then ask one check question so the user can confirm it landed. If the answer is still shaky, go one level deeper, once.
4. **Log it** (below), then go back to the task.

## The log

File: the understanding-gaps file named in CLAUDE.md (default `docs/understanding-gaps.md`). It must be private. Check with `git check-ignore <file>`, and if it isn't ignored, stop and tell the user before writing anything. Create it if missing, with a `# Understanding gaps` title and an `## Open` section.

Append under `## Open`:

```markdown
### <Concept> (<area>) — <YYYY-MM-DD>
- **Gap:** what was said or assumed, in one or two lines.
- **Short version:** the correct model, compact enough to re-read in 30 seconds.
- **Where it came up:** e.g. defend-this on #12, a review thread, a design discussion.
- **Practice idea (hand-coding project):** a small exercise that forces the concept: predict, then run, then compare.
```

## Rules
- **Never close, edit or prune an entry yourself.** Entries move to `## Closed` only when the user says so.
- **Never put gaps in anything public:** commits, PRs, issues, ADRs, committed files. ADRs record decisions, not misunderstandings.
- One entry per concept. If a gap recurs, add a dated line to the existing entry instead of a new one. A recurrence is a signal worth seeing.
