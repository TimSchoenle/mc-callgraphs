# Using the graphs from Gradle

> **Not published yet.** The plugin is written and tested, but there is no release of it and none of a graph. The library that answers questions is planned. Names can still change.

## Add the plugin

```kotlin
plugins {
    id("de.timscho.mccallgraphs") version "<version>"
}

val client = callGraphs.client("26.3", "client-26.3-1")
```

The first value is the game version. The second is the release of the graph, see [Finding a graph](finding-a-graph.md). Name the release and never "the newest": then your build gives the same
answer tomorrow.

Gradle itself has to run on Java 25, and the program `xz` has to be on the search path. Windows does not have it.

## What happens in a build

1. Nothing is fetched as long as no task opens a graph.
2. The first task that opens one fetches the release and the files it belongs to, and checks every checksum.
3. The full graph is rebuilt once and kept in `caches/mc-callgraphs` in Gradle's user folder, each file packed with gzip. That takes about 150 MB for a client instead of 1.5 GB. The files it was made from
   stay there, too.
4. Later builds work offline. Without a network and without the graph in the cache, the build stops. It never takes another graph.

`gradlew fetchCallGraphs` does step 2 and 3 for every graph the project names, for example before you go offline.

## Pin the checksum

The file `call-graphs.lock.tsv` in the folder of your root project has one row for each release you use: its name, and the size and the SHA-256 of its [list of files](../reference/file-format.md#the-list-of-files),
split by tabs. That list names the size and the SHA-256 of everything else, so one row fixes every byte.

```
client-26.3-1	<bytes>	<SHA-256 of files.tsv>
```

The notes of the release show the row. [Check it](checking-a-download.md) before you take it over, and check the file in. Without a row, or if a download differs from it, the build stops.

**The plugin does not check the signature of a release.** It takes exactly what your lock file names.

## Read a graph in a task

Take the graph as a nested input and ask for its folder while the task runs:

```kotlin
abstract class ReadGraph : DefaultTask() {
    @get:Nested
    abstract val graph: Property<CallGraph>

    @TaskAction
    fun read() {
        val folder = graph.get().folder()
    }
}
```

The task's input is the row of the lock file. So the task runs again if that row changes, and an up-to-date build opens no graph.

A start looks only whether every file is there with its size. If your task meets an error while it reads, call `deleteIfBroken()`: it reads the whole graph, compares it with its checksums, and deletes it if
a file is damaged. The next build makes it anew.

## Ask from your own code

The library gives you the calls, the callers, the writers and readers of a field, the ways between two methods, and the reasons for open answers. Two rules for code that uses it:

- **Handle `open`.** Each answer says whether it is whole. Decide what your code does if it is not. Do not treat it as whole.
- **Use the graph at build time.** A full graph is large. Work out what you need, write it to a small file, and ship that.

## On a build server

Keep Gradle's cache between runs. Otherwise each run fetches the game files and rebuilds the graph. A release of a public repository needs no token.
