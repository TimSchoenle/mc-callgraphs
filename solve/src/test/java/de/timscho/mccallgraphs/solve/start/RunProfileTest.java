package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The settings of a run are the common ones and the rows that change them, and a row that changes nothing is refused. */
class RunProfileTest {

    @TempDir
    private Path folder;

    private RunProfile profile(final String text) throws IOException, RefusedException {
        return RunProfile.read(Files.writeString(this.folder.resolve("client.properties"), text));
    }

    private RunProfile common() throws IOException, RefusedException {
        return this.profile("main=a.Main\nentries=\noptions=one:true;plugins:[a.First,a.Second]\n");
    }

    private static Setting setting(final String... row) throws RefusedException {
        return Setting.of(List.of(row));
    }

    @Test
    void rowsChangeTheCommonSettings() throws IOException, RefusedException {
        final RunProfile profile = this.common();
        profile.apply(setting("set", "one", "false", "why"));
        profile.apply(setting("set", "two", "3", "why"));
        profile.apply(setting("drop-plugin", "a.First", "-", "why"));
        profile.apply(setting("set", "three", "4", "why"));
        profile.apply(setting("drop-option", "three", "-", "why"));
        profile.apply(setting("main", "main", "a.Server", "why"));
        profile.apply(setting("entry", "a/Entry#<m", "-", "why"));
        profile.apply(setting("empty", "getter.txt", "-", "why"));
        assertEquals("main=a.Server\nentries=a/Entry#<m\noptions=one:false;plugins:[a.Second];two:3\n", profile.text());
        assertTrue(profile.isEmpty("getter.txt"));
    }

    @Test
    void aRowThatChangesNothingIsRefused() throws IOException, RefusedException {
        final RunProfile profile = this.common();
        assertThrows(RefusedException.class, () -> profile.apply(setting("set", "one", "true", "why")));
        assertThrows(RefusedException.class, () -> profile.apply(setting("drop-plugin", "a.Third", "-", "why")));
        assertThrows(RefusedException.class, () -> profile.apply(setting("drop-option", "three", "-", "why")));
        assertThrows(RefusedException.class, () -> profile.apply(setting("main", "main", "a.Main", "why")));
    }

    @Test
    void aRowWithoutAReasonOrWithAnUnknownActionIsRefused() {
        assertThrows(RefusedException.class, () -> setting("set", "one", "false", " "));
        assertThrows(RefusedException.class, () -> setting("sett", "one", "false", "why"));
    }

    @Test
    void settingsOfOneVersionAmongTheCommonOnesAreRefused() {
        assertThrows(
                RefusedException.class,
                () -> this.profile("main=a.Main\nentries=\nentries.26.4=a#b\noptions=one:true\n"));
    }

    @Test
    void anOptionTwiceIsRefused() {
        assertThrows(RefusedException.class, () -> this.profile("main=a.Main\nentries=\noptions=one:true;one:false\n"));
    }
}
