package de.timscho.mccallgraphs.solve;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Shows that two builds of this module, or of the analysis, differ in nothing but names.
 *
 * <p>The names stand in a fixed list: what was called how before, and how it is called now. The old names are replaced in
 * the old files; what then still differs from the new files is a fault. So a changed value of an option, a changed row
 * of a table or a changed instruction never passes as another name.
 *
 * <p>It is one half of the proof for a row of {@link EqualKeyLines}. The other half is a small solve with both builds
 * that gives the same raw facts byte for byte.
 */
final class RenameProof {

    private static final int UTF8 = 1;
    private static final int CONSTANTS_AT = 8;

    /** The column of the reason in each table read by hand, which no run reads; the others must be equal. */
    private static final Map<String, Integer> REASONS = Map.of("foreign-uses.tsv", 4, "unsafe-offset-uses.tsv", 3);

    private final Map<String, String> names;
    private final Map<String, String> premises;
    private final Map<String, String> changedClasses;
    private final Map<String, String> goneClasses;
    private final NavigableSet<String> faults = new TreeSet<>();

    /**
     * The list of names. Columns, separated by a tab: {@code name}, the old text, the new text, replaced in class files
     * and options; {@code premise}, an old text after an accepted option of a library note, the new one; {@code class},
     * the new path of a class file that is new or differs in more than names, the reason; {@code gone}, the path a class
     * file that was left out would have, the reason.
     */
    RenameProof(final List<String> lines) {
        this.names = new LinkedHashMap<>();
        this.premises = new LinkedHashMap<>();
        this.changedClasses = new LinkedHashMap<>();
        this.goneClasses = new LinkedHashMap<>();
        for (final String line : lines) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            final String[] cells = line.split("\t", -1);
            if (cells.length != 3 || cells[1].isEmpty() || cells[2].isEmpty()) {
                throw new IllegalArgumentException("not a complete row: " + line);
            }
            final Map<String, String> into = switch (cells[0]) {
                case "name" -> this.names;
                case "premise" -> this.premises;
                case "class" -> this.changedClasses;
                case "gone" -> this.goneClasses;
                default -> throw new IllegalArgumentException("an unknown kind of row: " + line);
            };
            if (into.put(cells[1], cells[2]) != null) {
                throw new IllegalArgumentException("two rows for one old text: " + line);
            }
        }
    }

    /**
     * Compares and prints every fault; ends with 1 if there is one.
     *
     * @param arguments the list of names; then {@code options <old file> <new file>}, {@code notes <old folder> <new
     *     folder>} or {@code jar <old jar> <new jar>}
     */
    public static void main(final String[] arguments) throws IOException {
        final RenameProof proof = new RenameProof(Files.readAllLines(Path.of(arguments[0]), StandardCharsets.UTF_8));
        final Path old = Path.of(arguments[2]);
        final Path now = Path.of(arguments[3]);
        final int compared = switch (arguments[1]) {
            case "options" ->
                proof.options(
                        Files.readString(old).strip(), Files.readString(now).strip());
            case "notes" -> proof.notes(files(old), files(now));
            case "jar" -> proof.jar(entries(old), entries(now));
            default -> throw new IllegalArgumentException("nothing to compare: " + arguments[1]);
        };
        proof.faults().forEach(fault -> System.out.println("DIFFERS " + fault));
        System.out.println(
                arguments[1] + ": " + compared + " compared, " + proof.faults().size() + " faults");
        System.exit(compared > 0 && proof.faults().isEmpty() ? 0 : 1);
    }

    /** What is not equal, so far. */
    NavigableSet<String> faults() {
        return this.faults;
    }

    /** Compares two canonical option lines pair by pair; the order is compared too. */
    int options(final String old, final String now) {
        final String[] before = old.split(";", -1);
        final String[] after = now.split(";", -1);
        if (before.length != after.length) {
            this.faults.add("options: " + before.length + " before, " + after.length + " now");
        }
        for (int index = 0; index < Math.min(before.length, after.length); index++) {
            if (!this.renamed(before[index]).equals(after[index])) {
                this.faults.add("options: " + before[index] + " became " + after[index]);
            }
        }
        return after.length;
    }

    /** Compares library notes by their path: only comments, reasons and the texts of premises may differ. */
    int notes(final Map<String, byte[]> old, final Map<String, byte[]> now) {
        this.samePaths(old.keySet(), now.keySet());
        for (final Map.Entry<String, byte[]> note : now.entrySet()) {
            final byte[] before = old.get(note.getKey());
            if (before != null) {
                this.sameLines(note.getKey(), this.noteLines(before, true), this.noteLines(note.getValue(), false));
            }
        }
        return now.size();
    }

    private List<String> noteLines(final byte[] note, final boolean old) {
        final List<String> lines = new ArrayList<>();
        for (final String line : lines(note)) {
            if (line.startsWith("#! accepted ")) {
                final String[] words = line.split(" ", 4);
                final String text = words.length < 4 ? "" : words[3];
                lines.add("accepted " + words[2] + " " + (old ? this.premises.getOrDefault(text, text) : text));
            } else if (line.startsWith("#!")) {
                lines.add(line);
            } else if (!line.startsWith("#")) {
                // A call read by hand is followed by the reason it was accepted for.
                lines.add(line.split("\t", 2)[0]);
            }
        }
        return lines;
    }

    /** Compares two jars of class files and resources. */
    int jar(final Map<String, byte[]> old, final Map<String, byte[]> now) throws IOException {
        final NavigableMap<String, byte[]> before = new TreeMap<>();
        old.forEach((path, content) -> before.put(this.renamed(path), content));
        final NavigableSet<String> expected = new TreeSet<>(before.keySet());
        final NavigableSet<String> found = new TreeSet<>(now.keySet());
        for (final String path : this.goneClasses.keySet()) {
            if (!expected.remove(path)) {
                this.faults.add("no old class for the row gone " + path);
            }
        }
        expected.removeAll(this.changedClasses.keySet());
        found.removeAll(this.changedClasses.keySet());
        this.samePaths(expected, found);
        for (final String path : found) {
            final byte[] was = before.get(path);
            if (was == null) {
                continue;
            }
            final byte[] is = Objects.requireNonNull(now.get(path));
            final String file = path.substring(path.lastIndexOf('/') + 1);
            final Integer reason = REASONS.get(file);
            if (path.endsWith(".class")) {
                if (!Arrays.equals(
                        PluginFiles.canonical(path, this.renamedConstants(was)), PluginFiles.canonical(path, is))) {
                    this.faults.add("class " + path);
                }
            } else if (reason != null) {
                this.sameLines(file, tableRows(was, reason), tableRows(is, reason));
            } else if (!Arrays.equals(was, is)) {
                this.faults.add("resource " + path);
            }
        }
        return now.size();
    }

    private static List<String> tableRows(final byte[] table, final int reason) {
        final List<String> rows = new ArrayList<>();
        for (final String line : lines(table)) {
            if (!line.startsWith("#") && !line.isBlank()) {
                final String[] cells = line.split("\t", -1);
                if (cells.length > reason) {
                    cells[reason] = cells[reason].isBlank() ? "no reason" : "a reason";
                }
                rows.add(String.join("\t", cells));
            }
        }
        return rows;
    }

    private void samePaths(final Iterable<String> old, final Iterable<String> now) {
        final NavigableSet<String> gone = new TreeSet<>();
        final NavigableSet<String> come = new TreeSet<>();
        old.forEach(gone::add);
        now.forEach(path -> {
            if (!gone.remove(path)) {
                come.add(path);
            }
        });
        gone.forEach(path -> this.faults.add("gone " + path));
        come.forEach(path -> this.faults.add("new " + path));
    }

    private void sameLines(final String file, final List<String> old, final List<String> now) {
        if (old.size() != now.size()) {
            this.faults.add(file + ": " + old.size() + " rows before, " + now.size() + " now");
        }
        for (int index = 0; index < Math.min(old.size(), now.size()); index++) {
            if (!old.get(index).equals(now.get(index))) {
                this.faults.add(file + ": " + old.get(index) + " became " + now.get(index));
            }
        }
    }

    private String renamed(final String text) {
        String renamed = text;
        for (final Map.Entry<String, String> name : this.names.entrySet()) {
            renamed = renamed.replace(name.getKey(), name.getValue());
        }
        return renamed;
    }

    /** A class file with the names replaced in its text constants: class names, descriptors and string literals. */
    byte[] renamedConstants(final byte[] classFile) throws IOException {
        final DataInputStream in = new DataInputStream(new ByteArrayInputStream(classFile));
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream(classFile.length);
        final DataOutputStream out = new DataOutputStream(bytes);
        out.write(in.readNBytes(CONSTANTS_AT));
        final int count = in.readUnsignedShort();
        out.writeShort(count);
        int index = 1;
        while (index < count) {
            final int tag = in.readUnsignedByte();
            out.writeByte(tag);
            // A long and a double take two places of the pool.
            index += tag == 5 || tag == 6 ? 2 : 1;
            if (tag == UTF8) {
                out.writeUTF(this.renamed(in.readUTF()));
                continue;
            }
            out.write(in.readNBytes(
                    switch (tag) {
                        case 7, 8, 16, 19, 20 -> 2;
                        case 15 -> 3;
                        case 3, 4, 9, 10, 11, 12, 17, 18 -> 4;
                        case 5, 6 -> 8;
                        default -> throw new IOException("an unknown constant " + tag);
                    }));
        }
        in.transferTo(out);
        return bytes.toByteArray();
    }

    private static List<String> lines(final byte[] text) {
        return new String(text, StandardCharsets.UTF_8).lines().toList();
    }

    private static Map<String, byte[]> files(final Path folder) throws IOException {
        final Map<String, byte[]> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(folder)) {
            for (final Path file : walk.filter(Files::isRegularFile).toList()) {
                files.put(folder.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
        return files;
    }

    private static Map<String, byte[]> entries(final Path jar) throws IOException {
        final Map<String, byte[]> entries = new TreeMap<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(jar))) {
            for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                if (!entry.isDirectory() && !entry.getName().startsWith("META-INF/MANIFEST")) {
                    entries.put(entry.getName(), in.readAllBytes());
                }
            }
        }
        return entries;
    }
}
