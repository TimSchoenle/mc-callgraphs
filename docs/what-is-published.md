# What is published, and what isn't

**Planned.** The form described here is being tried out. Details can still change, and there is no release yet.

## In short

| | In a release? | Where your computer gets it |
|---|---|---|
| Which call can run which method, as numbers | yes | our release |
| Checksums of every file the graph was made from | yes | our release |
| Names of classes, methods and fields, as part of the graph | no | read from the game file, its libraries and the Java runtime |
| Lists we wrote for the solver, which name some classes and methods | yes, [see below](#lists-that-name-classes) | our release and this repository |
| The code of methods, in any form | no | read from the same files |
| Texts from the game's code, such as messages | no | read from the same files, if a question needs them |
| The game file, its libraries, its assets | no | fetched from the addresses Mojang names |
| The Java runtime | no | fetched from its publisher |

## What the numbers mean

A number in a release points to a place in a file. The file is fixed by its SHA-256, so there is only one file it can mean. Think of a list that says
"page 12, line 4" for one exact printing of a book. Without the book the list tells you nothing. With the book you can look up every entry.

A row of the graph then says, in numbers only: the call at this place can run the methods at those places.

Some methods stand in no file, because the solver made them itself: for example stand-ins for the classes of a missing library. Only for those the release holds the content too, as numbers.
See [File format](reference/file-format.md#the-form-of-a-release).

Words of our solver stay readable: the kinds of calls, and the names of its own classes and options. They come from a list that a person has read.

## How we check that nothing else slips in

A program of its own looks through the finished files for names, texts and code of the game. It shares no code with the program that writes them. The release step refuses a folder without a green check of
exactly these bytes.

The check has limits. Two of the files hold nothing but numbers. There it finds a name that was written as numbers only if the name has 8 letters or more.

## Lists that name classes

The **graph** is numbers only. Some of the lists that tell the solver what to do name classes and methods of the game, as a person must be able to read and check them. They lie in this repository and, as part of what is needed to make a graph again, in `recipe-files.zip` of each release. They hold no code and no text of the game.

| List, in `solve/versions/<version>/` | What it names |
|---|---|
| `container-owners.txt` | places where a container is made that keeps its content apart; about 800 classes of the game |
| `shared-containers.txt` | places where the containers share one content; about 490 classes |
| `scopes.txt`, `server-getter.txt`, `client-side-getter.txt`, `settings.tsv` | a few classes and methods with a role of their own, at most 17 |

A few more names stand in `solve/profiles`, in the solver's own tables and in the examples of these pages.

## What the tool does on your computer

1. It reads the version file Mojang publishes for the game version. That file names the client, every library, their sizes and checksums.
2. It fetches these files, and the exact Java runtime the graph was made with. The graph names methods of the game, of its libraries and of the
   Java runtime, so all three are needed, in exactly the form the solver read.
3. It fetches the release.
4. It checks the checksum of every file. If one differs, it stops. It never goes on with a file that is not the right one.
5. It rebuilds the full graph: names, places and method bodies come from the files of step 2, the calls from the release. Every rebuilt file is compared with its checksum. If one differs, you get no graph at all.
6. It keeps the result on your disk. The next question needs no network.

The method bodies are part of the full graph, as some questions need them. They are rebuilt from the game file on your computer and are never part of
a release.

## Why not simply publish the full graph?

- **The game is not ours.** A full graph holds the names of all its classes and methods and a list of the statements in each method. That
  is too close to the game itself to hand out.
- **The files stay true.** The tool reads the same files the analysis read. If one byte differs, you get an error and no wrong answer.
- **It is smaller.** What can be read from the game file does not have to be downloaded again.

## What it costs

The first use of a version needs a network connection, disk space and some time to rebuild. First numbers, from trials on a Windows computer on 1 January 2027. They will be replaced by those of the first
releases:

| | 26.2 client | 26.3 client |
|---|---|---|
| Download from our release | 22.4 MB | 23.1 MB |
| Rebuilt graph on your disk | 157 MB | 160 MB |
| Files of the game and its libraries | 131 MB in 90 files | *to be measured* |

- **Time:** about one minute per graph, once: 35 seconds for most files and 20 seconds for the method bodies.
- **Memory:** up to 2.2 GB.
- **Programs:** none to install. The plugin for Gradle brings a library that unpacks the files, and fetches our solver, which reads the method bodies out of the game file.

- If Mojang, a library's host or the publisher of the Java runtime stops offering a file, you need your own copy of it.

## Solving from nothing

Nobody has to trust our numbers. The code that makes a graph is in this repository, and a graph names everything it was made from. See
[Solving a version yourself](guides/solving.md).
