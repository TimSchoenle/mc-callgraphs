# File format

This page describes the **full graph**, as it lies on your disk after it was rebuilt or solved. The form of a **release** holds numbers only and is **planned**: see [below](#the-form-of-a-release) and
[What is published](../what-is-published.md).

You need this page only if you write your own reader. Otherwise use the library.

## The files

| File | Holds |
|---|---|
| `facts.txt` | the list of all files with size and SHA-256. Start here |
| `key.txt` | what the graph was made from: [the key](#the-key) |
| `methods` | every method, with its state and its access flags |
| `classes` | every class: its superclass, kind, interfaces, and whether it is ever started |
| `fields` | every field with its type and flags |
| `calls` | every call edge *(binary)* |
| `starts` | methods that run without a call, such as class initialisers |
| `open` | every place where the analysis does not know the whole answer, with the reason |
| `code`, `code-2` … | the statements of every method that can run |
| `unreached` | the statements of methods that no way reaches |
| `contexts` | the contexts a method is looked at in |
| `objects` | every object: its class and where it is made |
| `variables` | which set of objects each variable holds *(binary)* |
| `heap` | which set of objects each field and array holds *(binary)* |
| `sets` | the sets, each different one once *(binary)* |
| `merged-arrays` | which array types a merged array stands for |
| `folded` | calls that were taken out of the game's code before the solve, by the premise "every level is client-side" |
| `decided` | what the rules decided, with every target that was left out |
| `derived` | rows that extra rules worked out after the solve. The row `rules` names the state of the rules, and a reader knows one state only |
| `flows` | how objects move. Left out of a stored graph; `facts.txt` says so |

Every file but `key.txt` and `facts.txt` is packed with gzip: `methods.txt.gz`, `calls.bin.gz`. A graph that was made again from a release, and its flows, lie in the cache in this form too, packed at
gzip's lowest level: a reader knows one form only. The packed bytes can differ from those of the solve, and with them the rows of `facts.txt`. The unpacked content is the same, byte for byte.

## Common rules

- **First line**, also in binary files: `# raw <format> <name> <run>`. The run is 64 hexadecimal digits, and is the same in all files of one graph.
- **Last line:** `# end <rows>`. In `code` and `unreached` it has the number of methods, the number of statements, and `next` or `last`: `next` means another part follows. A reader that finds no last line has a broken
  file.
- `facts.txt`: one row per file, with tabs: name, size, SHA-256. A file that was left out has `left out` after its name, then its size, SHA-256 and number of rows.
- Cells are split by tabs or blanks, as each file says below. A blank inside a cell is written `\_`.
- **Formats.** Format 3: each array type has a class object of its own. Format 4: one class object may stand for the classes of many arrays; `merged-arrays` names them.
- **Refuse what you do not know.** An unknown format, kind, reason or state must end the reading. If you skip it, a reader of your answer takes "I did not understand this" for "there is nothing".

A graph whose files you have can be checked with [these commands](../guides/checking-a-download.md).

## Names and places

- A **method** is `owner#name(descriptor)`, the owner with slashes: `net/minecraft/client/Minecraft#pauseGame(Z)V`.
- A **place** is `<statement>@<offset>`. The offset is the bytecode offset in the class file. The statement is the number of the statement in the analysis's own form of the method. A statement without bytecode has no
  offset.
- A **variable** is a number within its method.

## methods

`<method> <state> <flags>`, split by tabs. The flags are those of the class file, as a number.

| State | Meaning |
|---|---|
| `reached` | a way runs it |
| `reached-native` | a way runs it, and it has no Java body |
| `reached-model` | a way runs it, and the analysis uses a model in place of its body |
| `not-reached` | no way was found |
| `abstract` | it has no body to run |

## calls

Numbers are unsigned varints: seven bits per byte, the lowest first, and the top bit set if more follow. A text is its length in bytes and then its UTF-8.

```text
<number of methods in methods.txt>
<n> n texts       further methods; a method's id is its row in methods.txt, then these
<n> n texts       the kinds of edges
<n> n times:      <method id> <number of contexts>
    per context:      <context id> <number of calls>
        per call:     <statement + 1>, or 0 and a text for a call that stands in no body
                      <set number>; a new number is followed by its set:
                      <n> n times <callee id minus the one before> <callee context> <kind>
```

| Kind | Meaning |
|---|---|
| `virtual`, `interface`, `special`, `static` | an ordinary call |
| `dynamic` | made by an `invokedynamic` instruction |
| `LambdaCallEdge` | runs the body of a function object |
| `ReflectiveCallEdge` | by reflection |
| `DoPrivilegedCallEdge` | `AccessController.doPrivileged` |
| `BoxEdge` | the call of `valueOf` that boxes a number on its way. No instruction of the program has it |
| `WalkEdge` | the Java runtime's `StackWalker` |
| `Edge:…` | added by an extension, which it names. `Edge:UpcallPlugin` is a call from native code |

## open

`M <method> <state> <number of contexts>`, then its rows: `<place> <kind> <reason> <contexts>`. A place can also be `v<number>`, a variable. Contexts are `*` for all, or ids such as `3,5-9`. A method without a row has
nothing open.

| Kind | Reason | Meaning |
|---|---|---|
| `call` | `no-object` | no object is known that the call could run on |
| `call` | `no-target` | at least one class of receiver gives no method |
| `call` | `left-out` | a rule removed a target; see `decided` |
| `call` | `no-function` | a function object is called, none is known |
| `call` | `no-method` | the named method does not exist |
| `call` | `into-native`, `into-model`, `into-phantom`, `into-abstract` | there is a target, but its body was not read |
| `call` | `component` | a generated method of a record: one part gives no target |
| `call` | `dynamic` | code made while the program runs, without a model |
| `call` | `handle` | through a variable handle that could not be worked out |
| `call` | `by-handle` | through a variable handle that was worked out |
| `call` | `by-function` | through a method handle |
| `call` | `reflection` | reflection with a part that is not known |
| `read`, `write` | `no-object`, `no-field` | the object is not known, or the field does not exist |
| `value` | `given`, `result`, `field`, `element`, `copy`, `cast`, `caught`, `made`, `constant`, `dynamic` | the variable holds nothing; the word says where its value comes from |
| `value` | `undefined` | no statement gives it a value |
| `value` | `null` | **proven** to be null |
| `narrowed` | `cast-operand-filter` | the variable holds only what its cast lets through |

**Only `value null` means "nothing is there".** All other rows mean "not known". A reached call without a target and without a row here is a sign of a damaged graph. Refuse it.

## code

`M <method> <s or i><n or -> this=<variable> params=[…] returns=[…] numbers=[…]` starts a method. `s` is static, `i` is not. `n` is native. `numbers` names the variables that hold a number, with the letter of their type.

Then one row per statement: a letter, the place, the line in the source (`-1` if unknown), and the rest.

| Letter | Statement | Letter | Statement |
|---|---|---|---|
| `I` | a call | `F` | an `if` |
| `S` | write a field | `G` | a jump |
| `L` | read a field | `W` | a `switch` |
| `A` | write an array element | `R` | return |
| `B` | read an array element | `T` | throw |
| `N` | make an object | `C`, `H` | catch; the range of a handler |
| `=` | copy | `Q` | `instanceof` |
| `V` | a constant | `K` | a cast or a conversion |
| `Y` | a class constant | `O` | arithmetic |
| `E` | enter or leave a lock | `P` | a statement that does nothing |

## contexts and objects

A context is written `[…]`. The empty one is `[]`. Its parts are split by ` | `; the last one is the receiver object.

| Part | Meaning |
|---|---|
| `new <class> at <place>` | an object made there |
| `creation <place> in …` | a lambda made there |
| `merged <class> {…}` | several objects taken as one |
| `mock …` | an object that no instruction makes, such as one made by reflection |
| `site …` | a call site |
| `type …` | any object of a type |

`objects` has one row per object: its class, its text, the id of its context.

## The key

One line per input, sorted. A key holds versions and checksums, and never a path or a time.

| Line | Names |
|---|---|
| `client` | the SHA-256 of the client file |
| `client-java` | the Java version the client runs on |
| `lib` | each library and its SHA-256 |
| `jdk` | the exact Java runtime that was read |
| `system` | the operating system whose libraries were taken |
| `taie` | each file of the solver |
| `solve-plugin`, `dump-plugin` | our own code that ran in the solve |
| `table`, `data` | the lists and notes that were read by hand |
| `options` | all options that differ from their default |
| `entries` | the methods the analysis starts from, as a checksum |
| `server-getter`, `client-side-getter` | the two methods the client premises are about |
| `java-packages-closed`, `static-final-own-stores` | premises that are always taken |
| `format` | the number of an older text form |

Equal keys mean equal inputs.

## The form of a release

> **Planned.** This is form 1, as it was tried on 1 January 2027. It can still change before the first release.

A release holds 17 files packed with xz and three small lists you can read:

| File | Holds |
|---|---|
| `contents.tsv` | first the row `format`, a tab and `1`. Then name, size and SHA-256 of each file of the full graph that is to be rebuilt |
| `inputs.tsv` | the files of the game, its libraries and the Java runtime that are needed, each with its SHA-256 |
| `digests.txt` | further checksums |

In the packed files, each name, text and constant of the game and the libraries is replaced by a number. The number is a place in the sorted list of all names in the files of `inputs.tsv`. There are no
method bodies of the game, a library or Java. The packer stops if it meets one.

`rest.txt.xz` holds the methods that the solver made itself and that stand in none of those files:

- the methods of the classes that Java makes while a program runs, for an interface without a class of its own (proxies). The solver writes them after Java's rule.
- stand-ins for classes that a library names but that no file has, because an optional library is missing. The solver gives them the methods every object has, and the ones somebody calls. Their names come
  from the library that names them; their bodies only return and are the solver's own.
- the body of `Object#clone`, which Java has only as machine code.

A reader that does not know the number after `format` must refuse the release. The flows are left out and listed as left out.

The packed bytes depend on the level, the number of threads and the version of xz: the files of the graph are packed with `-9e`, the flows with `-9`, each with one thread. So whether two releases hold the same
is asked of the unpacked content, by the SHA-256 in `contents.tsv`, never of the `.xz` files.

## The list of files

`files.tsv` names everything a computer needs to make the full graph again. Its first two rows are `form	1` and `graph	<name of the release>`: an old list put up under a new name is refused. Then each file has
a row with five columns: role, name, address, bytes, SHA-256. The address `-` means: a file of the same release.

| Role | Says |
|---|---|
| `published` | a file of the graph in the form above |
| `program` | the jar of the game, at Mojang's address |
| `library` | the jar of a library, in the order of the class path |
| `runtime` | `release` and `lib/modules` of the Java the game comes with |
| `solver` | a jar of the solver, in order. It makes the bodies of the methods from the jars. Those of other projects come from Maven Central, our own two or three lie in the release |

A reader refuses a name that is not a plain one, a file named twice, and a list that misses a file. `lib/jrt-fs.jar` of the runtime is not in the list: its code runs on your computer, so it is always
copied from the Java that runs there.

The program in `finish` writes the list: `list <folder of a packed run> <name of the release>`. It works for clients only, as the program of a server lies in a jar with other jars.

## The recipe

`recipe.tsv` stands in every release. It says all that is needed to [make the graph again](../guides/reproducing.md). One fact per row, split by tabs, in UTF-8. No path of a computer stands in it.

A row has seven columns: part, name, value, bytes, SHA-1, SHA-256, address. What a row does not have is a `-`. Lines that start with `#` are comments.

| Part | Says |
|---|---|
| `RECIPE` | `side`, `game`, `number`: the three parts of the release's name; `graph format`: the form of the graph's files; `form`: the version of the recipe's own form (`1`); `heap`. The number and the graph format are there once a release is made |
| `INPUT` | each file the run read: Mojang's version file, the game, its libraries, the files of the Java runtime; with address, size, SHA-1 and SHA-256 |
| `JAVA` | the exact Java that ran the solver, with address and checksum |
| `SOURCE` | the commits of this repository and of our fork of Tai-e, with their addresses |
| `SOLVER` | each jar of the solver with its checksum |
| `OPTION` | every option that was set. The others have the value the commit of the fork gives them |
| `FILE` | each file in `recipe-files.zip` with its SHA-256: settings, lists, library notes, premises |
| `COMMAND` | each argument of the command, in its order |
| `RESULT` | the checksum over all sorted calls, the counts, and each check with `GREEN` or `NOT_RUN` |
| `MACHINE` | time, threads and memory. Only this part may differ when the graph is made again |

An empty field is a fault, and then there is no release.
