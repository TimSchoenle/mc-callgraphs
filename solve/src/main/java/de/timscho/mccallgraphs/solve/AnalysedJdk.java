package de.timscho.mccallgraphs.solve;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.jspecify.annotations.Nullable;
import pascal.taie.config.JdkImage;

/**
 * The JDK a solve analyses: the image the property {@value #HOME} names, or the running JDK. Every plugin that reads the
 * JDK reads it here, before and after there is a world, so none can read another one than the solve.
 */
final class AnalysedJdk {

    /** The directory of the analysed JDK image: {@code lib/modules}, {@code lib/jrt-fs.jar} and {@code release}. */
    static final String HOME = "mccallgraphs.jdkImage";

    private AnalysedJdk() {}

    /** The image's directory, or null when the running JDK is analysed. */
    private static @Nullable Path home() {
        final String home = System.getProperty(HOME);
        return home == null ? null : Path.of(home).toAbsolutePath().normalize();
    }

    static JdkImage image() {
        return JdkImage.ofHome(home());
    }

    /** The directory that holds {@code lib/modules}. */
    static Path directory() {
        final Path home = home();
        return home == null ? Path.of(System.getProperty("java.home")) : home;
    }

    /** The version of the analysed JDK: of an image, the {@code JAVA_VERSION} of its file {@code release}. */
    static String version() throws IOException {
        final Path home = home();
        if (home == null) {
            return System.getProperty("java.runtime.version");
        }
        final Properties release = new Properties();
        try (InputStream in = Files.newInputStream(home.resolve("release"))) {
            release.load(in);
        }
        final String version = release.getProperty("JAVA_VERSION");
        if (version == null) {
            throw new IOException("no JAVA_VERSION in " + home.resolve("release"));
        }
        return version.replace("\"", "");
    }

    /** The feature number of the analysed JDK's Java. */
    static int feature() throws IOException {
        return home() == null
                ? Runtime.version().feature()
                : Runtime.Version.parse(version()).feature();
    }

    /** The arguments that give the solve this JDK: none for the running one. */
    static List<String> arguments() {
        final Path home = home();
        return home == null ? List.of() : List.of("--jre-dir", home.toString());
    }
}
