---
name: review-pr
description: Reviews a pull request, branch or change of IPED and reports only confirmed problems. Use when asked for a review or whether a change is right.
---

The goal is to find the problems that users would really have. A long list of theoretical cases costs the author more time than it saves.

1. **Read the discussion first**: the PR, its issue and all the comments. Don't bring up again what was already answered or decided there.
2. **Read the code around the change**, not only the diff: who calls it, with which values, and from how many threads.
3. **Confirm each problem** before you report it: run a test or a small program that shows it, or follow the code from a possible input to the wrong result. Leave out what you can't confirm.
4. **Look at master.** If the same problem is already there, the PR didn't cause it: keep it for the end, in one line. But a problem that the PR should solve and doesn't is a problem of the PR.
5. **If the PR changes the processing**, use the skill `compare-with-master`.

## Report

Keep it to what the author needs:

1. What the change achieves, with your measurements if you made any.
2. The confirmed problems, the most important first. For each one: the file or action that causes it, what the user sees, where it is in the code (`file:line`) and how to fix it. A few sentences are enough.
3. What you tested, what you didn't, and the version and effort level of the AI (see `AGENTS.md`).

If you found no problem, say so. Don't fill the report with style, naming, missing comments or "this could fail if" without a real case.

Show the review to the person who asked for it. Don't post, commit or push anything unless they tell you to.
