# Checks

A graph passes several checks before it may be published. This page says what each one shows, and what it does **not** show. No check proves that a graph is
perfect.

## The idea

The program that solves and the program that checks share no code. The *reader* (so we call the checking program) takes the finished graph. First it compares
the stored statements with the class files of the game, the libraries and the Java runtime. Then it goes through every statement and asks: does the graph
hold what this statement demands?

To know that a check can fail at all, we plant faults. A copy of the graph gets a wrong row, and the check must find it. A check that stays green with a planted fault is worth nothing.

## Before the solve

| Check | It shows | It does not show |
|---|---|---|
| **Inputs.** Every file has the size and checksum Mojang's version file names, and the solve gets a copy of its own | the right game, the right libraries | that these files are free of faults |
| **Java runtime.** The image that is read is the official one of the exact version | the calls of the Java runtime are those of players | anything about another Java version |
| **Build.** The solver's files are those that were accepted, by content | no half-finished solver was used | that the solver is right |
| **Options.** Each option is the accepted one. An unknown option ends the start | the graph was made as documented | that the options are a good choice |
| **Messages.** Each message the solver can print has been judged by a person. One that means "a rule switched itself off" ends the run | no rule stands down in silence | that the rule is right |
| **Beginning.** The step `begin` lets the analysis read all settings, lists and notes of a version, and ends it once it works on the calls. Run it for every version before you push a change to the solver or to one of these files | the solver takes everything it is told | that the solve ends well, or that the graph is right |

## While it runs

Limits on time, memory, and the number of contexts end a run that goes wrong. They protect the machine and say nothing about the result.

## After the solve

| Check | It shows | It does not show |
|---|---|---|
| **Libraries.** Somebody has read every library of the run | what a library does by reflection or in native code has been looked at | that the reader was right |
| **Missing classes.** A class that the code names and the solver did not find is in no file of the release and not in Java, and neither is its package | no file is broken, and none was left unread. The list is made new in every run (`missing-classes.tsv`); the log shows its length and checksum | that the game never asks for such a class from elsewhere, such as from a mod |
| **Files** (`facts`) | every file is whole, belongs to the same run and fits the others; the stored statements are those of the class files | that the calls are right |
| **Accepted graph** (the step `accepted`) | every part of the result has the checksum a person accepted for this version | that the accepted graph is right |
| **Calls** (`applied`) | each reached call has the targets that the objects in its receiver demand, and each target gets its arguments | that the objects themselves are right |
| **Flows** (`flows`) | every object is at each place the statements carry it to. In 26.3, 225,378,386 rows were asked, and all of them were answered | that no object is there which does not belong there |
| **Refused constructors** | where the Java runtime would refuse to make an object, the refusal is right. 35,403 constructors at 39 calls in 26.3 | |
| **Copies** | array copies hold what they must hold | |
| **Filters** | the special rules for tested methods keep only what the class files allow | the rules for Java's image services and for objects read from a stream: 4 rows, not checked |
| **Gson** | no class that Gson could make was kept out | |
| **Left calls** | each call of `getClass()` with types left out is marked as open | |
| **Native methods.** Each native method that could get an object of the game without a rule is harmless by its type, named by no code, in the table of callbacks, or its source was read | no library calls back into the game unseen | that the person who read the source made no mistake |
| **Fields of memory offsets.** Counts the methods whose offsets the run read from the bytecode itself, and for how many of them every field counts | how much wider the graph may be because of them; never red | |
| **Losses** | each method that an older graph had and this one lacks has a known cause | that the older graph was right |
| **Walk back** (`back`) | each object at a place has a way from where it was made, so nothing is there by mistake | |

**The walk back has not been run** on the two full graphs of 1 January 2027, 26.2 and 26.3. It takes hours and a lot of memory. So for these graphs we know that nothing demanded is
missing, as far as the checks go. We do not know that nothing is there too much.

## The accepted graph

For a version whose graph a person has accepted, `solve/versions/<version>/accepted.tsv` holds the checksums of that graph: one for each file of the result, one for all calls, one for each kind
of flow, and the digest of all flows. They are numbers only. The step `accepted` compares a finished run with them, names each part that differs, and is red then.

| It ends with | Meaning |
|---|---|
| code 0 | every part is as accepted |
| code 1, `accepted: differs: <part>` | the run made another graph |
| code 4, `accepted: NOT RUN` | nobody has accepted a graph of this version, or the run was a trial. **Nothing was compared, so this is not green** |

