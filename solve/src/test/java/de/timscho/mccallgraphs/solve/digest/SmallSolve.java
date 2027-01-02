package de.timscho.mccallgraphs.solve.digest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * The raw files of a solve small enough to write by hand. Method 0 calls {@code run} on an object of B, C or E, and a
 * plug-in adds a call of B and C to it that stands in no body.
 */
public final class SmallSolve {

    private static final String METHODS = """
            a/A#call(La/I;La/O;)V\treached\t9
            a/B#run(La/O;)La/O;\treached\t2
            a/C#run(La/O;)La/O;\treached\t2
            a/D#other(La/O;)La/O;\treached\t2
            a/E#run(La/O;)La/O;\treached\t2
            """;

    private static final String CODE = """
            M a/A#call(La/I;La/O;)V s- this=-1 params=[0,1] returns=[] numbers=[]
            I 3@4 10 2 0 [1] a.I#run (La/O;)La/O; interface
            K 4@9 11 8 2 a.O
            M a/B#run(La/O;)La/O; -- this=2 params=[0] returns=[1] numbers=[]
            M a/C#run(La/O;)La/O; -- this=2 params=[0] returns=[1] numbers=[]
            """;

    private static final String MORE_CODE = """
            M a/D#other(La/O;)La/O; -- this=2 params=[0] returns=[1] numbers=[]
            M a/E#run(La/O;)La/O; -- this=2 params=[0] returns=[1] numbers=[]
            """;

    /** Rows that stand in both orders of the work, with the numbers of sets, lists and relays left open. */
    private static final String AT_NO_HUB = """
            relay %3$s p.Keeper(v:0:6:0) %1$s
            list 0 %4$s
            of flow PLUGIN p.Plug ARRAY_LOAD * v:0:5:0 -
            of flow PLUGIN p.Plug OTHER * a:9 other:p.Filter:%2$s
            uses a:7 0
            flow PLUGIN p.Plug PARAMETER_PASSING v:0:1:0 v:3:0:0 -
            flow PLUGIN p.Plug ARRAY_LOAD v:0:8:0 v:0:9:0 -
            flow PLUGIN p.Plug INSTANCE_LOAD x:%3$s v:0:3:0 -
            flow PLUGIN p.Plug RETURN v:3:1:0 v:0:4:0 type:a.O
            put CLONE - a:8 %2$s
            filter v:0:1:0 v:0:5:0 type:a.O
            fields a.O#f v:0:1:0
            """;

    private SmallSolve() {}

    /** One hub for all three targets of the call, one for the added call. */
    public static List<String> rows() {
        return joined("""
                set 0 [1,2]
                set 1 [3]
                nodes 0 1:0,2:0,4:0
                nodes 1 1:0,2:0
                relay 0 CallHubRelay(0[3@4]{0};0) 0
                relay 1 CallHubRelay(0[3@4]{0};-1) 1
                relay 2 CallHubRelay(0[added_call]{1};0) 0
                flow HUB_RELAY - PARAMETER_PASSING v:0:1:0 x:0 other:p.Filter:1
                flow HUB_RELAY - PARAMETER_PASSING x:0 v:1:0:0 -
                flow HUB_RELAY - PARAMETER_PASSING x:0 v:2:0:0 -
                flow HUB_RELAY - PARAMETER_PASSING x:0 v:4:0:0 -
                flow HUB_RELAY - RETURN v:1:1:0 x:1 -
                flow HUB_RELAY - RETURN v:2:1:0 x:1 -
                flow HUB_RELAY - RETURN v:4:1:0 x:1 -
                flow HUB_RELAY - RETURN x:1 v:0:2:0 type:a.O
                flow PLUGIN p.Plug RETURN v:4:1:0 v:0:2:0 type:a.O
                flow PLUGIN p.Plug RETURN v:2:1:0 v:0:2:0 type:java.lang.Object
                flow PASSED_ARGUMENT - RETURN v:1:1:0 v:0:2:0 -
                flow HUB_RELAY - PARAMETER_PASSING v:0:7:0 x:2 -
                flow HUB_RELAY - PARAMETER_PASSING x:2 v:1:0:0 type:a.O
                flow HUB_RELAY - PARAMETER_PASSING x:2 v:2:0:0 -
                put PLUGIN pascal.taie.analysis.pta.plugin.exception.ClassStartPlaces a:7 1
                put PLUGIN pascal.taie.analysis.pta.core.solver.CloneChecks a:6 0
                """, beside(AT_NO_HUB.formatted(0, 1, 3, 3)));
    }

