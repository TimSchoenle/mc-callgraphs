package de.timscho.mccallgraphs.rules;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.ExceptionsAttribute;
import java.lang.reflect.AccessFlag;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The exceptions that methods declare. A row for each method that declares any: the method, {@code native} or {@code -},
 * and the classes of the exceptions. A class counts where it is found first, the runtime before the jars.
 */
final class DeclaredExceptions {
    static final String NAME = "declared-exceptions";

    private static final String CLASS = ".class";

    private final Set<String> wanted;
    private final List<String> rows = new ArrayList<>();

    private DeclaredExceptions(final Set<String> wanted) {
        this.wanted = wanted;
    }

    static RuleAnswer answer(final RawResult raw, final ProgramFiles files) throws IOException {
        final Set<String> wanted = new HashSet<>(raw.classes().names());
        final int all = wanted.size();
        final DeclaredExceptions rule = new DeclaredExceptions(wanted);
        rule.runtime(files.runtime());
        for (final Path jar : files.jars()) {
            rule.jar(jar);
        }
        return new RuleAnswer(
                NAME,
                RuleAnswer.DONE,
                rule.rows,
                List.of(all + " classes, not found " + wanted.size() + " "
                        + wanted.stream().sorted().limit(12).toList()));
    }

    private void runtime(final Path folder) throws IOException {
        try (FileSystem image = FileSystems.newFileSystem(URI.create("jrt:/"), Map.of("java.home", folder.toString()));
                Stream<Path> modules = Files.list(image.getPath("/modules"))) {
            for (final Path module : modules.sorted().toList()) {
                this.module(module);
            }
        }
    }

    private void module(final Path module) throws IOException {
        try (Stream<Path> files = Files.walk(module)) {
            for (final Path file :
                    files.filter(one -> one.toString().endsWith(CLASS)).toList()) {
                if (this.takes(module.relativize(file).toString())) {
                    this.type(Files.readAllBytes(file));
                }
            }
        }
    }

    private void jar(final Path path) throws IOException {
        try (ZipFile jar = new ZipFile(path.toFile())) {
            for (final ZipEntry entry : Collections.list(jar.entries())) {
                if (entry.getName().endsWith(CLASS) && this.takes(entry.getName())) {
                    try (InputStream in = jar.getInputStream(entry)) {
                        this.type(in.readAllBytes());
                    }
                }
            }
        }
    }

    private boolean takes(final String file) {
        return this.wanted.remove(Latin.of(file.substring(0, file.length() - CLASS.length())));
    }

    private void type(final byte[] file) {
        final ClassModel type = ClassFile.of().parse(file);
        for (final MethodModel method : type.methods()) {
            method.findAttribute(Attributes.exceptions())
                    .ifPresent(declared -> this.rows.add(row(type, method, declared)));
        }
    }

    private static String row(final ClassModel type, final MethodModel method, final ExceptionsAttribute declared) {
        return Latin.of(type.thisClass().asInternalName() + "#"
                + method.methodName().stringValue()
                + method.methodType().stringValue() + "\t"
                + (method.flags().has(AccessFlag.NATIVE) ? "native" : "-") + "\t"
                + declared.exceptions().stream()
                        .map(one -> one.asInternalName().replace('/', '.'))
                        .collect(Collectors.joining(",")));
    }
}
