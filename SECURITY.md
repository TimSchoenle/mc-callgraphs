# Security

## Report a problem

Please report security problems in private, through GitHub: **Security**, then **Report a vulnerability**. Do not open a public issue.

Say what happens, how to repeat it, and which version you use. You will get an answer, but this is a project of few people: there is no promised time.

## What counts

- A way to replace a file or a graph so that the checks do not notice.
- A way to make the tools run code from a downloaded file.
- A way to make the tools write outside their own folders.
- A way for a pull request to get at secrets or write rights.
- A file in this repository or in a release that should not be public, such as a part of the game or personal data.

A wrong answer of a graph is no security problem. Please open the issue "Wrong answer" for it.

## How downloads are protected

| Protection | State |
|---|---|
| Each file of a graph is listed with size and SHA-256, and the reader checks it | the format has it; the reader is planned here |
| Releases that cannot be changed after they are published | planned |
| Every file of a release is signed by the workflow that made it, and the tool refuses a file without the right signature | planned |
| Releases are made by a workflow only, and only if [every condition](docs/guides/publishing.md#the-conditions) holds. The job that publishes runs no code of this repository | planned |
| Anybody can make a published graph again from its release, see [Making a published graph again](docs/guides/reproducing.md) | planned |
| A lock file with the checksums of the graphs you use | planned |
| The tools never run code of the game. They only read its files | planned |
| The build checks the SHA-256 of all its libraries | yes |
| The workflow for pull requests can only read, gets no secrets, and uses actions pinned to a commit | yes |

## Supported versions

There is no release yet.
