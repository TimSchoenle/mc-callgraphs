# Publishing a release

For those who look after this repository.

> **Planned.** Of this page only the first job works: `solve.yml` makes and hands on the files of a release if it is given a number. Nothing is published yet. What GitHub, Sigstore, Maven Central and the Gradle Plugin Portal offer was read in their documents on 1 January 2027.

## The rule

**Every release is made by a workflow.** A person starts it and approves it. Nobody uploads a file by hand.

**Nothing published is ever replaced.** A mistake gets a new version.

There are two workflows:

| Workflow | Makes | Name of the release |
|---|---|---|
| `solve.yml` | one graph, see [Solving on GitHub Actions](github-actions.md) | `client-26.3-1`: side, game version, running number |
| `tool.yml` | the command line tool and the Gradle plugin | `tool-1.0.0` |

## What a graph release holds

Everything needed to check the graph and to make it again:

| File | Holds |
|---|---|
| the graph | numbers only, see [What is published](../what-is-published.md) |
| `recipe.tsv` | how the graph was made: addresses, sizes and checksums of every input, all options, the solver, the results. See [File format](../reference/file-format.md#the-recipe) |
| `files.tsv` | address, size and checksum of everything needed to [make the full graph again](../reference/file-format.md#the-list-of-files). Its own size and checksum are the row for a [lock file](gradle.md#pin-the-checksum) |
| jars of the solver | those that lie nowhere else: our own, and that of our fork |
| `recipe-files.zip` | our lists, notes and settings that went into the solve. The recipe names the checksum of each |
| `SHA256SUMS` | the checksum of every file above |
| `COPYING`, `COPYING.LESSER`, `LICENSE-DATA`, `THIRD-PARTY-NOTICES.md` | the licences |
| `attestation.sigstore.json` | the signature for every file above |

A release without a whole recipe is not published.

### What never leaves the machine

Some files of a run hold names of the game or paths of the machine. They may not be uploaded, not as an artifact of the run either, and not be printed to its log:

| File | Holds |
|---|---|
| `<report>.private.tsv` beside the report of the leak check | the words it refused. It is only written if somebody asks for it on his own machine |
| `leftovers.tsv` in the work folder | the words that had no number |
| `rest.txt`, `front-end-*.log`, `front-end-*.arguments` and `front-end-*.options` in the work folder | names of methods, messages of the solver, paths |

What a workflow hands on can be fetched by everybody who is signed in to GitHub, long before a release is published. So two programs that share no code decide about each file:

- The step `release` makes a folder with the files of the release alone. It takes the graph only if the leak check is green for exactly these bytes, and the recipe and the files it names only if **every word of them
  stands in this repository already**. Before that it makes the graph again from its published form.
- `.github/check-release.sh` has a fixed list of names. It stops if a file is missing, if there is one more, or if one does not fit its checksum.

And the workflow keeps three rules:

- It uploads files **by the list of their names** that this script gives, never a folder.
- The work folder lies outside the folder that is published, and is deleted before the first upload.
- The release step deletes `<report>.private.tsv` before the first upload, whether it is there or not.

## How a release is made

The workflow has two jobs. The first one does the work and may only read. The second one may write, and runs no code of this repository.

1. **First job:** solve or build, check, and hand on the files with their checksums.
2. **Wait.** A person looks at the checks and approves. GitHub enforces this stop.
3. **Second job:** compare the files with the checksums of the first job.
4. Upload them as a **draft**.
5. Download the draft and compare every file.
6. **Sign** every file, check the signatures, and add them to the draft.
7. **Publish** the draft.
8. Ask GitHub whether the release is really locked.

After that, a job of its own makes the [list of all graphs](finding-a-graph.md) anew. It may write to GitHub Pages and to nothing else. If it fails, the release stands and the old list stays.

If a step before 7 fails, only a draft is left, which visitors do not see. Delete it and start again.

## What protects a release

| Protection | What it does | What it does not do |
|---|---|---|
| Checksums | find a damaged or changed file | prove who made the list |
| Signature (artifact attestation) | proves which workflow, which commit and which repository made the file. GitHub's action makes it with a certificate that lives for a short time, so there is no key to steal. The signature stands in a public log | prove that the content is right |
| Locked release (release immutability) | the files and the tag cannot be changed. GitHub adds a signed statement of its own about the tag, the commit and the files | stop somebody from deleting the release. Its tag can then never be used again |
| Approval | nobody publishes by mistake | |

The title and the notes of a locked release can still be edited.

## Before the first release

- [ ] Switch on **release immutability**: *Settings*, section *Releases*. It only counts for releases published after that.
- [ ] Make the **environment `release`** with a person who approves, for the branch `main` only.
- [ ] Switch on **GitHub Pages** with *GitHub Actions* as its source: *Settings*, section *Pages*.

## Before you approve

- [ ] Every [check](../reference/checks.md) is green. A check that did not run is named in the notes.
- [ ] The [premises](../reference/premises.md) and [limits](../reference/known-limits.md) fit this graph.
- [ ] The full graph was rebuilt from the numbers and is the same, byte for byte.
- [ ] **No names and no texts:** the check that looks for names, texts and code of the game is green for exactly the files of this release.

## The notes

The workflow itself writes the link to its run, the commit and the checksum of `SHA256SUMS`. Complete them after the release is published:

- what changed since the last graph of this version, with the number of methods gained and lost;
- checks that did not run, and limits that are new.

## The tool and the Gradle plugin in other places

Releases on GitHub need no secret that lasts. Two other places would make the plugin easier to use. Nothing is decided yet.

| | Maven Central | Gradle Plugin Portal |
|---|---|---|
| Signing in | a token that lasts. Its documents name no short-lived sign-in for workflows | a key and a secret that last. Its documents name no short-lived sign-in either |
| Signature | a PGP signature for every file | optional |
| Proof of the domain | a text record in the domain's DNS, with a key it shows you | a text record in the domain's DNS. The portal writes to you which one |
| Can the publishing job do without code of this repository? | yes, the files go up by a web request | no, a Gradle plugin has to run there |

## If a release is wrong

Do not delete it: builds depend on it. Write at the top of its notes a line that begins with `Withdrawn: ` and says what is wrong and which answers it affects. The list of graphs then shows it. Then
publish a better one with the next number.
