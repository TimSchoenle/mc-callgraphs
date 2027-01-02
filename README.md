# mc-callgraphs

Call graphs of Minecraft: Java Edition, one for each game version. They tell you which method can call which,
in the whole game, its libraries and the Java runtime together.

> **Status: draft.** Nothing is released yet. Everything marked **planned** does not exist yet or has not been run
> from this repository.

This is not an official Minecraft product. It is not approved by or connected with Mojang or Microsoft.

## What is a call graph?

A program is made of methods that call each other. A call graph is the list of these calls.

That sounds simple, but the code alone does not show it. The line `entity.tick()` names one method, yet each kind of entity can have
a `tick` of its own. Which of them run depends on the objects that can reach this place. We find that out with a *points-to analysis*: a program
follows every object from where it is made to every place it can get to. It does not start the game. It reads the
class files and works out all possible ways at once.

The result covers things a text search misses: overridden methods, lambdas, method references, much of reflection,
and calls that go through a library and come back into the game.

## An example

**Question:** what can stop the player's digging? In other words, who calls `MultiPlayerGameMode#stopDestroyBlock`?

| Version | Callers |
|---|---|
| 26.2 | `Minecraft#continueAttack` |
| 26.3 | `Minecraft#continueAttack`, `Minecraft#pauseGame`, `ClientPacketListener#handleMovePlayer` |

So 26.3 added two ways. Pausing the game can now stop the digging, and so can a position packet from the server.

The graph marks both answers as *whole*: it knows of no other call that could be one more, as long as the
[premises](docs/reference/premises.md) hold. It also counts the calls in the program whose target it could not name, such as
some made by reflection. You see that number with every answer.

(Answers read from the graphs of 1 January 2027. They will be read again from the first release.)

## What the graphs can answer

- Who calls this method? Who writes this field?
- Can this method run at all? What can it lead to?
- Is there a way from A to B, and which one?
- Which overrides can run at this call?
- Which library code calls back into the game?
- What changed between two versions?

## What they cannot answer

- **Whether a call happens.** The graph lists *possible* calls. Some never happen in a real game.
- **When or how often** something runs. There is no timing and no count.
- **Values.** "Is this number above 5?" is not in the graph. Both sides of an `if` count as possible.
- **The order** of two calls in time.
- **Modded games and servers.** Each graph is of the unmodified game of one version.
- **The server side**, for now. The client graphs assume that no integrated server runs, so single-player code on the
  server side is left out. Server graphs are planned.

More in [Known limits](docs/reference/known-limits.md).

## What is published, and what is not

**Planned.** The graph in a release is numbers only. It has no names, no text and no code of the game. The numbers point to places in
files that are fixed by their checksum: "the call at this place can run the methods with these numbers".

To get a graph you can read, a tool on your computer puts the two together:

1. It fetches the game file and its libraries from the addresses Mojang names for them, as the game's launcher does, and the exact Java
   runtime the graph was made with.
2. It fetches the graph's numbers from our release.
3. It checks the checksum of every file.
4. It rebuilds the full graph once and keeps it on your disk.

