# How it works

## The problem

```java
entity.tick();
```

Which method runs here? It depends on the object in `entity`. To know that, you must know where the object comes from. It came out of a list. Something put it there. That something got it from a factory. The
factory is called from packet handling. So you cannot answer one call without following objects through the whole program.

## The idea

The analysis follows all objects at once. It starts at the game's `main` method and repeats four steps:

1. **Make.** At `new Pig()`, note: this variable can hold the pig made here.
2. **Move.** At `a = b`, a field write, an argument or a return, everything the source can hold the target can hold too.
3. **Call.** At `entity.tick()`, look at everything `entity` can hold. For each class, find the method that would run and add a call to it.
4. **Go on.** The called method has statements of its own. Take them in as well.

When nothing new comes up, it is finished. Each call then has all targets that some object in the analysis leads to. This is called a *points-to analysis*.

It does not run the game and does not guess what usually happens.

## Keeping things apart

Every list in the program uses the same code, `ArrayList#add`. If this method is looked at once for everybody, all lists share one content. Then a list of sounds seems to hold entities, and calls
appear that can never happen.

So some methods are looked at several times, once per *context*, for example once per list. That costs time and memory, as the contexts multiply. We do it where it pays: for the game's own classes that matter most, for
containers, for lambdas, and for a few helpers.

## The hard parts

**Reflection.** `Class.forName(name)` needs the text in `name`. If the analysis can find the text, it follows the call. If not, the place is marked as *open*.

**Lambdas.** They have no class in any file. The analysis makes an object for each and connects it with its body.

**Native code.** There is no Java code to read. Lists say which callbacks such code makes.

**Gson and serialization.** They make objects from types and names. Rules follow what their code allows.

**Annotations and proxies.** Java makes their classes while the program runs. The analysis does the same.

## The client side

The client's file also holds the server's code, for single player. A client graph is about a player on a remote server. So before the solve, questions such as `level.isClientSide()` get their answer,
and the other branch disappears. See [Premises](reference/premises.md).

## Rules that make it smaller, and why they are dangerous

Without further rules, one reflective call in a library would seem to call thousands of methods. Each rule removes what cannot happen. If a rule is wrong, the graph lacks a call and nobody notices.

That is why each rule

- has a proof from the code, or an accepted [premise](reference/premises.md);
- is tied to the exact files it was written for, and switches itself off for others;
- ends the run if it switches itself off;
- writes down what it removed.

## After the solve

Five more rules read the finished graph and add rows of their own: which exceptions a method declares, which handlers can take an exception the Java runtime throws by itself, what the joining of texts calls, which accessors
Gson's writing runs, and which functions are handed to native code. They mark and never delete.

Then the [checks](reference/checks.md) run. Then the graph is packed.

## The modules of this repository

They are empty for now. The code follows.

| Module | Will hold |
|---|---|
| `fetch` | getting files from the network and checking them before use |
| `solve` | the client-side fold, the run, its options, our additions to the solver |
| `checks` | the checks before and after a run |
| `packer` | from a finished graph to a release and back |
| `rules` | the rules that read a finished graph |
| `finish` | the step that packs a run: rules, stored graph, published form, leak check |
| `store` | getting a released graph: the lock file, the downloads, the graphs kept on this computer |
| `reader` | the library that opens a graph and answers questions |
| `gradle-plugin` | the plugin for Gradle |
| `cli` | the tool for the command line |

The solver is our fork of [Tai-e](https://github.com/pascal-lab/Tai-e). It stays a repository of its own. So improvements can go back to the original project, and the licences stay clear.