    /**
     * The same result in another order: other numbers, E met alone and so at no hub, no hub for the added call, no flow of
     * some types where one of all came first, and the
     * exceptions of a variable went out while other plug-ins were at work, once divided between two. The call came before the plug-in and the rule that give
     * the same results, so the solver kept no row of them.
     */
    static List<String> rowsOfAnotherOrder() {
        final List<String> others =
                new ArrayList<>(AT_NO_HUB.formatted(5, 4, 7, 2).lines().toList());
        // Within a list, and after the rows that say what a number stands for, any order is good.
        final String one = others.remove(2);
        others.add(3, one);
        final String last = others.removeLast();
        others.add(5, last);
        return joined("""
                set 4 [3]
                set 6 [1,2]
                set 8 [2]
                nodes 9 1:0,2:0
                set 5 [1,2]
                relay 6 CallHubRelay(0[3@4]{9};-1) 4
                relay 2 CallHubRelay(0[3@4]{9};0) 5
                flow HUB_RELAY - RETURN x:6 v:0:2:0 type:a.O
                filter v:4:1:0 v:0:2:0 type:a.O
                flow HUB_RELAY - RETURN v:2:1:0 x:6 -
                flow HUB_RELAY - RETURN v:1:1:0 x:6 -
                flow HUB_RELAY - PARAMETER_PASSING x:2 v:2:0:0 -
                flow HUB_RELAY - PARAMETER_PASSING x:2 v:1:0:0 -
                flow HUB_RELAY - PARAMETER_PASSING v:0:1:0 x:2 other:p.Filter:4
                filter v:0:1:0 v:4:0:0 other:p.Filter:4
                flow ADDED_STATEMENT p.Plug PARAMETER_PASSING v:0:7:0 v:2:0:0 -
                flow ADDED_STATEMENT p.Plug PARAMETER_PASSING v:0:7:0 v:1:0:0 type:a.O
                put PLUGIN pascal.taie.analysis.pta.plugin.exception.ExceptionAnalysis a:7 4
                put PLUGIN pascal.taie.analysis.pta.plugin.exception.ExceptionAnalysis a:6 8
                put PLUGIN pascal.taie.analysis.pta.core.solver.CloneChecks a:6 6
                """, String.join("\n", others));
    }

    /** With the flows that let only some types through and came before one between the same variables that lets all through. */
    private static String beside(final String rows) {
        return rows.replace("of flow PLUGIN p.Plug ARRAY_LOAD * v:0:5:0 -", """
                        of flow PLUGIN p.Plug ARRAY_LOAD * v:0:5:0 -
                        of flow PLUGIN p.Plug ARRAY_LOAD * v:0:5:0 type:a.O""")
                .replace("flow PLUGIN p.Plug ARRAY_LOAD v:0:8:0 v:0:9:0 -", """
                        flow PLUGIN p.Plug PARAMETER_PASSING v:0:1:0 v:2:0:0 type:a.O
                        flow PLUGIN p.Other ARRAY_LOAD v:0:8:0 v:0:9:0 type:a.O
                        flow PLUGIN p.Plug ARRAY_LOAD v:0:8:0 v:0:9:0 -""");
    }

    private static List<String> joined(final String first, final String second) {
        return List.of((first.strip() + "\n" + second.strip()).split("\n", -1));
    }

