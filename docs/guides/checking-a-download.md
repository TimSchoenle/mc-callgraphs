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

## 2. Check the list itself

Someone who can change the files can change the list as well. So compare the list with a value from another place:

- the checksum in the notes of the release *(planned)*;
- the attestation that GitHub keeps for the release *(planned)*;
- the lock file of a project you trust.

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
