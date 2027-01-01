# Publishing a release

For those who look after this repository.

> **Planned.** Nothing on this page works yet.

## Names

One release per side and version: `client-26.3-1`, `server-26.3-1`. The last number counts the graphs of this version. A better graph gets the next number. **Nothing is ever overwritten.**

## Two ways to a graph, one way to a release

| | Made | Used for |
|---|---|---|
| By the workflow | on GitHub, see [Solving on GitHub Actions](github-actions.md) | all versions, as the normal way |
| By hand | on a computer of ours, see [Solving a version yourself](solving.md) | the clients of 26.2 and 26.3 |

Both pass the same checks. The notes of each release say which way it was made.

## Before

- [ ] Every [check](../reference/checks.md) is green. A check that did not run is named in the notes.
- [ ] The [premises](../reference/premises.md) and [limits](../reference/known-limits.md) fit this graph.
- [ ] The release was rebuilt with the published tool, and the result is the same as the graph that was packed, byte for byte.
- [ ] **No names and no texts:** the check that looks for names, texts and code of the game in the files is green.
- [ ] No local path and no user name stands in a file.

## The steps

1. Upload the files as a **draft**.
2. Download the draft again and compare every checksum with the files that were checked.
3. Write the notes, see below.
4. A person approves it. In the workflow this is a stop that GitHub enforces.
5. Publish. From then on its files and its tag are locked, and GitHub keeps an attestation of it.
6. Put a copy in a second place, in case the release is ever deleted.

Before the first release, **release immutability** must be switched on: *Settings*, section *Releases*. It only counts for releases published after that. The notes of a locked release can still be edited.

## The notes

- game version and side;
- made by the workflow, with a link to its run, or by hand;
- SHA-256 of `facts.txt`;
- which version of the library reads it;
- what changed since the last graph of this version, with the number of methods gained and lost;
- checks that did not run, and limits that are new.

## If a release is wrong

Do not delete it: builds depend on it. Write at the top of its notes what is wrong and which answers it affects. Then publish a better one with the next number.
