# Solving a version yourself

You do not have to do this to use a graph. Do it if you want to check our work, change an option, or need a version we do not offer.

Releases are made by a [workflow on GitHub](github-actions.md). This page is for solving on your own computer. Both run the same program. To repeat a published graph, see
[Making a published graph again](reproducing.md).

> The numbers were measured on 1 January 2027 and will be replaced by those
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

### The list of files of a version

`solve/versions/<version>/inputs.tsv` is written by a program:

```sh
java @solve/build/solver/java.args files 26.3 ../files
```

It reads Mojang's lists, fetches every file, checks its size and SHA-1, and writes down its SHA-256. If the version has the
table already, the table stays as it is and is only compared. The step is red if it names other files. Mojang may give a
version a newer Java runtime later. Then the step is red for that reason, and the runtime in our table stays the one that counts.

It knows versions with a number, not snapshots, and only the newer form of Mojang's version files. The old form is refused.

## The commands

From the folder of this repository, with exactly the Java that `solve/solver-java.tsv` names:

```sh
./gradlew taie                 # once: builds our fork of Tai-e from its commit
./gradlew :solve:solver        # puts the solver and its java.args into solve/build/solver
./gradlew :finish:finish       # the same for the program that packs, in finish/build/finish
java @solve/build/solver/java.args solve 26.3 client ../graph-26.3 --heap 12g
java @solve/build/solver/java.args check 26.3 client ../graph-26.3
java @finish/build/finish/java.args pack ../graph-26.3
```

The step `inputs` only fetches the files. `start` also checks everything a run is told, without running it. `begin` goes one step further: it starts the analysis, lets it read all settings, lists and notes, and ends it as soon as it works on the calls. That takes about a minute, and `--heap 4g` is enough.

To try other settings, name a file of `solve/trials`, here and in `check`:

```sh
java @solve/build/solver/java.args solve 26.3 client ../trial-26.3 --heap 12g --trial no-container-lists
```

Its rows are made after all other settings. A trial shows how wide the graph gets and how much time and memory that takes. It gets no recipe and is not compared with an accepted graph, as its graph is not meant to be used.

The version `0.1` is an example: a small public program with the settings of a game. It shows in a few minutes that everything works on your computer.

Return codes: 0 good, 1 red, 2 wrong use, 3 not enough room on the disk. What was red stands in `faults.txt` in the folder of the run. The console says only how many faults there are of each kind, as a log on GitHub is public and a fault can name parts of the game. If the analysis itself breaks off, the console also says its return code, the class of the exception and the line of our code it came from, but never its message.

Every Java program of a run works in the time zone UTC, wherever your computer stands. `java.args` sets it, and a run that finds another zone is refused.

## The steps

1. **Fetch** the inputs and check them.
2. **Fold** the client: calls that ask "is this level client-side?" are replaced by their answer. See [Premises](../reference/premises.md#every-level-is-client-side).
3. **Try** it with the step `begin`. Most mistakes in the setup show up here: a missing file, an option that is not there, a note the solver refuses.
4. **Solve.** Do not run anything large beside it. A full run ends by itself.
5. **Check** the result. See [Checks](../reference/checks.md).
6. **Pack** it. This needs the program `xz`, at most 5 GB of memory and about 12 minutes for a client. The folder of the run then has a folder `pack`:
   - `stored` is the graph as the reader opens it. It names parts of the game, so keep it to yourself.
   - `published` is the same graph as numbers. Only this folder is made to be handed on, and only after the leak check was green.
   - `rules.txt` is what the rules noted. It names parts of the game, too.

## When a run stops early

This is on purpose. A run that goes on with a broken rule gives a graph that looks fine and is wrong.

| It stops because | What to do |
|---|---|
| a rule switched itself off | the message names the file that differs. Read the new file and decide whether the rule still holds |
| a library has native uses nobody has read | read them and add them to the list |
| it took far more time, contexts or memory than the last run | something mixes that was apart before. Compare the two runs |
| a message it does not know | find out what it means before you accept it |

A library that nobody has read does not stop the start. The graph is made, but `check` ends red with the line `not read: <number> libraries`. Their names stand in `start/unread-libraries.txt`, and what to look at in each stands in `start/library-data/<library>/mixer.pin`. Read it, put your note into `solve/libraries`, and run again.

## Is my graph the same as yours?

Two runs with the same key must have the same calls. Some files can still differ in their bytes, as the order of the work is not always the same. So compare the calls, not the checksums of the files:

```sh
java @solve/build/solver/java.args compare ../one ../other
```

If this repository has an accepted graph of the version, the step `accepted` compares yours with it and says which parts differ. See [Checks](../reference/checks.md#the-accepted-graph).

```sh
java @solve/build/solver/java.args accepted <version> client ../one
```

If the other graph is on another computer, `sums ../one` writes one line per file: its name, the size of its unpacked content and the SHA-256 of that content. The name of the run, which some files begin
with, is left out. Lines that differ show which files to look at. Three files always differ or may differ: `raw2/facts.txt` holds checksums of packed files, `graph/key.pending` names the solver, and
the numbers in `raw2/flows.txt.gz` depend on the order of the work.

For the flows there is a digest that does not depend on that order:

```sh
java @solve/build/solver/java.args digest ../one
```

Equal results give equal digests. It needs up to 5 GB of memory and some minutes, so run it after the solve has ended. If two digests differ, compare the lines `digest of a kind` the step
prints: there is one for each kind of row, with the number of rows and their sum. See [Checks](../reference/checks.md#the-digest-of-the-flows).
