# Premises

A premise is something the analysis takes as true without a proof. We write each one down, as an answer is only as good as its premises. If one does
not hold for your question, do not use the answer.

Each entry says what is assumed, why it is reasonable, what the graph lacks if it is wrong, and what would break it. The short name in front, such as `level-client-side`, is the name the library notes and
messages use. The other words in code type are the [options](options.md) that rest on the premise.

These are the premises of the **client** graphs. A premise accepted for the client does not count for a server graph. It is judged again there.

## What the program is

### The unmodified game runs, and nothing is added to it
<a id="official-start"></a><a id="official-libraries"></a>`official-start`, `official-libraries`

**Assumed:** the game is started with the arguments and system properties of Mojang's version file. It has loaded exactly the libraries named there. Nothing else changes its code or that of the Java runtime.

**Why:** this is how the launcher starts it.

**If wrong:** calls from or into the added code are missing. So are ways that only open with another system property.

**What breaks it:** mods, mod loaders, Java agents, a changed library, another Java version, extra start arguments.

### An object of a class that is in no file does not exist
**Why:** Java cannot make an object of a class it cannot load. Some libraries name classes that are not shipped with the game.

**If wrong:** calls on such objects are missing.

**What breaks it:** somebody adds the missing library.

### No package of the Java runtime is opened when the game starts
Always taken. In the key of a graph it is called `java-packages-closed`.

**Why:** Java forbids access to its own private parts unless a start option allows it.

**If wrong:** calls by reflection into private parts of the Java runtime are missing.

**What breaks it:** a start option such as `--add-opens java.base/java.lang=ALL-UNNAMED`.

### A program starts where we say it starts
The analysis starts at the game's `main` method and at a short list of methods the Java runtime calls itself, such as the end of a thread.

**If wrong:** everything that only the missing start would reach is missing.

## What the client is

### Every level is client-side
<a id="level-client-side"></a>`level-client-side`

**Assumed:** `Level#isClientSide()` answers *true*. Where the code asks this and decides at once, only the client's branch is kept. No level exists that always answers *false*, such as a `ServerLevel`
(`instance-of-fold` and the folded copy of the client file).

**Why:** a client graph is about a player on a remote server.

**If wrong:** the other branch is missing. In the 26.3 graph, 4,556 calls were taken out this way (1 January 2027). The file `folded` names each one.

**What breaks it:** single player, a world opened to the local network. Both run a server inside the client's process.

### No server object exists
<a id="no-server-objects"></a>`no-server-objects`

**Assumed:** the client never makes an object of the type `Level#getServer()` returns, nor a `ServerPlayer`, nor an object of a class below them.

**Why and when it breaks:** as above.

## Private fields that nobody else changes

Many rules read a library and see: this field gets its values only here. That is true as long as no other code changes the field behind the library's back.
Java has ways to do that: reflection, method handles, the class `Unsafe`, and native code.

| Name | Assumed: nobody changes, other than the code that owns it | Used for | If wrong |
|---|---|---|---|
| <a id="jdk-private-fields-own-stores"></a>`jdk-private-fields-own-stores` | private fields of `java.base`, the core module of the Java runtime, and the elements of arrays it keeps privately | `reflection-box-arguments`, `reflection-exact-params`, `reflection-tested-constructors`, `reflection-tested-methods`, `reflection-named-lookups` | some targets of reflective calls are missing |
| <a id="static-final-own-stores"></a>`static-final-own-stores` | `static final` fields, by `Unsafe` or native code | always taken; empty argument arrays, memory offsets of fields | the same; also objects stored through such an offset |
| <a id="logging-methods-map-own-use"></a>`logging-methods-map-own-use` | the map of methods in the Java runtime's logging bean | `reflection-logging-access` | targets of one reflective call |
| <a id="rmi-method-maps-own-use"></a>`rmi-method-maps-own-use` | the maps of methods in `sun.rmi.server` | `reflection-rmi-dispatch-interface-methods` | targets of one reflective call |
| <a id="mbean-fields-own-stores"></a>`mbean-fields-own-stores` | the private fields of `com.sun.jmx.mbeanserver`; and nobody else calls its inner methods | `reflection-mbean-interface-methods` | targets of two calls for management beans |
| <a id="relay-final-fields-own-stores"></a>`relay-final-fields-own-stores` | the final fields of one class each in JNA, JOpt Simple and Guava that hold a method to call | `reflection-relay-targets` | targets of these three calls |
| <a id="relay-holders-own-new"></a>`relay-holders-own-new` | the same three classes: only their own library makes objects of them | `premise-relay-holders-own-new` | the same |
| <a id="guava-constant-maps"></a>`guava-constant-maps` | maps of methods in Guava's `reflect` package that are filled once, from the methods of a fixed class. They give back only these values | `reflection-relay-targets` | targets of Guava's call |
| <a id="url-handlers-own-use"></a>`url-handlers-own-use` | the map of URL handlers in ICU4J | `reflection-relay-urlhandler` *(not in the runs of 1 January 2027)* | targets of one call |
| <a id="annotation-fields-own-stores"></a>`annotation-fields-own-stores` | the fields `type` and `memberMethods` of the Java runtime's annotation objects | `reflection-annotation-equals-members`; each start searches the files of the version for a way to do it and switches the rule off if there is one | targets of one call; the file `decided` names every target left out |

