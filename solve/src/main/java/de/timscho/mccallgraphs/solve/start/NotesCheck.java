package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import pascal.taie.analysis.pta.plugin.util.LibraryData;

/**
 * Compares every checksum in the library notes with the files a run reads.
 *
 * <p>An option that rests on a note switches itself off for the whole run when the checksum does not fit, and the graph
 * gets wider without anybody noticing. So each misfit is a fault before the start: another checksum, a class without a
 * line, a missing file, a missing acceptance, a kind of note this check does not know, and a note the solver would refuse.
 * A library may also have a table of what its reading rests on: that no class of the program extends or names a certain
 * class.
 */
final class NotesCheck {

    /** The notes a library must have beside the one about the whole jar, by the name of its jar without the version. */
    private static final Map<String, Set<String>> KINDS = Map.of(
            "gson", Set.of("gson.pins"),
            "guava", Set.of("guava-reflect.pins", "relay-holders.pins"),
            "jna", Set.of("relay-holders.pins"),
            "jopt-simple", Set.of("relay-holders.pins"),
            "icu4j", Set.of("relay-urlhandler.pins"));

    /** The options that rest on a kind of note; each must be accepted in every file of that kind. */
    private static final Map<String, Set<String>> OPTIONS = Map.of(
            LibraryNotes.WHOLE,
            Set.of("reflection-client-jars"),
            "gson.pins",
            Set.of(
                    "gson-read-closure",
                    "gson-bound-fields-instance-only",
                    "gson-read-targets-kept",
                    "gson-reflect-guards",
                    "gson-reflect-guards-2",
                    "gson-write-accessor-record"),
            "guava-reflect.pins",
            Set.of("guava-invokable-no-reflective"),
            "relay-holders.pins",
            Set.of("premise-relay-holders-own-new"),
            "relay-urlhandler.pins",
            Set.of("reflection-relay-urlhandler"));

    /** The kinds that speak for whole packages: a class of these packages without a line is unknown to them. */
    private static final Set<String> WHOLE_PACKAGES = Set.of("gson.pins", "guava-reflect.pins");

    /** The folder of the notes about Java. */
    private static final String JAVA = "jdk";

    /** The notes on single members; the solver reads them and no checksum stands in them. */
    private static final String MEMBERS = "mixer-audited";

    /**
     * What the reading of a library rests on. In a table of its own and not in the note, as the solver reads the notes and ends
     * the run at a line it does not know.
     */
    static final String GROUNDS = "grounds.tsv";

    private static final Set<String> WITHOUT_ACCEPTANCE = Set.of(MEMBERS, GROUNDS, OpenNatives.READ);

    private static final String NOBODY_EXTENDS = "nobody extends";
    private static final String NOBODY_NAMES = "nobody names";
    private static final Pattern CLASS_NAME = Pattern.compile("[\\w$]+(?:/[\\w$]+)*");

    private static final Pattern CHECKSUM = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern VERSION = Pattern.compile("-\\d.*");

    private final List<Fault> faults = new ArrayList<>();
    private int right;

    private NotesCheck() {}

    /**
     * Compares.
     *
     * @param notes the folder of the notes
     * @param libraries the libraries of the run
     * @param modules the file with the classes of the Java runtime
     * @param program the program of the game
     * @return the number of checksums that are right
     * @throws RefusedException if anything does not fit
     */
    static int check(final Path notes, final List<LibraryNotes.Seen> libraries, final Path modules, final Path program)
            throws IOException, RefusedException {
        final NotesCheck check = new NotesCheck();
        check.kinds(notes);
        for (final LibraryNotes.Seen seen : libraries) {
            if (!seen.classes().isEmpty()) {
                check.library(notes.resolve(seen.library().file()), seen);
            }
        }
        check.grounds(notes, libraries, program);
        check.runtime(notes.resolve(JAVA).resolve(LibraryNotes.WHOLE), Digests.of(modules));
        if (!check.faults.isEmpty()) {
            throw new RefusedException(check.faults);
        }
        return check.right;
    }

    /** Every file of a library and of Java must be of a kind this check knows. The lists of a run lie beside them. */
    private void kinds(final Path notes) throws IOException {
        try (Stream<Path> walk = Files.walk(notes)) {
            for (final Path file : walk.filter(Files::isRegularFile).toList()) {
                final Path folder = file.getParent();
                final String place = folder == null ? "" : String.valueOf(folder.getFileName());
                final String kind = String.valueOf(file.getFileName());
                final boolean isList = !place.endsWith(".jar") && !place.equals(JAVA) && kind.endsWith(".txt");
                if (!isList && !WITHOUT_ACCEPTANCE.contains(kind)) {
                    this.note(file, stem(place), kind);
                }
            }
        }
    }

    private void note(final Path file, final String library, final String kind) {
        if (!kind.equals(LibraryNotes.WHOLE)
                && !KINDS.getOrDefault(library, Set.of()).contains(kind)) {
            this.fault(Fault.Kind.NOTE_UNKNOWN, library + ": a kind of note this check does not know: " + kind);
            return;
        }
        for (final String option : this.accepted(file)) {
            if (!OPTIONS.getOrDefault(kind, Set.of()).contains(option)) {
                this.fault(
                        Fault.Kind.NOTE_UNKNOWN,
                        library + " " + kind + ": accepted for " + option + ", which is unknown here");
            }
        }
    }

