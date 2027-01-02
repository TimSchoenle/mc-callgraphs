package de.timscho.mccallgraphs.finish;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Every word that stands in this repository. Some files of a release can be read, such as the recipe. They may say only
 * what everybody can read here already: a name of the game, a path or a word of the machine is refused. Numbers,
 * checksums and sizes of memory are free.
 */
final class PublicWords {
    /** The folders a run takes its settings, lists and texts from. */
    private static final List<String> FOLDERS = List.of("solve", "docs", "gradle", "finish");

    /** It has the version in the names of our jars. */
    private static final String VERSION = "gradle.properties";

    private static final String BUILD = "build";
    private static final Pattern FIGURES = Pattern.compile("[0-9]+|(Xm[nsx])?[0-9]+[gm]|[0-9a-f]{40}|[0-9a-f]{64}");

    private final Set<String> words;

    private PublicWords(final Set<String> words) {
        this.words = words;
    }

    /**
     * Reads the repository.
     *
     * @param repository its folder, as it was checked out; what was built there does not count
     */
    static PublicWords of(final Path repository) throws IOException {
        final Set<String> words = new HashSet<>();
        collect(Files.readAllBytes(repository.resolve(VERSION)), words);
        for (final String folder : FOLDERS) {
            final Path root = repository.resolve(folder);
            final List<Path> files;
            try (Stream<Path> all = Files.walk(root)) {
                files = all.filter(Files::isRegularFile)
                        .filter(file -> !root.relativize(file).startsWith(BUILD))
                        .toList();
            }
            for (final Path file : files) {
                collect(root.relativize(file).toString().getBytes(StandardCharsets.UTF_8), words);
                collect(Files.readAllBytes(file), words);
            }
        }
        return new PublicWords(words);
    }

    /** Refuses a file with a word that stands nowhere in the repository. */
    void require(final String name, final byte[] content) throws IOException {
        final Set<String> found = new TreeSet<>();
        collect(content, found);
        found.removeIf(
                word -> this.words.contains(word) || FIGURES.matcher(word).matches());
        if (!found.isEmpty()) {
            throw new IOException(name + " has " + found.size() + " words that stand nowhere in this repository: "
                    + found.stream().limit(20).toList());
        }
    }

    /** Refuses an archive if the name or the content of one of its files has such a word. */
    void requireInside(final String name, final byte[] archive) throws IOException {
        int files = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                final String file = name + ": " + entry.getName();
                this.require(file, entry.getName().getBytes(StandardCharsets.UTF_8));
                this.require(file, zip.readAllBytes());
                files++;
            }
        }
        if (files == 0) {
            throw new IOException(name + " is no archive with files");
        }
    }

    /** Splits at everything that is no letter and no digit. A byte outside English belongs to a word, so none is skipped. */
    private static void collect(final byte[] content, final Set<String> words) {
        int from = 0;
        for (int i = 0; i <= content.length; i++) {
            if (i == content.length || !isPartOfAWord(content[i])) {
                words.add(new String(content, from, i - from, StandardCharsets.ISO_8859_1));
                from = i + 1;
            }
        }
    }

    private static boolean isPartOfAWord(final byte one) {
        return one < 0 || Character.isLetterOrDigit(one);
    }
}