**Why it is reasonable:** we know of no code in the game or its libraries that does this. It is not proven.

**What would break it:** a library that patches private fields at run time.

## Reflection with a known purpose

Some code calls "any method" by reflection, yet each caller has a narrow purpose. Without these premises such a place would seem to call nearly the whole program.

| Name | Assumed | Why | Option |
|---|---|---|---|
| <a id="no-foreign-reflection"></a>`no-foreign-reflection` | No class outside the client runs a client method or constructor by reflection or through a method handle it looked up, and none makes a client object without a constructor. Named exceptions: Gson making objects, Gson reading records, the `values()` of enums, and the method handles that belong to the client's own lambdas and the like. | The libraries were written without knowledge of the game. For each library file, the places that could do it are listed, some by hand and some by a program. That list is no proof | `reflection-client-jars` |
| <a id="jopt-reflection-own-use"></a>`jopt-reflection-own-use` | JOpt Simple's helper for reflective calls is only called by one class of JOpt Simple, and never by reflection | read in its code | `reflection-relay-targets` |
| <a id="trampoline-through-method-util"></a>`trampoline-through-method-util` | The Java runtime's helper `Trampoline` is only entered through `MethodUtil` | read in its code | `reflection-trampoline-bounce` |
| <a id="trampoline-no-unsafe"></a>`trampoline-no-unsafe` | `MethodUtil` never calls a method of `Unsafe` or of an atomic field updater | its callers are beans, management and Swing | `premise-trampoline-no-unsafe` |
| <a id="invokable-no-unsafe"></a>`invokable-no-unsafe` | Guava's `Invokable` never does either | it is used for the type tokens of Guava | `premise-invokable-no-unsafe` |
| <a id="guava-invokable-own-use"></a>`guava-invokable-own-use` | Only Guava's own code makes an `Invokable` from a method | read in Guava 33.5.0, 33.6.0 and 33.8.0 | `guava-invokable-no-reflective` |
| <a id="method-handle-classes-not-reflective"></a>`method-handle-classes-not-reflective` | No reflective call runs a method of the Java runtime's inner class `DirectMethodHandle` or its `Holder` | the class is private to the Java runtime | `reflection-dmh-no-reflective` |

**If one is wrong:** targets of that reflective call are missing.

**What would break it:** a new version of the library. So each of these options is tied to the exact files that were read. With another
file the rule switches itself off, which ends the run.

### The arguments of a reflective call decide what it can run
The analysis reads which arguments a reflective call hands over and leaves out methods they cannot fit. This is always on and belongs to no option. It rests on two premises:

| Name | Assumed | Why |
|---|---|---|
| <a id="reflective-call-keeps-arguments"></a>`reflective-call-keeps-arguments` | `Method.invoke` and `Constructor.newInstance` neither change the array of arguments nor hand it to other code | read in the Java code of the Java runtime. Its native part was not read |
| <a id="lambda-objects-check-arguments"></a>`lambda-objects-check-arguments` | The object made for a lambda checks its arguments against the types it was declared with | the specification of `LambdaMetafactory` says so |

**If one is wrong:** targets of reflective calls are missing.

**What would break it:** another Java runtime that does this differently.

## Gson

Gson makes objects and sets fields by reflection, guided by types.

| Name | Assumed | Option |
|---|---|---|
| <a id="gson-declared-types"></a>`gson-declared-types` | Gson makes only objects of the classes it is asked for, of the types of their fields, of their superclasses, and of classes named in a `@JsonAdapter` annotation | `gson-read-closure` |
| <a id="gson-direct-callers"></a>`gson-direct-callers` | Methods of the client and of Authlib that hand a type to Gson are called directly, never by reflection or through a method handle | `gson-entry-jars` |
| <a id="gson-internals-own-use"></a>`gson-internals-own-use` | Nobody but Gson calls the inner methods that make objects, read fields and write records | `gson-read-targets-kept`, `gson-write-accessor-record` |

