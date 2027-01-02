package de.timscho.mccallgraphs.solve;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;
import org.jspecify.annotations.Nullable;
import pascal.taie.analysis.pta.core.heap.MergedArrayClasses;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.plugin.reflection.MergedArrayMembers;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ArrayType;

/**
 * {@code merged-arrays.txt.gz}, the array types each object of the option {@code reflective-array-merge} stands for; beside the facts of either
 * format, in the directory of {@code -Dtai.merged}. Rows: {@code L <list> <number of types>}, below it one type a row, with a leading blank, sorted; a list
 * that several objects share stands once. Then {@code A <list> <object text>}, sorted, the text as in the second column of {@code objects.txt.gz}. The first
 * line is {@code # merged 1}, the last {@code # end <lists> <objects>}. With the option off the file says so: {@code off} is its only row.
 * With the option {@code reflective-array-merge-classes} the first line is {@code # merged 2}; rows {@code C <list> <object text>} behind the others give the array types whose classes a class object stands for, and the last line
 * has their number as a third one.
 */
public final class RawMergedArrays implements Plugin {
    static final String DIRECTORY = "tai.merged";

    private @Nullable Solver solver;

    /** Created by the analysis by name. */
    public RawMergedArrays() {}

    @Override
    public void setSolver(final Solver solver) {
        this.solver = solver;
        if (System.getProperty(DIRECTORY) == null) {
            throw new IllegalStateException("REFUSED: -D" + DIRECTORY + " names no directory");
        }
    }

    @Override
    public void onFinish() {
        final Solver current = CallGraphDump.require(this.solver);
        final var result = current.getResult();
        final @Nullable Map<Obj, Set<ArrayType>> members =
                result.hasResult(MergedArrayMembers.KEY) ? result.getResult(MergedArrayMembers.KEY) : null;
        if (members == null && current.getOptions().getInt("reflective-array-merge") >= 0) {
            throw new IllegalStateException(
                    "reflective-array-merge is on, but its members are not in the result: this plugin must stand behind the reflection analysis");
        }
        final ObjectMethodsSites records = result.getResult(ObjectMethodsSites.KEY, new ObjectMethodsSites());
        final ContextText.Sites sites = new ContextText.Sites() {
            @Override
            public String of(final Invoke site) {
                return RawFacts2.siteText(site, records);
            }

            @Override
            public String at(final java.util.Optional<JMethod> container, final Stmt statement) {
                return RawFacts2.place(container.orElse(null), statement);
            }
        };
        try {
            final @Nullable Map<Obj, Set<ArrayType>> classes =
                    result.hasResult(MergedArrayClasses.KEY) ? result.getResult(MergedArrayClasses.KEY) : null;
            if (classes == null && current.getOptions().getBoolean(MergedArrayClasses.OPTION)) {
                throw new IllegalStateException(
                        MergedArrayClasses.OPTION + " is on, but its members are not in the result");
            }
            write(Path.of(System.getProperty(DIRECTORY)), members, classes, sites);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** By the text of each object the names of its types, sorted. */
    private static Map<String, List<String>> named(
            final @Nullable Map<Obj, Set<ArrayType>> members, final ContextText.Sites sites) {
        final Map<String, List<String>> objects = new TreeMap<>(CallGraphText.BYTE_ORDER);
        if (members != null) {
            members.forEach((merged, of) -> {
                final List<String> types =
                        new ArrayList<>(of.stream().map(ArrayType::getName).toList());
                types.sort(CallGraphText.BYTE_ORDER);
                if (types.isEmpty() || objects.put(ContextText.object(merged, sites), types) != null) {
                    throw new IllegalStateException("a merged array without members, or two of one text: " + merged);
                }
            });
        }
        return objects;
    }

    private static void write(
            final Path directory,
            final @Nullable Map<Obj, Set<ArrayType>> members,
            final @Nullable Map<Obj, Set<ArrayType>> ofClasses,
            final ContextText.Sites sites)
            throws IOException {
        final Map<String, List<String>> objects = named(members, sites);
        final Map<String, List<String>> classes = named(ofClasses, sites);
        final Map<List<String>, Integer> lists = new LinkedHashMap<>();
        objects.values().forEach(types -> lists.putIfAbsent(types, lists.size()));
        classes.values().forEach(types -> lists.putIfAbsent(types, lists.size()));
        Files.createDirectories(directory);
        try (PrintStream out = new PrintStream(
                new GZIPOutputStream(
                        new BufferedOutputStream(Files.newOutputStream(directory.resolve("merged-arrays.txt.gz")))),
                false,
                StandardCharsets.UTF_8)) {
            out.print((ofClasses == null ? "# merged 1\n" : "# merged 2\n") + (members == null ? "off\n" : ""));
            lists.forEach((types, number) -> {
                out.print("L " + number + " " + types.size() + "\n");
                types.forEach(type -> out.print(" " + type + "\n"));
            });
            objects.forEach((text, types) -> out.print("A " + lists.get(types) + " " + text + "\n"));
            classes.forEach((text, types) -> out.print("C " + lists.get(types) + " " + text + "\n"));
            out.print("# end " + lists.size() + " " + objects.size() + (ofClasses == null ? "" : " " + classes.size())
                    + "\n");
            if (out.checkError()) {
                throw new IOException("cannot write the merged arrays");
            }
        }
        RunLog.line("MERGED lists " + lists.size() + " objects " + objects.size() + " classes " + classes.size());
    }
}
