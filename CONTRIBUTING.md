# Contributing

Thank you for helping. The most useful thing you can send is a **wrong answer**: a call the graph lacks, or one that cannot happen.

## Report a wrong answer

Open the issue "Wrong answer" and say

- which release of which graph;
- the question and the answer you got, with its state (*whole*, *open* or *not-run*);
- what is right, and where you read or saw it.

First look at [Known limits](docs/reference/known-limits.md) and [Premises](docs/reference/premises.md). If the answer breaks a premise, say which one.

**Do not paste code of the game.** Name the method and the place instead.

## Build it

You need Git and a Java runtime that can start Gradle. Gradle fetches Java 25 itself if you do not have it.

```sh
./gradlew build
```

On Windows: `gradlew.bat build`. This compiles, runs all tests and checks the style. To repair the format:

```sh
./gradlew spotlessApply
```

## Rules for a change

- **One thing per pull request.**
- **A test that fails without your change.**
- **For a check: a planted fault.** Show that the check finds it.
- **Nothing is skipped in silence.** Code that meets something it does not know must stop and say what it is.
- **No new dependency** without an issue about it first.
- **No single jar that holds the solver and its libraries.** Their licences differ, and one of them is the GPL 2.0. Each library stays a file of its own. The build refuses a jar with classes of other projects.
- **Nothing of the game:** no files, no code, no list of its methods.
- **No local paths, no mail addresses, no names of private projects.** The build looks for the first two. It also stops if Git ignores a source file. It says "private words not checked", and that is fine: the list of them is not public.
- **Documentation goes with the change.** Mark what does not exist yet as *planned*.

## A change to a rule or an option

A rule that removes calls can make every graph wrong without anyone noticing. So it needs

1. a proof from the code, or a [premise](docs/reference/premises.md) in exact words;
2. the files it is valid for, by SHA-256;
3. a message, and a run that stops, if it meets another file;
4. a row for everything it removes;
5. a planted fault that its check finds;
6. a comparison of a graph with and without it.

A premise is only used after the owner of the project has accepted it.

## Style of the documentation

Plain English and short sentences. A reader who has never seen a call graph must understand the README and the guides. Each number names its date and its version.

## Licence of your work

Code you send is under LGPL-3.0-or-later, like the rest. By sending it you say that you wrote it or may pass it on under this licence.
