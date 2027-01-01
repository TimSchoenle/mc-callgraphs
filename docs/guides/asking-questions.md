# Asking questions

This guide shows how to read an answer. Most wrong conclusions come from reading too much into one.

> The commands are **planned**. The answers are real. They were read from the graphs of 1 January 2027 and will be read again from the first release.

## Naming things

A method is written `owner#name(descriptor)`. The owner has slashes, as in a class file. A `$` stands before a nested class.

```text
net/minecraft/client/Minecraft#pauseGame(Z)V
```

`(Z)V` is the descriptor: one `boolean` goes in, nothing comes out. Leave it out to ask for all methods of that name. A field is `owner#name`.

## Who calls this method?

```sh
mc-callgraphs callers client 26.3 net/minecraft/client/multiplayer/MultiPlayerGameMode#stopDestroyBlock
```

| Caller | Kind |
|---|---|
| `net/minecraft/client/Minecraft#continueAttack(Z)V` | virtual |
| `net/minecraft/client/Minecraft#pauseGame(Z)V` | virtual |
| `net/minecraft/client/multiplayer/ClientPacketListener#handleMovePlayer(…)V` | virtual |

State: **whole**.

## The three states

**whole.** These are all callers the graph knows, and no open call names this method. You may say "nothing else calls it", under the
[premises](../reference/premises.md) and [limits](../reference/known-limits.md).

**not-run.** The analysis found no way that runs this method. Example: `PiercingWeapon#attack` in the 26.3 client. It exists in the client's
file, but only the server side uses it, and the client graphs assume that no integrated server runs.

**open.** There may be more callers. The answer gives the reason. Never treat an open answer as complete.

## The calls nobody can name

With each answer you get a second list: calls in the whole program for which the analysis knows no target by name. In the 26.3 client graph:

| Reason | Calls | Meaning |
|---|---|---|
| `dynamic` | 7,445 | code the Java runtime makes while the program runs, and that no model covers; often the joining of texts |
| `reflection` | 1,443 | by reflection; not every class or member is known |
| `into-phantom` | 1,195 | into a class that is in none of the files |
| `by-handle` | 343 | through a variable handle; what it reads or writes is worked out elsewhere |
| `by-function` | 162 | through a method handle |
| `handle` | 36 | through a variable handle that could not be worked out |
| `component` | 18 | in the generated `equals`, `hashCode` or `toString` of a record: one of the parts gives no target |
| `no-function` | 9 | a function object is called, and none was found |

(26.3 client, 1 January 2027.) An open call does not mean that the graph misses something you care about. It means that the graph does not promise anything about
it.

## Who writes this field?

```sh
mc-callgraphs writers client 26.3 net/minecraft/client/Minecraft#hitResult
```

One method: `Minecraft#pick(F)V`. State: whole. So whatever reads the block or entity under the crosshair reads what `pick` stored last.

What the answer does **not** say: when `pick` ran last, or what value it stored.

## Is there a way from A to B?

```sh
mc-callgraphs path client 26.3 <from> <to>
```

A way is a chain of possible calls. Two things to keep in mind:

- **A way can be impossible in practice.** Each single call can happen, but perhaps never all of them in a row. Read the code at the steps that
  surprise you.
- **No way is a strong answer.** If the graph has no way from A to B, and no open call lies on the road, then A cannot cause B through calls.
  It can still cause it through a field that other code reads later.

## What changed between two versions?

Ask both graphs the same question and compare. In 26.2, `stopDestroyBlock` has one caller. In 26.3 it has three. Compare answers, not raw numbers
of methods: two versions also ship different libraries.

## Common mistakes

| You think | Better |
|---|---|
| "A calls B" means it happens | it means it *can* happen as far as the analysis knows |
| "not-run" means dead code | it means no way was found in *this* graph; the server may use it |
| the order of the list is the order in time | the list has no order in time |
| an `if` in front of the call is taken into account | it is not, apart from a few cases in the [premises](../reference/premises.md) |
| a method reached from two threads is a bug | the graph shows ways, not locks |
| an answer for 26.2 holds for 26.3 | ask again |

## Cite an answer

Name the release, the question and the state, for example: "`client-26.3-1`: callers of `MultiPlayerGameMode#stopDestroyBlock`, whole". Then others can check
it, also after a better graph has come out.
