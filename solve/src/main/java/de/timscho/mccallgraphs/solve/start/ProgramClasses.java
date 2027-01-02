package de.timscho.mccallgraphs.solve.start;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads the class files of a jar. */
final class ProgramClasses {

    private ProgramClasses() {}

    /** All classes of the jar in its order. */
    static List<ClassModel> of(final Path jar) throws IOException {
        final List<ClassModel> classes = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            for (final ZipEntry entry :
                    zip.stream().filter(one -> one.getName().endsWith(".class")).toList()) {
                try (InputStream in = zip.getInputStream(entry)) {
                    classes.add(ClassFile.of().parse(in.readAllBytes()));
                }
            }
        }
        return List.copyOf(classes);
    }
}
