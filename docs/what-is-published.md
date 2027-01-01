# What is published, and what isn't

**Planned.** The form described here is being tried out. Details can still change, and there is no release yet.

## In short

| | In a release? | Where your computer gets it |
|---|---|---|
| Which call can run which method, as numbers | yes | our release |
| Checksums of every file the graph was made from | yes | our release |
| Names of classes, methods and fields | no | read from the game file, its libraries and the Java runtime |
| The code of methods, in any form | no | read from the same files |
| Texts from the game's code, such as messages | no | read from the same files, if a question needs them |
| The game file, its libraries, its assets | no | fetched from the addresses Mojang names |
| The Java runtime | no | fetched from its publisher |

## What the numbers mean

A number in a release points to a place in a file. The file is fixed by its SHA-256, so there is only one file it can mean. Think of a list that says
"page 12, line 4" for one exact printing of a book. Without the book the list tells you nothing. With the book you can look up every entry.

A row of the graph then says, in numbers only: the call at this place can run the methods at those places.

## What the tool does on your computer

1. It reads the version file Mojang publishes for the game version. That file names the client, every library, their sizes and checksums.
2. It fetches these files, and the exact Java runtime the graph was made with. The graph names methods of the game, of its libraries and of the
   Java runtime, so all three are needed. Which of these files are really needed is still being worked out.
3. It fetches the release.
4. It checks the checksum of every file. If one differs, it stops. It never goes on with a file that is not the right one.
5. It rebuilds the full graph: names, places and method bodies come from the files of step 2, the calls from the release.
6. It keeps the result on your disk. The next question needs no network.

The method bodies are part of the full graph, as some questions need them. They are rebuilt from the game file on your computer and are never part of
a release.

## Why not simply publish the full graph?

- **The game is not ours.** A full graph holds the names of all its classes and methods and a list of the statements in each method. That
  is too close to the game itself to hand out.
- **The files stay true.** The tool reads the same files the analysis read. If one byte differs, you get an error and no wrong answer.
- **It is smaller.** What can be read from the game file does not have to be downloaded again.

## What it costs

- The first use of a version needs a network connection, disk space and some time to rebuild. *(Size and time: to be measured.)*
- If Mojang, a library's host or the publisher of the Java runtime stops offering a file, you need your own copy of it.

## Solving from nothing

Nobody has to trust our numbers. The code that makes a graph is in this repository, and a graph names everything it was made from. See
[Solving a version yourself](guides/solving.md).
