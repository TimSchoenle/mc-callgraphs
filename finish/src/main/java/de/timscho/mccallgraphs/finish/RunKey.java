package de.timscho.mccallgraphs.finish;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The key of a graph: everything it was made from. It names the jars by their checksums and no run, and the facts name
 * the run and no jar. Only the command ties the one to the other, so the jars it names are asked.
 */
final class RunKey {
    /** A graph without the code of some library is for trials only. */
    private static final Pattern PARTIAL =
            Pattern.compile("options (.*;)?(analysed-libraries:\\[[^\\]].*|only-app:true(;.*)?)");

    private final List<String> rows;

    private RunKey(final List<String> rows) {
        this.rows = rows;
    }

    static RunKey read(final Path file) throws IOException {
        return new RunKey(Files.readAllLines(file, StandardCharsets.UTF_8));
    }

    /** Refuses the key of another run or of a graph that is not whole. */
    void requireOf(final RunCommand command) throws IOException {
        if (!this.values("client").equals(List.of(Sums.of(command.program())))) {
            throw new IOException("the key names another program than the run has read");
        }
        final List<String> libraries = new ArrayList<>();
        for (final RunCommand.Library library : command.libraries()) {
            libraries.add(library.name() + " " + Sums.of(library.jar()));
        }
        libraries.sort(null);
        if (!this.values("lib").equals(libraries)) {
            throw new IOException("the key names other libraries than the run has read");
        }
        if (this.rows.stream().anyMatch(row -> PARTIAL.matcher(row).matches())) {
            throw new IOException("the run left the code of libraries out");
        }
    }

    private List<String> values(final String name) {
        return this.rows.stream()
                .filter(row -> row.startsWith(name + " "))
                .map(row -> row.substring(name.length() + 1))
                .sorted()
                .toList();
    }
}
