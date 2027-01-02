package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The calls a virtual machine makes into the JDK that the analysis does not have: {@code jdk.internal.misc.Signal#dispatch}
 * runs a signal's handler, and {@code jdk.internal.vm.Continuation#enterSpecial} runs a virtual thread. They matter only to
 * a program that handles a signal or makes such a thread, and each way to do that has a name of the JDK, in the class file's
 * constants or, by reflection, in a text: a run whose class files hold one is refused.
 */
final class VirtualMachineCalls {

    private static final String CLASS_FILE = ".class";

    /** The names of the signals' classes, of the continuations and of the JDK's methods that make virtual threads. */
    private static final List<String> NAMES = Stream.of(
                    "sun.misc.Signal",
                    "jdk.internal.misc.Signal",
                    "jdk.internal.vm.Continuation",
                    "java.lang.VirtualThread",
                    "java.util.concurrent.StructuredTaskScope",
                    "jdk.internal.misc.ThreadFlock",
                    "ofVirtual",
                    "startVirtualThread",
                    "newVirtualThreadPerTaskExecutor")
            .flatMap(name -> Stream.of(name, name.replace('.', '/')).distinct())
            .toList();

    private VirtualMachineCalls() {}

    /**
     * Returns the class files that hold one of the names.
     *
     * @param jars the jars of the program, as the analysis reads them
     * @return why the run is refused, empty if it is not
     * @throws IOException if a jar cannot be read
     */
    static List<String> refusals(final List<Path> jars) throws IOException {
        final List<String> refusals = new ArrayList<>();
        for (final Path jar : jars) {
            try (ZipFile zip = new ZipFile(jar.toFile())) {
                for (final ZipEntry entry : zip.stream().toList()) {
                    if (entry.getName().endsWith(CLASS_FILE) && !entry.getName().startsWith("META-INF/")) {
                        try (InputStream in = zip.getInputStream(entry)) {
                            final String text = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
                            NAMES.stream()
                                    .filter(text::contains)
                                    .forEach(name -> refusals.add("a call the virtual machine"
                                            + " makes is not covered: " + entry.getName() + " of " + jar.getFileName()
                                            + " names "
                                            + name));
                        }
                    }
                }
            }
        }
        return refusals;
    }
}