**Why:** read in the code of Gson 2.13.2, 2.14.0 and 2.15.0.

**If wrong:** classes that only Gson makes are missing, and so is everything called on them.

For 26.1.2, DataFixerUpper also counts as a caller of Gson. Its four classes that use Gson only handle trees of JSON values and hand over no type.

## Native code

### Native code calls back only what it was given for that
**Assumed:** if native code gets an object, it calls only the abstract methods of the parameter's declared type. Calls that do not fit this rule stand in a list
read by hand. <a id="upcall-bound-class"></a>One row of it is a premise of its own, `upcall-bound-class`: the callback maker of LWJGL 3.4.3 binds only objects of the class its row names.

**Why:** this is how callbacks are written. LWJGL and JNA follow it.

**Checked:** a native method may also have a parameter that is `Object`, an array, or a class that can be extended. The rule does not cover these. So the start lists every such method of the libraries. It is harmless if no class of the game is below the type of the parameter, or if no code of the release names the method. Otherwise somebody has read its source, in the version of that jar, and noted the place in `solve/libraries/<library>/natives-read.tsv`. One that is none of these makes the finished run red.

**If wrong:** calls from native code into the game are missing.

**What would break it:** a native library that looks up a method by its name. A new version of a library with unknown native uses ends the run until somebody has read
them.

### Native code of the Java runtime keeps to itself
| Name | Assumed | Used for |
|---|---|---|
| <a id="native-no-set-accessible"></a>`native-no-set-accessible` | No native code opens a private method, constructor or field of a `java.` class to reflection | `reflection-encapsulated-methods`, `reflection-encapsulated-fields-jdk-rules` |
| <a id="register-natives-no-serial-lookup"></a>`register-natives-no-serial-lookup` | The native set-up methods of the Java runtime do not call Java code that asks how a class is serialized | `serial-fields-closure` |
| <a id="intrinsics-no-serial-lookup"></a>`intrinsics-no-serial-lookup` | The same for a list of further native methods | `serial-fields-closure` |

**Why:** they have other work to do: they register functions, copy memory or compare numbers.

**If wrong:** calls into private parts of the Java runtime, or values read from a stream, are missing.

### Memory offsets are used for the field they were made for
<a id="field-offsets-have-a-field"></a>`field-offsets-have-a-field`

**Assumed:** each memory offset of a field that code outside the Java runtime gets hold of belongs to a field Java knows. For every other use, and for every use that doesn't name its field directly, either somebody read the code and noted the fields in `unsafe-offset-uses.tsv`, or the run finds the fields in the bytecode itself. Where the bytecode doesn't tell, every field counts. Then the graph is wider, and nothing is missing. The unsafe class inside Java also reaches fields of records, which the analysis leaves out. So there the run is refused instead.

**Why:** anything else is undefined in Java and would crash or corrupt the program.

**If wrong:** objects stored through such an offset are missing.

### Variable handles are entered through the Java runtime only
<a id="varhandle-linkage-only"></a>`varhandle-linkage-only`

**Assumed:** nobody calls the inner access methods of the class `VarHandleReferences` by reflection or through a method handle. They run only when code uses a variable
handle in the normal way, and the analysis follows that (`varhandle-references-linkage-only`).

**Why:** the class is private to the Java runtime.

**If wrong:** reads and writes of fields through such a call are missing.

### Sorting only writes into its own arrays
<a id="sort-own-elements"></a>`sort-own-elements`

**Assumed:** the sort routines of `java.util` move elements within the array they sort and their own work arrays (`premise-sort-own-elements`).

**If wrong:** elements are missing in arrays that were sorted.

## How a premise gets in

1. Somebody reads the code it is about and writes down the exact wording.
2. The analysis checks as much of it as it can, for example that the library file is the one that was read.
3. The owner of the project accepts it. Only then may a published graph use it.
4. Its text goes into this page. Its option stands in the key of every graph that uses it.

A rule that finds its premise broken switches itself off. That is never silent: a run in which an accepted rule switched itself off is stopped.

## Found one that is wrong?

Please open an issue "Wrong answer" and say which code does it. That is among the most useful reports we can get.