    /** What the notes of this run's libraries say about the program must be true of it. */
    private void grounds(final Path notes, final List<LibraryNotes.Seen> libraries, final Path program)
            throws IOException {
        final Set<String> unextended = new TreeSet<>();
        final Set<String> unnamed = new TreeSet<>();
        for (final LibraryNotes.Seen seen : libraries) {
            final Path file = notes.resolve(seen.library().file()).resolve(GROUNDS);
            if (!Files.isRegularFile(file)) {
                continue;
            }
            for (final String line : Table.lines(file)) {
                final List<String> row = List.of(line.split("\t", -1));
                final String name = row.getLast();
                if (row.size() != 2 || !CLASS_NAME.matcher(name).matches()) {
                    this.unreadable(seen, line);
                    continue;
                }
                switch (row.getFirst()) {
                    case NOBODY_EXTENDS -> unextended.add(name);
                    case NOBODY_NAMES -> unnamed.add(name);
                    default -> this.unreadable(seen, line);
                }
            }
        }
        if (unextended.isEmpty() && unnamed.isEmpty()) {
            return;
        }
        for (final ClassModel type : ProgramClasses.of(program)) {
            this.grounds(type, unextended, unnamed);
        }
    }

    private void grounds(final ClassModel type, final Set<String> unextended, final Set<String> unnamed) {
        final String name = type.thisClass().asInternalName();
        type.superclass()
                .map(ClassEntry::asInternalName)
                .filter(unextended::contains)
                .ifPresent(above -> this.fault(Fault.Kind.NOTE_GROUND, name + " extends " + above));
        for (final PoolEntry entry : type.constantPool()) {
            if (entry instanceof final Utf8Entry text) {
                unnamed.stream()
                        .filter(text.stringValue()::contains)
                        .forEach(one -> this.fault(Fault.Kind.NOTE_GROUND, name + " names " + one));
            }
        }
    }

    private void unreadable(final LibraryNotes.Seen seen, final String line) {
        this.fault(
                Fault.Kind.NOTE_UNKNOWN,
                seen.library().file() + " " + GROUNDS + ": a ground this check does not know: " + line);
    }

    private void library(final Path folder, final LibraryNotes.Seen seen) throws IOException {
        final String file = seen.library().file();
        this.compare(folder.resolve(LibraryNotes.WHOLE), file, Map.of("", seen.checksum()));
        for (final String kind : KINDS.getOrDefault(stem(file), Set.of())) {
            this.compare(folder.resolve(kind), file, seen.classes());
        }
    }

    private void compare(final Path file, final String library, final Map<String, String> held) throws IOException {
        final String kind = String.valueOf(file.getFileName());
        final String what = library + " " + kind + ": ";
        if (!Files.isRegularFile(file)) {
            this.fault(Fault.Kind.NOTE_MISSING, what + "no such file");
            return;
        }
        this.acceptances(file, kind, what);
        final Map<String, String> noted = new HashMap<>();
        for (final String line : Table.lines(file)) {
            final int space = line.indexOf(' ');
            noted.put(
                    space < 0 ? "" : line.substring(0, space).replace('.', '/'),
                    line.substring(space + 1).strip());
        }
        if (noted.isEmpty()) {
            this.fault(Fault.Kind.NOTE_MISSING, what + "no checksum in it");
        }
        final Set<String> packages = new TreeSet<>();
        for (final Map.Entry<String, String> one : noted.entrySet()) {
            packages.add(packageOf(one.getKey()));
            if (one.getValue().equals(held.get(one.getKey()))) {
                this.right++;
            } else {
                this.fault(
                        Fault.Kind.NOTE_CHECKSUM,
                        what + one.getKey() + " noted " + one.getValue() + ", read " + held.get(one.getKey()));
            }
        }
        if (WHOLE_PACKAGES.contains(kind)) {
            held.keySet().stream()
                    .filter(name -> !noted.containsKey(name) && packages.contains(packageOf(name)))
                    .forEach(name -> this.fault(Fault.Kind.NOTE_MISSING, what + "no line for " + name));
        }
    }

    /** The runtime's file may hold the checksums of several runtimes; the one that is read must be among them. */
    private void runtime(final Path file, final String held) throws IOException {
        final String what = "the Java runtime: ";
        if (!Files.isRegularFile(file)) {
            this.fault(Fault.Kind.NOTE_MISSING, what + "no such file");
            return;
        }
        this.acceptances(file, LibraryNotes.WHOLE, what);
        final List<String> noted = Table.lines(file).stream().map(String::strip).toList();
        noted.stream()
                .filter(one -> !CHECKSUM.matcher(one).matches())
                .forEach(one -> this.fault(Fault.Kind.NOTE_UNKNOWN, what + "no checksum: " + one));
        if (noted.contains(held)) {
            this.right++;
        } else {
            this.fault(Fault.Kind.NOTE_CHECKSUM, what + "noted " + noted + ", read " + held);
        }
    }

    private void acceptances(final Path file, final String kind, final String what) throws IOException {
        final Set<String> missing = new TreeSet<>(OPTIONS.getOrDefault(kind, Set.of()));
        missing.removeAll(this.accepted(file));
        missing.forEach(option -> this.fault(Fault.Kind.NOTE_ACCEPTANCE, what + "not accepted for " + option));
    }

    private void fault(final Fault.Kind kind, final String text) {
        this.faults.add(new Fault(kind, text));
    }

    /** The options a note is accepted for, read by the solver's own code: what ends a run there is a fault here. */
    private Set<String> accepted(final Path file) {
        try {
            return LibraryData.accepted(file).keySet();
        } catch (final IllegalStateException e) {
            this.fault(Fault.Kind.NOTE_UNKNOWN, "the solver refuses a note: " + e.getMessage());
            return Set.of();
        }
    }

    private static String stem(final String jar) {
        return VERSION.matcher(jar).replaceFirst("");
    }

    private static String packageOf(final String name) {
        return name.substring(0, Math.max(0, name.lastIndexOf('/')));
    }
}