    /** The rows with a right number for each kind and for all, as a solver that made them would write it. */
    public static List<String> whole(final List<String> rows) {
        final Map<String, Integer> counts = new LinkedHashMap<>();
        for (final String row : rows) {
            final String[] cells = row.split(" ", -1);
            final String kind = switch (cells[0]) {
                case "flow" -> String.join(" ", cells[0], cells[1], cells[2], cells[3]);
                case "put" -> String.join(" ", cells[0], cells[1], cells[2], "-");
                default -> cells[0] + " - - -";
            };
            counts.merge(kind, 1, Integer::sum);
        }
        final List<String> whole = new ArrayList<>(List.of("# raw 3 flows 00"));
        whole.addAll(rows);
        counts.forEach((kind, count) -> whole.add("sum " + kind + " " + count + " 0"));
        whole.add("# end " + (whole.size() - 1));
        return whole;
    }

    /** Writes all files of the solve; the rows of the flows are written as they are. */
    public static void write(final Path folder, final List<String> flows) throws IOException {
        text(folder.resolve("flows.txt.gz"), String.join("\n", flows) + "\n");
        text(folder.resolve("methods.txt.gz"), "# raw 3 methods 00\n" + METHODS);
        text(folder.resolve("code.txt.gz"), "# raw 3 code 00\n" + CODE + "# end 3 1 next\n");
        text(folder.resolve("code-2.txt.gz"), "# raw 3 code-2 00\n" + MORE_CODE + "# end 2 0 last\n");
        new Packed("calls")
                .numbers(0, 0)
                .numbers(1)
                .text("interface")
                // Method 0 in context 0 has two calls: statement 3, and the one that stands in no body.
                .numbers(1, 0, 1, 0, 2)
                .numbers(4, 0)
                .numbers(3, 1, 0, 0, 1, 0, 0, 2, 0, 0)
                .numbers(0)
                .text("added call")
                .numbers(1)
                .numbers(2, 1, 0, 0, 1, 0, 0)
                .write(folder);
        final Packed variables = new Packed("variables").numbers(4);
        variables.text("a/A#call(La/I;La/O;)V").numbers(2, 2, 1, 0, 0, 8, 1, 0, 0);
        for (final String name : List.of("a/B#run(La/O;)La/O;", "a/C#run(La/O;)La/O;", "a/E#run(La/O;)La/O;")) {
            variables.text(name).numbers(1, 2, 1, 0, 1);
        }
        variables.write(folder);
        new Packed("sets").numbers(2, 1, 1).numbers(1, 3).write(folder);
    }

    /** Puts the code into one part, as the solver does while it is small. */
    static void joinCode(final Path folder) throws IOException {
        text(folder.resolve("code.txt.gz"), "# raw 3 code 00\n" + CODE + MORE_CODE + "# end 5 1 last\n");
        Files.delete(folder.resolve("code-2.txt.gz"));
    }

    private static void text(final Path file, final String text) throws IOException {
        pack(file, text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void pack(final Path file, final byte[] bytes) throws IOException {
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(bytes);
        }
    }

    /** A file of numbers below 128, each of which needs one byte. */
    private static final class Packed {

        private final String name;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        private Packed(final String name) {
            this.name = name;
            this.bytes.writeBytes(("# raw 3 " + name + " 00\n").getBytes(StandardCharsets.ISO_8859_1));
        }

        private Packed numbers(final int... numbers) {
            for (final int number : numbers) {
                this.bytes.write(number);
            }
            return this;
        }

        private Packed text(final String text) {
            this.bytes.write(text.length());
            this.bytes.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
            return this;
        }

        private void write(final Path folder) throws IOException {
            this.bytes.writeBytes("# end 1\n".getBytes(StandardCharsets.ISO_8859_1));
            pack(folder.resolve(this.name + ".bin.gz"), this.bytes.toByteArray());
        }
    }
}
