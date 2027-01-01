# Solving a version yourself

You do not have to do this to use a graph. Do it if you want to check our work, change an option, or need a version we do not offer.

Releases are made by a [workflow on GitHub](github-actions.md). This page is for solving on your own computer. Both run the same program. To repeat a published graph, see
[Making a published graph again](reproducing.md).

> **Planned.** The code for solving is not in this repository yet, so there are no commands here. The numbers were measured on 1 January 2027 and will be replaced by those
> of the first releases.

## What you need

| | 26.2 client | 26.3 client |
|---|---|---|
| Largest heap we allowed | 20 GB | 31 GB |
| Really in use at the end | about 6.7 GB | about 6.7 GB |
| Time | 88 minutes | 71 minutes |
| Contexts | 601,854 | 586,127 |

The heap was larger than needed. The next runs are planned with 14 to 16 GB. With less heap a run takes longer, as the Java runtime cleans up more often.

You also need:

- **Java 25** to run the solver.
- **The exact Java runtime the graph is to be made with.** The solver reads it as part of the program. Another build gives another graph.
- **A network connection** once, for the inputs.

## The inputs

| Input | Where it comes from | How it is checked |
|---|---|---|
| version file | Mojang's list of versions | SHA-1 in that list |
| client file | the address in the version file | size and SHA-1 in the version file |
| libraries, 89 files for 26.2 and 75 for 26.3 | the addresses in the version file | the same |
| Java runtime | its publisher | SHA-256 in this repository |
| solver | pinned version of our fork of Tai-e | SHA-256 |
| lists read by hand | this repository | SHA-256 in the key |

The libraries depend on the operating system. Our graphs use those for Windows.

Nothing is taken from a launcher's folder. A mod loader could have changed files there.

## The steps

1. **Fetch** the inputs and check them.
2. **Fold** the client: calls that ask "is this level client-side?" are replaced by their answer. See [Premises](../reference/premises.md#every-level-is-client-side).
3. **Try** it for ten minutes. Most mistakes in the setup show up here: a missing file, an option that switched itself off, a library with unknown native uses.
4. **Solve.** Do not run anything large beside it. A full run ends by itself.
5. **Check** the result. See [Checks](../reference/checks.md).
6. **Pack** it. Packing needs about 2 GB of memory and some minutes.

## When a run stops early

This is on purpose. A run that goes on with a broken rule gives a graph that looks fine and is wrong.

| It stops because | What to do |
|---|---|
| a rule switched itself off | the message names the file that differs. Read the new file and decide whether the rule still holds |
| a library has native uses nobody has read | read them and add them to the list |
| it took far more time, contexts or memory than the last run | something mixes that was apart before. Compare the two runs |
| a message it does not know | find out what it means before you accept it |

## Is my graph the same as yours?

Two runs with the same key must have the same calls. Some files can still differ in their bytes, as the order of the work is not always the same. So compare the calls, not the checksums of the files.