Three files only have to be there, as they differ between two equal results: `graph/key.pending`, `raw2/facts.txt` and `raw2/flows.txt.gz`. The digest stands for the last one.

**To accept another graph,** compare both graphs first and explain every difference. Then put the `accepted.tsv` that the step writes into the folder of the run in place of the old
one, in a commit of its own that says which comparison was accepted and by whom. Never change it together with the code that changed the graph.

## The digest of the flows

The file `raw2/flows.txt.gz` says which flow was made by which rule. Where a call has several targets, the solver puts a helper between them, a *call hub*. Which targets share a hub depends on the
order of the work, and so do the numbers of sets, lists and hubs. So two equal results have different files. The step `digest` makes one SHA-256 that is equal for both:

1. Each number is replaced by a hash of what it stands for.
2. The rows of a kind are counted and their hashes are added up, so their order has no influence.
3. Rows at hubs are not added up. Instead, the step checks that they follow from the call edges, the code and the objects each variable holds, and that none is missing.
4. A hub of a call that a rule added, and that stands in no method body, is opened: each source goes to each target.
5. A flow that lets only some objects through is written without its hub, as source, target and filter: whether it stands alone or at a hub follows the order of the work.
6. Three rules hand on exceptions: `ExceptionAnalysis`, `ClassStartPlaces` and `CloneChecks`. Each hands on all that wait at that moment, and the solver notes them for the rule at work. So for
   these three, a variable counts once, with all exceptions they put there together, but not with which of them it names.
7. Once everything may flow from one variable to another, the solver writes no further flow between them that lets only some types through. If that one came first, both have a row. So a flow of
   some types does not count beside one of all: one that has a row, or one that an ordinary call gives. Only if the code casts the result of the call, the call's own flow lets just that type
   through; then the flow counts with this type and without a name.
8. The solver names a rule or an extension for a flow only if no ordinary call gave the same flow before. So a result that an ordinary call gives too counts without the name.
9. The number of rows of each kind must be the one the file itself gives.

If one of these checks fails, the step ends red.

The lines `digest, not compared` give the rows that steps 6 to 8 leave out or write in another form, as the file has them. Two equal results may differ there.

It shows that two results have the same flows. It does not show that the flows are right, and it does not say where two results differ, only in which kind of row. Five things it cannot tell:

- Which of the three rules of step 6 put an exception. If one of them no longer puts what another one also puts, nothing shows. An exception that is missing, or stands at another variable, does show.
- Whether an extension still gives a flow that an ordinary call gives as well. In 26.2 these are 269,111 arguments and 2,577 results, in 26.3 it is 291,132 and 1,007.
- If two rules or extensions give the same flow, the solver names the one that came first. So two equal results could differ in these names, and the digest with them. No two results have shown this yet, and the file
  does not say where it could happen.
- The file also gives a sum for each kind of row. Only the number of rows is compared with it, not the sum.
- If a target gives its argument back and has no other row for its result, a second missing row at the same call can go unseen.

## Listed, but not checked

The checks name these places and do not judge them. Counts are of 26.2 and 26.3.

| What | 26.2 | 26.3 |
|---|---|---|
| calls from native code: what they hand over | 9,774 | 9,923 |
| calls into methods of the Java runtime that the solver answers by a model of its own | 5,801 | 5,579 |
| places of that model whose receiver was not checked | 253 | 253 |
| objects made once for a context and once for none, where no rule explains it | 495 | 502 |
| calls of annotation objects | 2 | 2 |

## What "green" means

Green means: what the bytecode demands stands in the graph. It leaves open

- what rests on a [premise](premises.md): if the premise is wrong, the check does not see it, as it believes the same thing;
- what the [known limits](known-limits.md) name;
- faults that solver and reader share, as both could misread the same rule of Java.

## Faults found so far

The checks have found faults in the solver and in themselves. Every fault they reported on the two graphs of 1 January 2027 was traced to the checking program, for example:

- It took a variable that is never assigned for `null`.
- It expected every object in every context of a method, where the solver rightly picks one context for each object.

Each repair came with a planted fault that the repaired check must find.

## In the reader you use

Whenever the library opens a graph, it checks again:

- the size and SHA-256 of each file it reads;
- that the file belongs to the same run as the others, and ends where it says it ends;
- that it knows every kind of row. An unknown kind is refused by name. Skipping it would read as "there is no such call".

## Running them yourself

**Planned.** The checks will be a module of this repository. See [Solving a version yourself](../guides/solving.md).
