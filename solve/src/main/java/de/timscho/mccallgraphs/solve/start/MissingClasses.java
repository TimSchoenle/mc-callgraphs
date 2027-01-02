package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import pascal.taie.config.JdkImage;

/**
 * The classes that the code names and that the solver did not find.
 *
 * <p>A library may name classes of another library that the release does not have. The solver goes on without them. That is
 * right only if the game does not have them either, so each name is compared with the files of the release and of Java.
 *
 * @param absent the classes that no file has
 * @param broken the classes that a file has, or whose package one has: then a file is wrong, or the solver did not read it
 */
record MissingClasses(SortedSet<String> absent, SortedSet<String> broken) {

    /** What the solver writes for such a class, before and after its name. */
    static final List<String> MESSAGE = List.of("Cannot resolve class ", "; treating it as phantom class.");

    /**
     * Java makes these classes itself while it runs, so no file has them. Behind the line stand the kinds of the values that
     * the class binds, each with a number if it comes several times in a row.
     */
    private static final Pattern MADE_BY_JAVA =
            Pattern.compile("java\\.lang\\.invoke\\.BoundMethodHandle\\$Species_(?:[LIJFD][0-9]*)+");

    private static final Pattern ASKED =
            Pattern.compile(Pattern.quote(MESSAGE.getFirst()) + "(\\S+)" + Pattern.quote(MESSAGE.getLast()));

    /** The folder of a jar with classes for newer versions of Java only. */
    private static final Pattern NEWER = Pattern.compile("^META-INF/versions/\\d+/");

    private static final String CLASS = ".class";

    /**
     * Reads which classes a run asked for in vain.
     *
     * @param log the log of the run
     * @param held the names of all classes in the files of the run
     */
    static MissingClasses of(final Path log, final Path held) throws IOException {
        final Set<String> classes = new HashSet<>(Table.lines(held));
        final Set<String> packages = new HashSet<>();
        classes.forEach(name -> packages.add(packageOf(name)));
        final SortedSet<String> absent = new TreeSet<>();
        final SortedSet<String> broken = new TreeSet<>();
        try (Stream<String> lines = Files.lines(log, StandardCharsets.UTF_8)) {
            lines.map(ASKED::matcher)
                    .filter(Matcher::find)
                    .map(found -> found.group(1))
                    .forEach(name -> {
                        final boolean isHeld = classes.contains(name) || packages.contains(packageOf(name));
                        (isHeld && !MADE_BY_JAVA.matcher(name).matches() ? broken : absent).add(name);
                    });
        }
        return new MissingClasses(absent, broken);
    }

    /** The names of all classes in the files of a run, as the code names them. */
    static List<String> held(final GameFiles files) throws IOException {
        final SortedSet<String> names = new TreeSet<>();
        final List<Path> jars = new ArrayList<>(List.of(files.program()));
        files.libraries().forEach(library -> jars.add(library.jar()));
        for (final Path jar : jars) {
            GameFiles.classes(jar)
                    .forEach(name ->
                            names.add(NEWER.matcher(name).replaceFirst("").replace('/', '.')));
        }
        final Path modules = JdkImage.ofHome(files.runtime()).getPath("/modules");
        final int ofJars = names.size();
        try (Stream<Path> walk = Files.walk(modules)) {
            walk.filter(file -> file.toString().endsWith(CLASS))
                    .map(modules::relativize)
                    // The first folder is the module.
                    .filter(file -> file.getNameCount() > 1)
                    .map(file -> file.subpath(1, file.getNameCount()).toString())
                    .forEach(name -> names.add(
                            name.substring(0, name.length() - CLASS.length()).replace('/', '.')));
        }
        if (names.size() == ofJars) {
            throw new IOException("the image of Java has no class");
        }
        return List.copyOf(names);
    }

    /** One line for each class, for the folder of the run. */
    List<String> lines() {
        return Stream.concat(
                        this.broken.stream().map(name -> "of a file of the release\t" + name),
                        this.absent.stream().map(name -> "in no file\t" + name))
                .toList();
    }

    /** Counts and a checksum, no name. */
    String said() throws IOException {
        return "in no file: " + this.absent.size() + " classes, SHA-256 " + Digests.of(String.join("\n", this.absent))
                + "; of a file of the release: " + this.broken.size();
    }

    private static String packageOf(final String name) {
        return name.substring(0, Math.max(0, name.lastIndexOf('.')));
    }
}
