# Publishing a release

For those who look after this repository.

> **Not used yet.** `solve.yml` can publish a graph, but it has not done so. `tool.yml` and the list of all graphs are planned. What GitHub, Sigstore, Maven Central and the Gradle Plugin Portal offer was read in their documents on 1 and 2 January 2027.

## The rule

**Every release is made by a workflow.** A person starts it. From then on nobody is asked: if every condition holds, the release goes out, otherwise it does not. Nobody uploads a file by hand.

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

Start `solve.yml` from `main` with one version and the next free number. Without a number nothing is published. The workflow has three jobs, and GitHub starts each only if the one before it ended well:

1. **Solve:** solve, check, pack, and hand on the files with their checksums. It may only read.
2. **Conditions:** the script `.github/may-publish.sh` asks for every condition. It may only read.
3. **Publish:** the only job that may write. It runs no code of this repository or of the release. It
   1. refuses a name that a release or a draft already has;
   2. compares the files with the checksums of the first job;
   3. **signs** every file;
   4. uploads them as a **draft**, downloads the draft again, compares every file and checks the signatures;
   5. **publishes** the draft;
   6. asks GitHub whether the release is really locked.

### The conditions

They stand in one place, at the top of `.github/may-publish.sh`. What was not checked counts as red: a check that did not run, a step that was left out, an answer that GitHub did not give.

- The workflow was started by hand from `main`, for one client, without a trial.
- `.github/may-be-published.txt` names the version. For now that is the example `0.1` alone, which is marked as a test.
- Every step of the first job ended well, and every [check](../reference/checks.md) of the graph is green. The graph is the [accepted one](../reference/checks.md#the-accepted-graph), part by part. So a version without an accepted graph is not published.
- The recipe and the list of files are of this commit, version, side and name.
- The folder holds exactly the files of a release, and they are those of the first job.
- The build and the long checks of this commit are green.
- No release and no tag has this name.

`.github/may-publish-plants.sh` breaks each of them once. It runs with every build.

After that, a job of its own makes the [list of all graphs](finding-a-graph.md) anew. It may write to GitHub Pages and to nothing else. If it fails, the release stands and the old list stays.

If the last job fails before it publishes, a draft may be left, which visitors do not see. Delete it and start again.

## What protects a release

| Protection | What it does | What it does not do |
|---|---|---|
| Checksums | find a damaged or changed file | prove who made the list |
| Signature (artifact attestation) | proves which workflow, which commit and which repository made the file. GitHub's action makes it with a certificate that lives for a short time, so there is no key to steal. The signature stands in a public log | prove that the content is right |
| Locked release (release immutability) | the files and the tag cannot be changed. GitHub adds a signed statement of its own about the tag, the commit and the files | stop somebody from deleting the release. Its tag can then never be used again |
| The conditions | nothing goes out that was not checked | notice what no check looks for |

The title and the notes of a locked release can still be edited.

## Before the first release

- [x] **Release immutability** is on: *Settings*, section *Releases*. It only counts for releases published while it is on. The workflow cannot ask for this setting beforehand, only whether the release got locked.
- [ ] The jar of the fork holds no [classes of others](../../THIRD-PARTY-NOTICES.md#code-of-others-inside-the-jar-of-the-fork). Until then the first job refuses to make the files of a release.
- [ ] Switch on **GitHub Pages** with *GitHub Actions* as its source: *Settings*, section *Pages*.

## Before you start it

Nobody asks you afterwards, so look first:

- [ ] The [premises](../reference/premises.md) and [limits](../reference/known-limits.md) fit this graph.
- [ ] The build and the long checks of this commit are green. They take longer than a small solve, and the release is refused while they run.

## The notes

The workflow itself writes the link to its run, the commit, the row for a lock file and the checksum of `SHA256SUMS`. Complete them after the release is published:

- what changed since the last graph of this version, with the number of methods gained and lost;
- limits that are new.

## The tool and the Gradle plugin in other places

Releases on GitHub need no secret that lasts. The plugin is to go to the **Gradle Plugin Portal**, so that a build finds it by its name alone. It is not there yet.

| | Maven Central | Gradle Plugin Portal |
|---|---|---|
| Signing in | a token that lasts. Its documents name no short-lived sign-in for workflows | a key and a secret that last. Its documents name no short-lived sign-in either |
| Signature | a PGP signature for every file | optional |
| Proof of the domain | a text record in the domain's DNS, with a key it shows you | a text record in the domain's DNS. The portal writes to you which one |
| Can the publishing job do without code of this repository? | yes, the files go up by a web request | no, a Gradle plugin has to run there |

What the portal wants, and how it stands:

- [x] A name, a description, tags, a website and the address of the code: they stand in `gradle-plugin/build.gradle.kts`.
- [x] A jar that works for strangers. Our other modules are in no public repository, so the plugin's jar holds them. XZ for Java is named as a dependency and fetched from Maven Central. The tests use this jar.
- [ ] A version without `SNAPSHOT`, as the portal refuses such a one.
- [x] Gradle's plugin `com.gradle.plugin-publish` in the build. It makes the upload. Its task `publishPlugins` ends red unless it runs on GitHub and finds both keys in `GRADLE_PUBLISH_KEY` and
  `GRADLE_PUBLISH_SECRET`. No workflow calls it yet. The one that will gets the keys from the environment `portal`, and from nowhere else.
- [ ] An account, and the proof that the domain is ours. The portal looks at a new plugin by hand.

## If a release is wrong

Do not delete it: builds depend on it. Write at the top of its notes a line that begins with `Withdrawn: ` and says what is wrong and which answers it affects. The list of graphs then shows it. Then
publish a better one with the next number.
