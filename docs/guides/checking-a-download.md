# Checking a download

The library checks every file before it reads it. This page shows how to do it by hand.

> There is no release yet. The commands were run on 1 January 2027 on the full graph of the 26.3 client, in the form packed with gzip. They need `sha256sum`, `awk` and
> `gzip`, as on Linux or in Git Bash on Windows.

## 1. Check the files against the list

`facts.txt` names each file with its size and SHA-256. In the folder of the graph, run:

```sh
awk -F'\t' 'NF==3{print $3"  "$1}' facts.txt | sha256sum -c
```

Every line must end with `OK`.

One file is not there, `flows.txt.gz`. That is right: its row says `left out`. See [Known limits](../reference/known-limits.md#the-files-themselves).

## 2. Check where the files come from

Someone who can change the files can change the list as well. So ask who made them. *(Planned: there is no release yet, and these commands were
never run. They follow the handbook of GitHub's command line program `gh`, read on 1 January 2027.)*

Every file of a release is signed by the workflow that made it:

```sh
# planned
sha256sum --check --strict SHA256SUMS
gh attestation verify <file> --repo TimSchoenle/mc-callgraphs \
  --signer-workflow TimSchoenle/mc-callgraphs/.github/workflows/solve.yml \
  --source-ref refs/heads/main --deny-self-hosted-runners
```

This proves that exactly this file was made by exactly this workflow, from the main branch of this repository. For the tool and the Gradle plugin the workflow is `tool.yml`. **Name
the workflow.** Without it a file from any other workflow of the repository would pass.

**The signature proves who made the file. It does not say which graph it is.** An old graph, put up again under a new name, would still have a good signature. So look into the signed `recipe.tsv` too: its
rows `side`, `game` and `number` must be the three parts of the release you asked for, such as `client`, `26.3` and `1`. The tool refuses the graph if one differs or is missing.

GitHub also keeps a signed statement about the release as a whole:

```sh
# planned
gh release verify client-26.3-1 --repo TimSchoenle/mc-callgraphs
gh release verify-asset client-26.3-1 <file> --repo TimSchoenle/mc-callgraphs
```

### Without a network

Fetch the keys once while you are online, and take `attestation.sigstore.json` from the release:

```sh
# planned
gh attestation trusted-root > trusted_root.jsonl
gh attestation verify <file> --repo TimSchoenle/mc-callgraphs \
  --signer-workflow TimSchoenle/mc-callgraphs/.github/workflows/solve.yml \
  --bundle attestation.sigstore.json --custom-trusted-root trusted_root.jsonl
```

The keys change a few times a year. Fetch them again when you check newer files. Offline you do not learn whether a key was withdrawn since then.

### What the tool does *(planned)*

It checks the checksums, the signature and the three rows of the recipe before it reads a graph, and refuses the release if one of them is wrong or missing. What it has checked once stays on your disk with its
checksum, and works without a network from then on.

## 3. Check what the graph was made from

```sh
cat key.txt
```

The line `client` is the SHA-256 of the client file. Mojang's version file names a size and a **SHA-1** for the same file. To compare, hash your copy twice:

```sh
sha1sum client.jar      # must be the value in Mojang's version file
sha256sum client.jar    # must be the value in key.txt
```

If both fit, the graph was made from Mojang's file.

## 4. Look into it

```sh
gzip -dc methods.txt.gz | grep -F 'MultiPlayerGameMode#stopDestroyBlock('
```

gives

```text
net/minecraft/client/multiplayer/MultiPlayerGameMode#stopDestroyBlock()V	reached	1
```

[File format](../reference/file-format.md) explains every file.

## If something differs

Do not use the graph. Download it once more. If it still differs, please tell us: [Security](../../SECURITY.md).
