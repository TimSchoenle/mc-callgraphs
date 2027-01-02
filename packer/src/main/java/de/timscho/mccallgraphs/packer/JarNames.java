package de.timscho.mccallgraphs.packer;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.Utf8Entry;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * Every name and text of the pinned files in a fixed order. The place in its list is the number a published graph gives
 * for it. Nothing but the files decides the order: classes by the bytes of their name, members as the class file has
 * them, texts and words sorted.
 *
 * @param classes {@code a/b/C}
 * @param methods {@code a/b/C#m(I)V}, class by class
 * @param withCode the places in that list of the methods whose class file has their body
 * @param fields {@code a/b/C#f:I}, class by class
 * @param methodSignatures {@code <a.b.C: void m(int)>}, in the order of the methods
 * @param fieldSignatures {@code <a.b.C: int f>}, in the order of the fields
 * @param texts every text constant of the class files
 * @param words every word in such a text, and the parts of a word between {@code _} and {@code $}
 */
record JarNames(
        List<String> classes,
        List<String> methods,
        BitSet withCode,
        List<String> fields,
        List<String> methodSignatures,
        List<String> fieldSignatures,
        List<String> texts,
        List<String> words) {

    /** The Java release the graphs are made for: of a jar with several versions of a class, the last up to it counts. */
    private static final int JAVA = 25;

    private static final String CLASS = ".class";
    private static final String VERSIONS = "META-INF/versions/";

    static JarNames read(final PinnedFiles files) throws IOException {
        final Reader reader = new Reader();
        reader.jar(files.program());
        for (final Path library : files.libraries()) {
            reader.jar(library);
        }
        reader.runtime(files.runtime());
        return reader.names();
    }

    /** The names of one jar alone. */
    static JarNames read(final Path jar) throws IOException {
        final Reader reader = new Reader();
        reader.jar(jar);
        return reader.names();
    }

    /** A class as far as its names go. */
    private record Type(String name, List<Member> fields, List<Member> methods, BitSet withCode) {}

    private record Member(String name, String descriptor) {}

    private static final class Reader {
        private final Map<byte[], Type> types = new TreeMap<>(Arrays::compareUnsigned);
        private final Set<String> texts = new HashSet<>();
        private final Set<String> words = new HashSet<>();

        private void runtime(final Path folder) throws IOException {
            try (FileSystem image =
                            FileSystems.newFileSystem(URI.create("jrt:/"), Map.of("java.home", folder.toString()));
                    Stream<Path> all = Files.walk(image.getPath("/modules"))) {
                for (final Path one : (Iterable<Path>) all::iterator) {
                    if (one.toString().endsWith(CLASS)) {
                        this.type(Files.readAllBytes(one));
                    }
                }
            }
        }

        private void jar(final Path path) throws IOException {
            try (JarFile jar = new JarFile(path.toFile())) {
                for (final JarEntry entry : chosen(jar)) {
                    try (InputStream in = jar.getInputStream(entry)) {
                        this.type(in.readAllBytes());
                    }
                }
            }
        }

        /** The class files that count, one for each name. */
        private static List<JarEntry> chosen(final JarFile jar) throws IOException {
            final Map<String, JarEntry> chosen = new TreeMap<>();
            final Map<String, Integer> versions = new TreeMap<>();
            final boolean hasVersions = jar.isMultiRelease();
            for (final JarEntry entry : Collections.list(jar.entries())) {
                final String name = entry.getName();
                final int version = version(name);
                if (!name.endsWith(CLASS) || version > JAVA || (version > 0 && !hasVersions)) {
                    continue;
                }
                final String plain = version == 0 ? name : name.substring(name.indexOf('/', VERSIONS.length()) + 1);
                if (versions.getOrDefault(plain, -1) < version) {
                    versions.put(plain, version);
                    chosen.put(plain, entry);
                }
            }
            return new ArrayList<>(chosen.values());
        }

        private static int version(final String entry) {
            final int end = entry.indexOf('/', VERSIONS.length());
            return entry.startsWith(VERSIONS) && end > 0
                    ? Integer.parseInt(entry.substring(VERSIONS.length(), end))
                    : 0;
        }

        private void type(final byte[] file) {
            final ClassModel model = ClassFile.of().parse(file);
            for (final PoolEntry entry : model.constantPool()) {
                if (entry instanceof Utf8Entry text && this.texts.add(text.stringValue())) {
                    this.words(Latin.of(text.stringValue()));
                }
            }
            final List<Member> fields = new ArrayList<>();
            for (final FieldModel field : model.fields()) {
                fields.add(new Member(
                        field.fieldName().stringValue(), field.fieldType().stringValue()));
            }
            final List<Member> methods = new ArrayList<>();
            final BitSet withCode = new BitSet();
            for (final MethodModel method : model.methods()) {
                withCode.set(methods.size(), method.code().isPresent());
                methods.add(new Member(
                        method.methodName().stringValue(), method.methodType().stringValue()));
            }
            final String name = model.thisClass().asInternalName();
            this.types.putIfAbsent(name.getBytes(StandardCharsets.UTF_8), new Type(name, fields, methods, withCode));
        }

        private void words(final String row) {
            int at = 0;
            while (at < row.length()) {
                final int end = Latin.wordEnd(row, at);
                if (end > at) {
                    this.word(row.substring(at, end));
                }
                at = Math.max(end, at + 1);
            }
        }

        private void word(final String word) {
            if (!this.words.add(word) || (word.indexOf('_') < 0 && word.indexOf('$') < 0)) {
                return;
            }
            int from = 0;
            for (int i = 0; i <= word.length(); i++) {
                if (i == word.length() || word.charAt(i) == '_' || word.charAt(i) == '$') {
                    if (i > from) {
                        this.words.add(word.substring(from, i));
                    }
                    from = i + 1;
                }
            }
        }

        private JarNames names() {
            final List<String> classes = new ArrayList<>();
            final List<String> methods = new ArrayList<>();
            final BitSet withCode = new BitSet();
            final List<String> fields = new ArrayList<>();
            final List<String> methodSignatures = new ArrayList<>();
            final List<String> fieldSignatures = new ArrayList<>();
            for (final Type type : this.types.values()) {
                final String name = Latin.of(type.name);
                final String dotted = name.replace('/', '.');
                classes.add(name);
                for (final Member one : type.fields) {
                    fields.add(name + "#" + Latin.of(one.name) + ":" + Latin.of(one.descriptor));
                    fieldSignatures.add(
                            "<" + dotted + ": " + Signatures.type(one.descriptor) + " " + Latin.of(one.name) + ">");
                }
                final int first = methods.size();
                type.withCode.stream().forEach(place -> withCode.set(first + place));
                for (final Member one : type.methods) {
                    methods.add(name + "#" + Latin.of(one.name) + Latin.of(one.descriptor));
                    methodSignatures.add("<" + dotted + ": " + Signatures.result(one.descriptor) + " "
                            + Latin.of(one.name) + "(" + Signatures.parameters(one.descriptor) + ")>");
                }
            }
            this.words.removeIf(Latin::isNumber);
            return new JarNames(
                    classes,
                    methods,
                    withCode,
                    fields,
                    methodSignatures,
                    fieldSignatures,
                    sorted(this.texts).stream().map(Latin::of).toList(),
                    sorted(this.words));
        }

        private static List<String> sorted(final Set<String> texts) {
            final String[] all = texts.toArray(String[]::new);
            Arrays.sort(all);
            return List.of(all);
        }
    }
}
