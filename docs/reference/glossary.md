# Glossary

**Abstract class, abstract method.** A method without a body. Classes below it write the body.

**Attestation.** A signed statement, kept by GitHub, that a file was made by a certain repository.

**Bytecode.** What a Java class file holds: the instructions for the Java runtime. The analysis reads it. It never sees the source code.

**Call graph.** The list of which method can call which.

**Call site.** One place in the code where a call stands.

**Checksum.** A short number worked out from a file. If one byte changes, the number changes. We use SHA-256.

**Class initialiser.** Code that runs once, when a class is used for the first time. No call in the program names it.

**Context.** One of several situations a method is looked at in. `List#add` can be looked at for each list by itself. That way, things from different lists do not mix.

**Descriptor.** The types a method takes and gives back, in the spelling of class files: `(IZ)V` takes an `int` and a `boolean` and gives nothing back.

**Edge.** One entry of a call graph: from a call site to a method it can run.

**Fold.** To replace a question by its known answer before the analysis starts. See [Premises](premises.md#every-level-is-client-side).

**Integrated server.** The server that runs inside the client in single player. It is not part of the client graphs.

**Key.** The list of everything a graph was made from. Equal keys mean equal inputs.

**Lambda.** A function written in place, such as `() -> jump()`.

**Method handle, variable handle.** Java objects that stand for a method or a field and can be used to call or change it.

**Native code.** Code that is not Java, such as the graphics driver's library.

**Object, in the graph.** Not one single object of a running game, but all those made at one place in the code, in one context.

**Open.** The analysis knows that it does not know the whole answer here.

**Override.** A class writes its own version of a method it inherits.

**Phantom class.** A class that is named in the code but is in none of the files.

**Points-to analysis.** Working out which objects each variable can hold. This is what the call graph comes from.

**Premise.** Something the analysis takes as true without a proof. See [Premises](premises.md).

**Proxy.** An object whose class Java makes while the program runs. All its methods lead to one handler.

**Reached.** The analysis found a way from a start of the program to this method.

**Reader.** In [Checks](checks.md): the separate program that checks a finished graph. Elsewhere: the library that opens a graph.

**Receiver.** The object a method is called on. In `entity.tick()` it is `entity`.

**Reflection.** Java code that looks up classes and methods by name while it runs.

**Solve.** To run the analysis until nothing new is found.

**State of an answer.** *whole*, *open* or *not-run*. See [Asking questions](../guides/asking-questions.md).

**`Unsafe`.** A class of the Java runtime that reads and writes memory directly.

**Version file.** A file Mojang publishes for each version. It names the client and all libraries, with sizes and checksums.
