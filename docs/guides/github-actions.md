# Solving on GitHub Actions

> **Planned, and not tried.** This is to become the normal way to make a graph. Whether a graph fits on GitHub's machines is not known yet.

## Why

A graph solved there can be followed from start to end: the code, the inputs, the options, the log and the result are public. Nobody has to believe that we ran what we say we ran.

Only the first two graphs, the clients of 26.2 and 26.3, are solved by hand on a computer of ours.

## The first proof

The workflow first solves the **26.3 client**, for which we then have an accepted graph. The calls of both must be **exactly the same**: every caller, every target, every kind. One call more or less is a failure, and no other graph is
made there until it is explained.

The files themselves may differ in their bytes. See [Solving a version yourself](solving.md#is-my-graph-the-same-as-yours).

## How it is meant to work

1. **Start.** Somebody who looks after the repository starts the workflow by hand and names the side and the version. A pull request can never start it.
2. **Solve.** A fresh machine fetches the inputs, checks them, solves, runs the [checks](../reference/checks.md) and packs the graph. This job can read the repository and write nothing.
3. **Wait.** The workflow stops. A person reads the results of the checks and approves, or does not.
4. **Publish.** A second job, the only one with the right to write, makes the release as in [Publishing a release](publishing.md).

Several versions can be solved side by side, each on a machine of its own.

## Does it fit?

GitHub's numbers were read in its documentation on 1 January 2027.

| | A standard machine for a public repository | What we know |
|---|---|---|
| Processor | 4 cores | |
| Memory | 16 GB, so about 12 GB for the solver | about 6.7 GB are really in use at the end. While it runs it is more. A whole run with 12 GB has not been tried |
| Time | 6 hours per job | 71 and 88 minutes on our computer, with more memory |
| Disk | 14 GB | not measured |
| Files handed from job to job | 500 MB on GitHub's free plan. Whether this counts for a public repository, its documentation does not say | the packed graph is about 105 MB. With the list of flows it is over 600 MB, so that list has to be checked in the first job and stay there |

A private repository gets 2 cores and 8 GB. That is too little. So this can only work once the repository is public.

If 12 GB turn out to be too little, there are three ways: make the solver need less, rent a larger machine, or go on solving by hand.

## Safety

- The solving job has no secrets and no right to write.
- Every action is pinned to a commit.
- The right to publish is tied to an approval. GitHub offers this in public repositories on every plan.
- We do not use a computer of our own as a runner. GitHub warns against it for public repositories, as a pull request could run code on it.
