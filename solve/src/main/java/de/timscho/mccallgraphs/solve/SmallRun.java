package de.timscho.mccallgraphs.solve;

import java.nio.file.Path;
import java.util.List;

/** Solves the small program with the raw facts: {@code SmallRun <out> <work> <jar> <options>}. */
public final class SmallRun {
    private SmallRun() {}

    public static void main(final String[] arguments) throws Exception {
        CallGraphRun.analyse(
                Path.of(arguments[0]),
                Path.of(arguments[1]),
                Path.of(arguments[2]),
                List.of(),
                "small.Main",
                List.of(),
                List.of(),
                List.of("small/"),
                arguments[3],
                List.of("client small", "format 6"));
    }
}
