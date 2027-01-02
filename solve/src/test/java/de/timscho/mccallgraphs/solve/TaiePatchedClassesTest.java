package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TaiePatchedClassesTest {

    private static final ClassLoader LOADER = TaiePatchedClassesTest.class.getClassLoader();

    /** The jar Tai-e's own classes come from. */
    private static URL taieJar() throws ClassNotFoundException {
        return Objects.requireNonNull(Class.forName("pascal.taie.Main", false, LOADER)
                .getProtectionDomain()
                .getCodeSource()
                .getLocation());
    }

    /** The jars on the test class path that hold the class file of the given resource name. */
    private static List<URL> jarsHolding(final String resource) throws IOException {
        final List<URL> jars = new ArrayList<>();
        for (final URL url : Collections.list(LOADER.getResources(resource))) {
            jars.add(((JarURLConnection) url.openConnection()).getJarFileURL());
        }
        return jars;
    }

    @Test
    void theTestClassPathLoadsEveryPatchedClassFromTaie() {
        assertThatCode(() -> TaiePatchedClasses.verify(LOADER)).doesNotThrowAnyException();
    }

    @Test
    void theNamesAreExactlyTheSootClassesOfTaiesJar() throws Exception {
        final List<String> sootClasses = new ArrayList<>();
        try (JarFile jar = new JarFile(new File(taieJar().toURI()))) {
            for (final JarEntry entry : Collections.list(jar.entries())) {
                final String name = entry.getName();
                if (name.startsWith("soot/") && name.endsWith(".class")) {
                    sootClasses.add(
                            name.substring(0, name.length() - ".class".length()).replace('/', '.'));
                }
            }
        }
        assertThat(sootClasses).containsExactlyInAnyOrderElementsOf(TaiePatchedClasses.NAMES);
    }

    @ParameterizedTest
    @ValueSource(strings = {"soot/PackManager.class", "soot/jimple/infoflow/android/resources/LayoutFileParser.class"})
    void aStockJarBeforeTaieIsRefused(final String resource) throws Exception {
        final URL taie = taieJar();
        final List<URL> holders = jarsHolding(resource);
        assertThat(holders)
                .as("the stock jar and Tai-e's jar both hold " + resource)
                .contains(taie)
                .hasSizeGreaterThan(1);
        final URL stock =
                holders.stream().filter(jar -> !jar.equals(taie)).findFirst().orElseThrow();
        // Soot's own jar comes last: the patched classes Tai-e's jar supplies extend unpatched Soot classes.
        final URL soot = jarsHolding("soot/JastAddJ/ASTNode.class").getFirst();
        try (URLClassLoader stockFirst = new URLClassLoader(new URL[] {stock, taie, soot}, null)) {
            assertThatThrownBy(() -> TaiePatchedClasses.verify(stockFirst))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("loads from " + stock.toExternalForm());
        }
    }
}
