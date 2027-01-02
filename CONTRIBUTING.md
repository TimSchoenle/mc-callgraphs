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

You need Git, the program `xz` on the search path (Git for Windows brings it) and a Java runtime that can start Gradle. Gradle fetches Java 25 itself if you do not have it.

```sh
./gradlew taie
./gradlew build
```

The first command builds our fork of Tai-e from its pinned commit. It is needed once, and again when the commit in `gradle/libs.versions.toml` changes.
A tag in the fork holds that commit, now `solver-1`. So it stays there even if its branch goes. The commit counts, not the tag: each new commit gets a new tag, and no tag is moved.

On Windows: `gradlew.bat taie` and `gradlew.bat build`. The second command compiles, runs all tests and checks the style. To repair the format:

```sh
./gradlew spotlessApply
```

### The checksums of our fork

`gradle/verification-metadata.xml` holds the SHA-256 of the fork's three files: the jar, the `.module` and the `.pom`. So every build, here and on GitHub, uses exactly the jar that
was checked, also when it comes from a cache. The same commit gives the same jar on Linux and on Windows. Only the `.pom` has other line ends on Windows, so it has two checksums.

Gradle stops with "Dependency verification failed" and names `Tai-e` in two cases:

- **You changed the commit.** Then the checksums must change with it.
- **The commit is the same.** Then the compiler is another one, for example after an update of Java 17, or the jar is not the one that was checked. Find out which before you change anything.

The checksum of the jar was made with **Temurin 17.0.21+9**. All workflows set up exactly this one and name it in the variable `TAIE_JAVA`. Then the build of the fork takes no
other. Without the variable, Gradle takes the Java 17 it finds, or fetches one.

To renew them:

1. Change `tai-e` in `gradle/libs.versions.toml`, if the commit changes. Another Java 17 is changed in `build.yml`, `solve.yml` and `.github/actions/prepare/action.yml`.
2. Run `./gradlew taie` on Linux and on Windows, from a clean checkout.
3. Take the SHA-256 of the three files in `build/tai-e/com/github/TimSchoenle/Tai-e/<commit>/`. The jar and the `.module` must be equal on both systems. If they are not, stop.
4. Write the commit and the checksums into the entry `Tai-e` of `gradle/verification-metadata.xml`.
5. Run `./gradlew build`.

A graph names the jar it was made with. After a change of these checksums, graphs made before count as made by another solver.

The jar must not depend on the machine. Gradle hands the sources to the compiler in the order the file system lists them, and that order can change a class file. So the task `taie` sorts them
by their path first, with "/" on every system.

### The Java the tests run on

Many tests solve a small program together with the Java they run on, and compare the graph with a recorded one. With another Java, the graph can be another one. So everything here uses one
version, **Temurin 25.0.5+8**:

- `.github/workflows/build.yml` and `.github/actions/prepare/action.yml` name it for GitHub. It builds on Linux and on Windows. The solver knows the native methods of Java for Windows only, so a test that solves is marked
  `@WindowsLibrary` and runs on Windows alone.
- `solve/solver-java.tsv` names it for a real solve, with its checksums.
- `FinalProfile` in the tests of `solve` holds the checksum of its Windows build. The tests that use the settings of a real solve refuse every other Java. They are all slow tests. So run
  `./gradlew :solve:slowTest` on Windows, with this Java.

To move to a newer version, do all of it in one commit:

1. Check how the new version uses reflection, as [no-foreign-reflection](docs/reference/premises.md) asks. Without that, its checksum must not go into `FinalProfile`.
2. Change the version in all these places.
3. Write the graphs new: set `MC_CALLGRAPHS_GOLDEN_WRITE` to an empty folder and run `./gradlew :solve:test :solve:slowTest`.
4. Compare them with the old ones in `solve/src/test/resources/golden`. Name the cause of every difference in the commit. Only then replace them.

### The long checks

`build.yml` builds everything and runs the quick tests, for each pull request too. `long-checks.yml` does the rest after each push to main, each part on a machine of its own:

| Job | What it does |
|---|---|
| Graphs of the test programs | `:solve:slowTest` and `:finish:slowTest` on Windows; the second one also packs a result and makes the graph again |
| The example in several orders of the work | solves the example six times with 1 to 4 processors; the results must be equal |
| Starts | fetches and checks the inputs of every version in `solve/versions` and makes its start, in three time zones |
| Planted faults | `.github/check-plants.sh` plants faults that the checks of the build must find |
| The fork from nothing | builds the fork again in another folder; its jar must have the pinned checksum |

A commit that is to be checked before it goes to main can be pushed to a branch `check/<name>`. Both workflows run there, too. Such a branch is as public as main, so everything that holds for a commit on main holds for it.

## Rules for a change

- **One thing per pull request.**
- **A test that fails without your change.**
- **For a check: a planted fault.** Show that the check finds it.
- **Nothing is skipped in silence.** Code that meets something it does not know must stop and say what it is.
- **No new dependency** without an issue about it first.
- **No single jar that holds the solver and its libraries.** Their licences differ, and one of them is the GPL 2.0. Each library stays a file of its own. The build refuses a jar with classes of other projects.
- **Nothing of the game:** no files, no code, no list of its methods. The only names are in the solver's lists that [what is published](docs/what-is-published.md#lists-that-name-classes) describes.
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
