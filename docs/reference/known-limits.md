# Known limits

What the graphs do not tell you, or not fully. Numbers are from the client graphs of 1 January 2027, read by the independent checks. They will be
replaced by those of the first releases.

## By design

**A call in the graph is possible, not certain.** The analysis keeps every way it cannot rule out. Some never happen.

**No values.** The graph does not know numbers or the contents of texts. Both branches of an `if` count, apart from those the
[premises](premises.md) decide.

**No order and no time.** You cannot ask what runs first, how often, or for how long. Within one method, the full graph has the statements in their
order, but not which of them run.

**No state.** The graph shows who writes a field and who reads it. It does not know whether the value is out of date when it is read.

**Threads only by their ways.** You can ask which methods can be reached from a thread's start. Code that asks at run time "am I on the main thread?" and
then hands the work on looks as if it could run on both.

**One program.** Each graph is of one version's own files. Mods, server plugins and changed clients are not in it.

**Client graphs have no server.** No integrated server, so no single player.

## Calls that are not known whole

These places are marked as open in the graph. A careful answer names them.

| What | 26.2 | 26.3 |
|---|---|---|
| calls by reflection with a part that is not known | 1,405 | 1,443 |
| calls to code the Java runtime makes while the program runs, without a model | 7,271 | 7,445 |
| calls into classes that are in none of the files | 1,192 | 1,195 |
| calls through a method handle | 160 | 162 |

**Native code.** What a native method does inside is unknown. Known callbacks from native code are in the graph: 9,774 edges in 26.2 and 9,923 in 26.3. What native code
hands over in such a callback is not known.

**Java's own text drawing.** The Java runtime has a part that shapes letters for its own windows (`sun/font/HBShaper`). It hands seven of its functions to native code, which calls them later. The analysis does not
follow these seven places. So the seven functions, and nine methods that only they call, look as if nothing ran them. The game does not draw its text this way, and we know of no library that does.

## Exceptions the Java runtime throws by itself

The analysis makes no object for a `NullPointerException`, an index out of bounds, a failed cast or a division by zero. So:

- a `catch` block that only such an exception reaches can hold an empty variable;
- a question about "all exceptions that arrive here" cannot be answered from the sets of objects.

An extra rule, `jvm-exceptions`, lists the handlers that can take such an exception. Count a variable in such a handler as **open**: it can hold more than the graph names. The same is true if the graph
already knows some other exception there, and for calls on that variable. *(The reader is to say this by itself. Planned.)*

## Numbers moved through a handle

Some code reads and writes fields through a variable handle instead of directly. Moving an *object* this way is followed. Moving a *number* is not always
named: 138 calls in 26.2 and 146 in 26.3. For 112 and 120 of them the field or array is known from a separate look. The other 26 are all in Netty: 18 read or
write numbers in a byte buffer, 8 count references to a buffer.

No object is lost there, as a number is no object. But if you ask "who writes this number", take these places into account.

Seven calls in 26.2 and eight in 26.3 move an object through a handle and are marked as open. All of them work on bytes outside Java's memory.

## Too much in the graph

These places make an answer larger than the truth. They never hide a call.

- **Shared containers.** Two lists made at the same place in the code can look like one. Then something put into one seems to come out of the other. The
  containers that matter most are kept apart, by a list of places.
- **Merged arrays.** Where reflection could make arrays of a great many types, one object stands for all of them.
- **Loot functions in 26.2.** `LootItemFunctions#compose` and `#decorate` call about 400 functions that have nothing to do with them.
- **`equals` on annotations.** One reflective call in the Java runtime seems to run 2,696 methods in 26.3 that are no members of an annotation. A rule that removes them is planned
  for the next graphs.

**An object too many would not be noticed.** The check that looks for this, the *walk back*, was not run on these two graphs. See
[Checks](checks.md).

## Cut out by a rule

Stated facts and rules remove calls that cannot happen. Each cut stands in the file `decided`, with its rule: 1,435 rows in 26.2 and 1,447 in 26.3 name targets that were left out. If a rule
cut something without writing a row, no check would see it directly.

## The files themselves

- **Flows are left out.** How objects move between variables fills more than all other files together: 627 MB in 26.2 and 574 MB in 26.3. The stored graph names that
  file, its size and its checksum, and says that it was left out. A question that needs it is refused.
- **The check for names in a release has limits.** In two files that hold nothing but numbers, it finds a name that was written as numbers only from 8 letters on. See
  [What is published](../what-is-published.md#how-we-check-that-nothing-else-slips-in).
- **The line of a statement** is the line in Mojang's source, as far as the class file has it.
- **Lambda names** such as `lambda$tick$3` come from the compiler. They can change with every version, even if the code is the same.

## Tests that run on Windows only

The solver knows the native methods of Java for Windows only, as our graphs are those of a game on Windows. 29 quick tests solve a small program together with the Java they run on. On
Linux they are left out (`@WindowsLibrary`). GitHub builds on both systems, so they run there too. The Linux build says how many it left out: `tests left out on this system`.

A solve on Linux is not affected. It reads the library of the game's own Java.

## Tests that are still missing

Two tests of the solver need a reader that is not in this repository yet. They come with it. Until then, nothing here checks the following:

- **Calls that are marked as dead** (`DeadCallsGraphTest`). The graph calls a call without a target *dead* only if the method around it proves that no object can arrive there. The test runs a small
  program and checks that no call that really runs is marked so. It also checks which library methods are marked as a way into native code.
- **The rule about `instanceof`** (`InstanceOfFoldGraphTest`). The rule removes branches of an `instanceof` test that cannot be taken. The test solves a program with and without the rule. It checks that
  only those branches are gone, that every method the program really calls is still there, and that making the graph again from the stored result gives the same one.
