# Options

Every graph names the options it was solved with, in the line `options` of its [key](file-format.md#the-key). Two graphs can only be compared if you look at their options first.

This page lists the options of the client runs of 1 January 2027, 26.2 and 26.3. The two runs differ only in the lists of containers they name. Options marked **next** are planned for the next
graphs.

How to read the column *Effect*:

- **only speed**: the same calls come out. Only time, memory or the order of the work changes.
- **adds**: calls appear that were missing before.
- **finer**: things are kept apart that were one before, so calls that cannot happen disappear.
- **cuts**: calls that a rule shows to be impossible disappear. If the rule rests on a [premise](premises.md), this is said.

An option that is not in the key has the solver's default value.

## The base

| Option | Value | Effect | What it does |
|---|---|---|---|
| `cs` | `1-scopeHybrid` | finer | the main choice. A method of the game in the chosen packages is looked at once per receiver object, or per call site if it is static. Everything else once |
| `service-loader-providers`, `service-loader-world-services` | on | adds | classes that `ServiceLoader` finds |
| `service-loader-site-contexts` | on | finer | each such search is looked at by itself |
| `library-data` | a folder | | notes about each library file, and the checksums of the files the rules were written for |
| `plugins` | a list | adds | our own additions: entry points, record methods, variable handles, callbacks from native code, serialization, the premise "no server", and the writer of the result |

Two choices are the default of the solver and so do not stand in the key: libraries and the Java runtime are read too, not only the game; and methods the Java
runtime calls by itself, such as class initialisers, count as starts.

## Kept apart

Without these, objects of unrelated callers mix in shared library code.

| Option | Effect | What it does |
|---|---|---|
| `container-receiver-contexts`, `container-receiver-classes` | finer | the insides of `ArrayList`, `HashMap` and `HashSet` are looked at per container |
| `container-receiver-owners` | finer | a list of further places whose containers are kept apart |
| `container-receiver-shared` | coarser, to save memory | a list of containers that share one content, as keeping them apart gains nothing |
| `container-receiver-immutable` **next** | finer | the same for `List.of` and `List.copyOf` |
| `collect-site-contexts` **next** | finer | each call of `Stream.collect` by itself |
| `map-compute-site-contexts` | finer | each call of `computeIfAbsent` by itself |
| `function-site-contexts` | finer | methods that take a function, per call site |
| `method-util-site-contexts` | finer | each use of the Java runtime's `MethodUtil` by itself |
| `maker-result-types` | finer | small methods that make and return a container, per caller |
| `receiver-classes`, `owner-classes`, `owner-containers`, `owner-factories` | finer | a few named classes, such as the local player, with all their parts |
| `throwable-receiver-contexts` | finer | each exception has its own message and cause |
| `copies-per-call-site` | finer | an array copy is a new array |
| `getter-inlining`, `identity-call-passthrough`, `identity-call-receiver` | finer | simple getters, and methods that only return what they got, are read at the caller |
| `lambda-creation-contexts`, `lambda-creation-nesting`, `lambda-creation-nesting-direct`, `lambda-creation-root-context`, `lambda-new-heap-context` | finer | the body of a lambda belongs to the place that made it |
| `context-library-callbacks` | finer | library code that calls back into the game |

## Reflection

| Option | Effect | Premise |
|---|---|---|
| `reflection-members`, `reflection-members-unify`, `reflection-field-name-lookups`, `reflection-caller-class`, `reflection-get-class-uses` | adds: members found by name, lists of members, and the class of an object | no |
| `reflection-unresolved-cast-instances` | adds: if a class is unknown but the new object is cast to a type, every subtype counts | no |
| `proxy-classes`, `reflection-annotations`, `reflection-type-annotations` | adds: proxies and annotations behave as in Java | no |
| `boxed-values` | adds: the call of `valueOf` when a number is boxed | no |
| `reflection-args-arity`, `reflection-args-positional`, `reflection-bounce-arguments`, `reflection-tested-arguments` | cuts: arguments go only to the parameters they fit | no |
| `reflection-record-constructors`, `reflection-hidden-constructors`, `reflection-composite-data-object-guard`, `reflection-trampoline-invocable` | cuts: targets the Java runtime itself rules out | no |
| `reflection-new-instance-access` | cuts: constructors the caller may not use; Java throws an exception there | no |
| `reflection-encapsulated-fields-jdk-rules`, `reflection-encapsulated-methods`, `reflection-openers-annotation-members`, `reflection-openers-module-precise`, `reflection-openers-reflective-receivers`, `reflection-openers-site-members`, `reflection-openers-site-members-wide`, `reflection-jdk-by-module`, `reflection-trampoline-unnamed` | cuts: private members of the Java runtime nobody has opened | nothing is opened at the start; native code opens nothing |
| `reflection-getters-model-return`, `reflection-getters-model-return-named` | cuts: a list of members holds the members of the asked class only | no |
| `reflection-exact-params`, `reflection-box-arguments`, `reflection-tested-constructors`, `reflection-tested-methods`, `reflection-tested-copies`, `reflection-named-lookups` | cuts: what the code tests before the call counts | private fields of the Java runtime |
| `reflection-empty-arrays` | cuts: a constant empty array hands over nothing | `static final` fields |
| `reflection-dmh-no-reflective`, `reflection-logging-access`, `reflection-mbean-interface-methods`, `reflection-relay-targets`, `reflection-rmi-dispatch-interface-methods`, `reflection-trampoline-bounce` | cuts: single places with a known purpose | yes |
| `premise-trampoline-no-unsafe`, `premise-invokable-no-unsafe`, `premise-relay-holders-own-new`, `guava-invokable-no-reflective` | cuts: the same | yes |
| `reflection-client-jars` | cuts: libraries do not call the game by reflection | yes |
| `reflection-annotation-equals-members` **next** | cuts: comparing two annotations calls only members of annotations | yes |
| `reflection-relay-urlhandler` | cuts: one place in ICU4J. Not in the runs of 1 January 2027 | yes |
| `reflective-array-merge`, `reflective-array-merge-alone` | coarser, to save memory: too many array types at one place become one object | no |

## Gson, serialization and native code

| Option | Effect | Premise |
|---|---|---|
| `gson-read-closure`, `gson-entry-jars`, `gson-read-targets-kept`, `gson-write-accessor-record` | cuts: Gson makes and reads only the classes it was asked for | yes |
| `gson-kept-types-given` | adds: types Java reads from a signature text | as `gson-read-closure` |
| `gson-reflect-guards`, `gson-reflect-guards-2`, `gson-bound-fields-instance-only`, `guard-equalsbuilder-recursive` | cuts: tests in the libraries' own code | no |
| `serial-fields-closure`, `serial-fills-created`, `serial-stores-deserializable` | cuts: what an object read from a stream can be and hold | `static final` fields; native code of the Java runtime; nothing is opened at the start |
| `unsafe-array-elements`, `unsafe-compare-loads`, `unsafe-offset-universe`, `unsafe-skip-nonfunctional-arrays`, `unsafe-sun-misc-offsets`, `unsafe-universe-typed-summaries`, `unsafe-unmodelled-at-site`, `unsafe-updater-fields`, `varhandle-references-linkage-only` | cuts: a memory offset or a handle stands for the field it was made for | memory offsets, variable handles and `static final` fields |

## The game and the language

| Option | Effect | Premise |
|---|---|---|
| `instance-of-fold` | cuts: tests for server-side classes are false | every level is client-side, no server |
| `class-tests`, `class-tests-kinds`, `class-checker-arguments` | cuts: what the code tested about a class before using it | no |
| `clone-checks-cloneable`, `empty-finalizers-unregistered`, `array-returns-by-argument`, `array-self-stores` | cuts: as Java itself works | no |
| `premise-sort-own-elements` | cuts: sorting writes only into its own arrays | yes |
| `privileged-bodies`, `class-start-exceptions`, `initialize-default-superinterfaces`, `current-thread-set-threads` | adds: details of how Java runs | no |
| `cast-operand-filter` | the same calls; a variable that is only cast holds only what passes the cast | no |

## Only speed

`array-index-edge-fingerprints`, `reflection-annotation-index`, `array-store-incremental-filter`, `call-edge-chunks`, `call-hubs`, `call-site-pages`, `collect-throw-results`, `exception-rings`, `lambda-deterministic-order`, `lambda-own-args-direct`,
`lambda-shared-captured-passes`, `lambda-shared-edges`, `lambda-shared-receiver-groups`, `lambda-shared-slot-ranges`, `lambda-site-sources`, `lambda-skip-repeated-call`, `log-statistics`, `pack-cold-deltas`, `pack-cold-sets`, `pending-merge-memo`, `perf-dispatch-fastpath`, `perf-guard-cache`, `perf-lazy-writer-origin`, `perf-receiver-runs`, `perf-receiver-splits`, `pfg-cycle-collapse`, `pfg-cycle-collapse-keep-boundaries`, `pfg-cycle-collapse-pace`, `pfg-other-edge-tags`, `pfg-plugin-flows`, `pfg-plugin-flows-on-disk`, `pfg-shared-array-edges`, `pfg-transfer-union`, `release-solver-state`, `share-filtered-sets`, `share-points-to-sets`, `tag-code-bits`,
`word-merges`, `worklist-order`

Two of these need a note:

- `pfg-transfer-union` changes more than speed. It keeps every flow between two places, where the original keeps the first one. So it can add calls.
- `pfg-plugin-flows` only writes down more, so that the [checks](checks.md) can ask it.

## Changing an option

- A changed option means a new graph. Its key differs, so it cannot be taken for the old one.
- Compare the new graph with the old one. Each lost method needs a known cause.
- A rule that cuts calls needs a proof or an accepted premise, and a planted fault that its check finds.

The exact text of most options stands beside the option in the solver, in the file `tai-e-analyses.yml`. A few belong to our own additions and will be described with the
code of the `solve` module *(planned)*.
