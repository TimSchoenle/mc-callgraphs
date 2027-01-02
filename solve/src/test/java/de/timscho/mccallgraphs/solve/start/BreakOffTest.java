package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The public line about a broken run names the exception and our own place, and nothing else the log says. */
class BreakOffTest {

    private static final String BEGINNING = "the last exception in its log: ";
    private static final String NOT_SHOWN = BEGINNING + "one whose name is not shown";
    private static final String READER = "pascal.taie.analysis.pta.plugin.util.LibraryData";

    @TempDir
    private Path folder;

    private String said(final String log) throws IOException {
        return BreakOff.in(Files.writeString(this.folder.resolve("run.log"), log));
    }

    /** The message names a class of the game, and so does a place above ours. */
    @Test
    void theExceptionAndOurPlaceAreSaidWithoutTheMessage() throws IOException {
        assertEquals(
                BEGINNING + "java.lang.IllegalStateException, from " + READER + ".accepted, line 235",
                this.said("""
                        12 classes in the world
                        Exception in thread "main" java.lang.IllegalStateException: net.game.Secret in some/folder
                        \tat java.base/java.util.Objects.check(Objects.java:12)
                        \tat net.game.Secret.run(Secret.java:5)
                        \tat %s.accepted(LibraryData.java:235)
                        \tat pascal.taie.Main.main(Main.java:50)
                        """.formatted(READER)));
    }

    @Test
    void theCauseCountsAndNotWhatWasThrownAroundIt() throws IOException {
        assertEquals(
                BEGINNING + "java.io.IOException, from " + BreakOff.class.getName() + ".<init>, line 7",
                this.said("""
                        java.lang.RuntimeException: net.game.Secret
                        \tat pascal.taie.Main.main(Main.java:50)
                        Caused by: java.io.IOException
                        \tat app//%s.<init>(BreakOff.java:7)
                        \t... 5 more
                        """.formatted(BreakOff.class.getName())));
    }

    @Test
    void anExceptionOfTheGameIsNotNamed() throws IOException {
        assertEquals(NOT_SHOWN, this.said("net.game.SecretException: text\n\tat net.game.Secret.run(Secret.java:5)\n"));
    }

    /** They look like ours, but no such class exists. */
    @ParameterizedTest
    @ValueSource(
            strings = {"java.lang.SecretException", "pascal.taie.SecretError: text", "Caused by: java.secret.Error"})
    void aLineThatOnlyLooksLikeAnExceptionIsNotSaid(final String line) throws IOException {
        assertEquals(NOT_SHOWN, this.said(line + "\n"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"pascal.taie.Secret.main", "pascal.taie.Main.secret", "net.game.pascal.taie.Main.main"})
    void aPlaceThatDoesNotExistIsNotSaid(final String place) throws IOException {
        assertEquals(
                BEGINNING + "java.lang.IllegalStateException",
                this.said("java.lang.IllegalStateException\n\tat " + place + "(Main.java:5)\n"));
    }

    /** A folder with a letter outside English may stand in the log in the code of the system. */
    @Test
    void aBrokenByteDoesNotHideTheCause() throws IOException {
        final byte[] log =
                "gr?n\njava.io.IOException: gr?n\n".replace('?', (char) 0xFC).getBytes(StandardCharsets.ISO_8859_1);

        assertEquals(BEGINNING + "java.io.IOException", BreakOff.in(Files.write(this.folder.resolve("run.log"), log)));
    }

    @Test
    void aLogWithoutAnExceptionSaysSo() throws IOException {
        assertEquals("no exception in its log", this.said("Terminating due to net.game.Secret\n"));
    }
}
