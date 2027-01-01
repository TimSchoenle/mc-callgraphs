# Making a published graph again

Every release holds all that is needed to make its graph once more. If the result has the same calls, the published graph is what this code makes
from these inputs.

> **Planned.** There is no release and no command yet.

## What you need

- a computer that can solve a version, see [Solving a version yourself](solving.md#what-you-need);
- a network connection for the inputs, which come from the addresses in the recipe;
- Git. The right Java is named in the recipe.

## On your computer

```sh
# planned
gh release download client-26.3-1 --repo TimSchoenle/mc-callgraphs --dir bundle
git clone --branch client-26.3-1 https://github.com/TimSchoenle/mc-callgraphs
```

1. Check the files first: [Checking a download](checking-a-download.md).
2. Use the code at the tag of the release. The tag of a locked release cannot be moved, so this is the code that made the graph.
3. Run the command `reproduce` with `bundle/recipe.tsv`. It fetches every input, compares each with its checksum, solves, and compares the result.

## On GitHub

The workflow *Reproduce* does the same on a fresh machine. Those who look after this repository start it by hand with the name of a release. It can read the repository and write
nothing. In a copy of this repository you can start it yourself.

## What has to be the same

- **The calls:** every caller, every target, every kind. One more or less is a failure.
- **Every row of the recipe,** apart from the part about the machine: time, number of threads, memory.

If something differs, please open an issue with the name of the release and the part that differs.

## What this does not show

That the graph is *right*. A rule that is wrong gives the same wrong graph twice. For this there are the [checks](../reference/checks.md), the
[premises](../reference/premises.md) and the [known limits](../reference/known-limits.md).