So no part of the game has to be in a release. Why it is done this way:
[What is published and what isn't](docs/what-is-published.md).

## Quick start

**Planned.** These commands show the idea. Their names and form can still change.

On the command line:

```sh
mc-callgraphs fetch client 26.3
mc-callgraphs callers client 26.3 net/minecraft/client/multiplayer/MultiPlayerGameMode#stopDestroyBlock
```

In a Gradle build:

```kotlin
plugins {
    id("de.timscho.mccallgraphs") version "<version>"
}

callGraphs {
    client("26.3", "client-26.3-1")
}
```

The first use fetches, checks and rebuilds. After that everything comes from your disk and works offline. You need no account and no
token.

Next: [Asking questions](docs/guides/asking-questions.md) and [Using the reader from Gradle](docs/guides/gradle.md).

## Versions

| Game version | Client | Server |
|---|---|---|
| 26.1.2 | planned, on GitHub | planned, on GitHub |
| 26.2 | planned, on GitHub | planned, on GitHub |
| 26.3 | planned, on GitHub | planned, on GitHub |
| 26.4 | planned, on GitHub | planned, on GitHub |

Every release is to be made by a [public workflow](docs/guides/github-actions.md). The clients of 26.2 and 26.3 are also solved on a computer of ours, as a measure: the
calls must be the same.

A release is named after its side, its game version and a running number, such as `client-26.3-1`. A better graph of the same version
gets the next number. A published release is never changed.

## Size

| | Measured 1 January 2027 | First release |
|---|---|---|
| Full graph of the 26.2 client, packed with xz | 105 MB | *to be measured* |
| Full graph of the 26.3 client, packed with gzip | 126 MB | *to be measured* |
| Download of the 26.2 client (numbers only), in a trial | 22 MB | *to be measured* |
| Download of the 26.3 client (numbers only), in a trial | 23 MB | *to be measured* |

## Can I trust a graph?

- **Every file has a checksum.** The list of files names the size and SHA-256 of each. The reader refuses a file that does not fit,
  and it refuses a row it does not understand instead of skipping it.
- **The graph names its inputs.** Game file, libraries, Java runtime, solver and options all stand in it, with their checksums. So
  anybody with enough memory can solve the same version again. See [Solving a version yourself](docs/guides/solving.md).
- **A second program checks the result.** It reads the finished graph and asks whether everything the bytecode demands is there.
  [What each check proves, and what not](docs/reference/checks.md).
- **Releases are locked and signed** (planned). Once published, their files cannot be replaced. The signature names the workflow and the commit that
  made them. See [Checking a download](docs/guides/checking-a-download.md).
- **You can make it again** (planned). Each release holds the recipe and all our lists that went in. See [Making a published graph again](docs/guides/reproducing.md).
- **Assumptions are written down.** The analysis must assume a few things it cannot prove. Each is listed
  with its reason and with what would break it: [Premises](docs/reference/premises.md).

## How it works, in short

1. **Solve.** [Tai-e](https://github.com/pascal-lab/Tai-e), an open-source analysis framework for Java, reads the game, its libraries
   and the Java runtime. We use our own modified version of it. One game version takes more than an hour and a lot of memory.
2. **Check.** Separate programs check the result.
3. **Pack.** The result is packed and every file gets its checksum.
4. **Read.** A small library answers questions.

The long version: [How it works](docs/how-it-works.md).

## Documentation

**Guides**
- [Asking questions](docs/guides/asking-questions.md)
- [Using the reader from Gradle](docs/guides/gradle.md)
- [Finding a graph](docs/guides/finding-a-graph.md) (planned)
- [Checking a download](docs/guides/checking-a-download.md)
- [Solving a version yourself](docs/guides/solving.md)
- [Adding a version](docs/guides/adding-a-version.md)
- [Publishing a release](docs/guides/publishing.md)
- [Making a published graph again](docs/guides/reproducing.md) (planned)
- [Solving on GitHub Actions](docs/guides/github-actions.md) (planned)

**Reference**
- [What is published and what isn't](docs/what-is-published.md)
- [File format](docs/reference/file-format.md)
- [Options](docs/reference/options.md)
- [Premises](docs/reference/premises.md)
- [Checks](docs/reference/checks.md)
- [Known limits](docs/reference/known-limits.md)
- [Glossary](docs/reference/glossary.md)

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md). Please report security problems as described in [SECURITY.md](SECURITY.md), not in a public
issue.

## Licence

- **Code:** LGPL-3.0-or-later. See [COPYING.LESSER](COPYING.LESSER) and [COPYING](COPYING).
- **Graphs:** CC BY 4.0. See [LICENSE-DATA](LICENSE-DATA). You may use and share them if you name this project as the source.
- **Other people's work** we use: [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
- **The game** belongs to Mojang. Nothing here gives you any right to it.

Minecraft is a trademark of Microsoft.
