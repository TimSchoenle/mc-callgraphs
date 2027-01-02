# Finding a graph

> **Planned.** The list does not exist yet, and there is no release. Fields can still change.

All published graphs are to stand in one list at a fixed address:

| | Address |
|---|---|
| for people | `https://timschoenle.github.io/mc-callgraphs/` |
| for programs | `https://timschoenle.github.io/mc-callgraphs/index.json` |

The graphs themselves are not there. They stay in the [releases](https://github.com/TimSchoenle/mc-callgraphs/releases), and the list names their addresses.

## The list is for finding, not for trusting

- **Name the release and its checksum in your build.** Then a changed list cannot slip another file into it.
- **"Newest" is a hint for people.** The tool never takes the newest graph by itself. Another graph can give other answers, and your build would change without you.
- **The tool checks each file all the same:** its checksum, and the signature of the workflow that made it. A file that fits the list but not the signature is refused. See
  [Checking a download](checking-a-download.md).

The list itself is not signed.

## index.json

```json
{
  "schema": 1,
  "repository": "TimSchoenle/mc-callgraphs",
  "graphs": [
    {
      "release": "client-26.3-1",
      "game": "26.3",
      "side": "client",
      "number": 1,
      "format": 1,
      "published": "<date and time>",
      "page": "<address of the release>",
      "withdrawn": null,
      "files": [
        { "name": "recipe.tsv", "url": "<address>", "size": 0, "sha256": "<checksum>" }
      ]
    }
  ]
}
```

| Field | Meaning |
|---|---|
| `schema` | the form of this list. A program that does not know the number must stop. New fields can come without a new number, so skip what you do not know |
| `game`, `side`, `number` | the three parts of the name of the release |
| `format` | the form of the graph's files. A reader that does not know the number need not download anything |
| `withdrawn` | `null`, or the reason why you should not use this graph any more. A withdrawn graph stays in the list and can still be downloaded, as builds may depend on it |
| `files` | every signed file of the release, with address, size in bytes and SHA-256. [`recipe.tsv`](../reference/file-format.md#the-recipe) says how the graph was made |

The graphs are sorted by game version, side and number.

## How old can the list be?

GitHub lets programs and browsers keep a page for 10 minutes (measured on 1 January 2027 on another project's page). So a new graph, or a withdrawal, can take that long to show up after the list is
made.

## Without a network

A build that names its release and checksum does not need the list at all:

| | What happens |
|---|---|
| The graph is in the cache | its checksum is compared with the one in your build, and it is used. No network is needed |
| It is not in the cache | the build stops and names the release it could not fetch. It does not take another one |
| The list cannot be reached | only the search for graphs fails |

Without a network you do not learn that a graph was withdrawn.

## How the list is made

A workflow makes it after each release, and again when somebody changes the notes of a release. It reads the published releases and nothing else, so it can be made anew at any time. It is red, and the old
list stays, if a release is not locked, if its list of checksums has no good signature, if a file differs from that list, or if the signed list of files names another release.

To withdraw a graph, write a line into the notes of its release that begins with `Withdrawn: `, followed by the reason.
