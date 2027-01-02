# Solving on GitHub Actions

> **Planned, and not tried.** This is to become the normal way to make a graph. Whether a graph fits on GitHub's machines is not known yet.

## Why

A graph solved there can be followed from start to end: the code, the inputs, the options and the result are public, and a signature ties the files to the run. Nobody has to
believe that we ran what we say we ran.

The log is public too, but it shows numbers only: steps, checks, counts and checksums. Names of the game's methods stay on the machine and are lost with it. To see them, solve the version
[yourself](solving.md).

The clients of 26.2 and 26.3 are first solved on a computer of ours, as a measure for the workflow.

## The first proof

The workflow first solves the **26.3 client**, for which we then have an accepted graph. The calls of both must be **exactly the same**: every caller, every target, every kind. One call more or less is a failure, and no other graph is
made there until it is explained.

For this, the workflow writes the size and the SHA-256 of every file of the result into its log, and nothing else of the result leaves the machine. The file of the flows differs between two equal
results, so the workflow also writes a [digest](../reference/checks.md#the-digest-of-the-flows) of it. Where this repository holds the checksums of an [accepted
graph](../reference/checks.md#the-accepted-graph), the workflow compares them and is red if one differs. Without them it shows a warning, and the graph does not count as compared.

The files themselves may differ in their bytes. See [Solving a version yourself](solving.md#is-my-graph-the-same-as-yours).

## How it is meant to work

1. **Start.** Somebody who looks after the repository starts the workflow by hand and names the side and one or more versions. To compare settings, the name of a file in `solve/trials` can be added. A pull request can never start it.
2. **Solve.** A fresh machine fetches the inputs, checks them, solves, runs the [checks](../reference/checks.md) and packs the graph. This job can read the repository and write nothing. If it was given a number for a release, it hands on [the files of that release](publishing.md#what-a-graph-release-holds), otherwise nothing.
3. **Ask for the conditions.** A second job asks for [every condition of a release](publishing.md#the-conditions). One that does not hold ends the workflow.
4. **Publish.** A third job, the only one with the right to write, signs the files and makes the release as in [Publishing a release](publishing.md). Nobody is asked before.

Several versions can be solved side by side, each on a machine of its own.

## Does it fit?

GitHub's numbers were read in its documentation on 1 January 2027.

| | A standard machine for a public repository | What we know |
|---|---|---|
| Processor | 4 cores | |
| Memory | 16 GB, so about 12 GB for the solver | about 6.7 GB are really in use at the end. While it runs it is more. A whole run with 12 GB has not been tried |
| Time | 6 hours per job | 71 and 88 minutes on our computer, with more memory |
| Disk | 14 GB | about 2.2 GB for a run of the 26.2 client, without the build of the solver and Gradle's own files |
| Files handed from job to job | 500 MB on GitHub's free plan. Whether this counts for a public repository, its documentation does not say | only the form with numbers. Its size is not measured yet. The full graph, packed, is about 105 MB |

In a private copy of this repository the machines have 2 cores and 8 GB. That is too little.

If 12 GB turn out to be too little, there are three ways: make the solver need less, rent a larger machine, or go on solving by hand.

## Safety

- The solving job has no secrets and no right to write.
- Every action is pinned to a commit.
- The job that may write runs no code of this repository. It compares, signs and uploads.
- We do not use a computer of our own as a runner. GitHub warns against it for public repositories, as a pull request could run code on it.
