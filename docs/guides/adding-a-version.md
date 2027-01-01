# Adding a version

> **Planned.** The code is not in this repository yet. This page gives the order of the work and what a person has to decide.

A new version of the game is mostly work for the machine. What needs a person is everything that was **read by hand** and may have changed.

## 1. What is new?

Compare Mojang's version file with that of the last version. For each library:

- **The same checksum:** nothing to do.
- **A new checksum:** every rule that names this library is switched off until somebody has looked at the new file.
- **A new library:** look for native methods, reflection, and uses of `Unsafe`.

Look at the Java version as well. The rules about the Java runtime hold for one exact build.

## 2. Read again what was read by hand

| List | What it says |
|---|---|
| library notes | for each library file: what it does by reflection and with native code |
| native callbacks | which methods native code calls back |
| foreign uses, uses of memory offsets | places that were read one by one |
| containers | places whose containers are kept apart or share one content |
| rule pins | the class files a rule was written for |

Never copy a row to a new checksum without reading. "It is surely the same" is how a graph becomes wrong without anyone noticing.

## 3. Check the premises

Go through [Premises](../reference/premises.md). Does each one still hold? The two about the client name two methods, `Level#isClientSide()` and `Level#getServer()`. If one of them was renamed or changed, stop here.

## 4. Try, solve, check

As in [Solving a version yourself](solving.md). Then compare with the graph of the last version. A method that was reached there and is not reached here needs a known
cause: it was removed, it was renamed, or the game no longer calls it.

## 5. Ask it something you know

Pick a few questions whose answers you have read in the code, and ask them. Write down answers that surprise you and read those places.

## 6. Publish

See [Publishing a release](publishing.md).
