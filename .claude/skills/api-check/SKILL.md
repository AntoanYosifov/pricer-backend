---
name: api-check
description: Starts the real app with invented prices and calls every REST endpoint. Use before saying an endpoint works, before a pull request that changes the API, the badge or a price query, when asked to try or show the API in the running app, or after adding an endpoint, to add its check.
---

# API check

Goal: proof from the running app, not only from tests. It names the failure tests can miss: the app doesn't start, a
route isn't there, or the JSON differs from what the services return.

## Run it

Run the API check command from CLAUDE.md → *Commands*.

It starts this checkout on a free port with a database that is gone afterwards, so it needs no credentials, never touches the
real prices and doesn't disturb an app that is already running. It needs Docker. Allow a timeout of 3 minutes.

- **Exit 0:** every check passed. Quote the output as the evidence.
- **Exit 1:** a check failed. Go on with the `systematic-debugging` skill. Never loosen a check to get green.
- **Exit 2:** nothing was checked, usually because the app didn't start. The lines it prints say why, and name the full log.

For calls by hand, add `--keep`. It prints the address and the command that stops the app. Stop it when you are done.

## When an endpoint is added or changed

1. Add or change its function in the checks file named there, marked `@check("<method and path>: <what it proves>")`. The
   list of these lines is the feature map: every endpoint has at least one.
2. Check what a caller relies on: the status, the order, agreement between endpoints, the unknown case. Exact values belong in
   the tests.
3. Prove the check: break the endpoint on purpose, see it fail with a message that names the problem, undo the break.
