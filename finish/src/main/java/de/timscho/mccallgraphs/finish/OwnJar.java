package de.timscho.mccallgraphs.finish;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * A jar that goes into a release. It holds classes of this project and of Tai-e, whose licences the release has. Code of
 * anybody else must be fetched from its own publisher, even if the build of a jar has put it in.
 */
final class OwnJar {
    private static final List<String> PACKAGES = List.of("de/timscho/mccallgraphs/", "pascal/taie/");

    private OwnJar() {}

    /** Refuses a jar with a class of another project, with a jar inside, or without any class. */
    static void require(final Path jar) throws IOException {
        final List<String> code;
        try (ZipFile zip = new ZipFile(jar.toFile())) {
            code = zip.stream()
                    .map(ZipEntry::getName)
                    .filter(name -> name.endsWith(".class") || name.endsWith(".jar"))
                    .toList();
        }
        if (code.isEmpty()) {
            throw new IOException(jar.getFileName() + " holds no classes");
        }
        final List<String> foreign = code.stream()
                .filter(name -> name.endsWith(".jar") || PACKAGES.stream().noneMatch(name::startsWith))
                .toList();
        if (!foreign.isEmpty()) {
            throw new IOException(jar.getFileName() + " holds " + foreign.size()
                    + " files with code of other projects, the first is " + foreign.getFirst());
        }
    }
}
