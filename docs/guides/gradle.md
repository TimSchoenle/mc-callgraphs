# Using the graphs from Gradle

> **Planned.** Neither the plugin nor the library is published yet. This page shows what they are meant to do. Names can still change.

## Add the plugin

```kotlin
plugins {
    id("de.timscho.mccallgraphs") version "<version>"
}

callGraphs {
    client("26.3", "client-26.3-1")
}
```

The first value is the game version. The second is the release of the graph, see [Finding a graph](finding-a-graph.md). Name the release and never "the newest": then your build gives the same
answer tomorrow.

## What happens in a build

1. Nothing is fetched as long as no task opens a graph.
2. The first task that opens one fetches the release and the files it belongs to, and checks every checksum.
3. The full graph is rebuilt once and kept in Gradle's cache, each file packed with gzip. That takes about 150 MB for a client instead of 1.5 GB.
4. Later builds work offline. Without a network and without the graph in the cache, the build stops. It never takes another graph.

## Pin the checksum

A lock file in your repository will name the SHA-256 of each release you use. Check that file in. If a download differs from it, the build stops.

## Ask from your own code

The library gives you the calls, the callers, the writers and readers of a field, the ways between two methods, and the reasons for open answers. Two rules for code that uses it:

- **Handle `open`.** Each answer says whether it is whole. Decide what your code does if it is not. Do not treat it as whole.
- **Use the graph at build time.** A full graph is large. Work out what you need, write it to a small file, and ship that.

## On a build server

Keep Gradle's cache between runs. Otherwise each run fetches the game files and rebuilds the graph. A release of a public repository needs no token.
