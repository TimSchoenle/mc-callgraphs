package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.timscho.mccallgraphs.fetch.Fetcher;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A server's program comes out of Mojang's bundle, and only what the bundle's own lists say is taken. */
class GameFilesTest {

    private static final String PROGRAM = "program";
    private static final String LIBRARY = "library";

    private final List<InputFile> inputs = new ArrayList<>();

    @TempDir
    private Path folder;

    /** Puts a file where the fetcher finds it, so that nothing goes over the network. */
    private void put(final String role, final String name, final String place, final byte[] content)
            throws IOException, RefusedException, NoSuchAlgorithmException {
        final Path file = this.folder.resolve(place);
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        Files.write(file, content);
        this.inputs.add(InputFile.of(List.of(
                role,
                name,
                "https://example.org/" + place,
                Integer.toString(content.length),
                sum("SHA-1", content),
                sum("SHA-256", content))));
    }

    private static String sum(final String algorithm, final byte[] content) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance(algorithm).digest(content));
    }

    private static byte[] text(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] bundle(final String programSum, final String libraryPath)
            throws IOException, NoSuchAlgorithmException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final Map<String, String> entries = new TreeMap<>(Map.of(
                "META-INF/versions.list",
                programSum + "\t1.0\t1.0/server-1.0.jar\n",
                "META-INF/versions/1.0/server-1.0.jar",
                PROGRAM,
                "META-INF/libraries.list",
                sum("SHA-256", text(LIBRARY)) + "\ta:b:1\t" + libraryPath + "\n",
                "META-INF/libraries/" + libraryPath,
                LIBRARY));
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (final Map.Entry<String, String> entry : entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(text(entry.getValue()));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }

    private GameFiles fetch(final Side side) throws IOException, InterruptedException, RefusedException {
        return GameFiles.fetch(new Fetcher(Set.of()), this.inputs, side, this.folder);
    }

    private void game(final byte[] bundle) throws IOException, RefusedException, NoSuchAlgorithmException {
        this.put("client", "client", "client.jar", text("client"));
        this.put("server", "server", "bundle.jar", bundle);
        this.put("runtime", "lib/modules", "runtime/lib/modules", text("modules"));
    }

    @Test
    void theServersProgramAndLibrariesComeOutOfTheBundle() throws Exception {
        this.game(bundle(sum("SHA-256", text(PROGRAM)), "a/b/1/b-1.jar"));
        final GameFiles files = this.fetch(Side.SERVER);
        assertEquals(PROGRAM, Files.readString(files.program()));
        assertEquals(1, files.libraries().size());
        assertEquals("b-1.jar", files.libraries().getFirst().file());
        assertEquals(LIBRARY, Files.readString(files.libraries().getFirst().jar()));
    }

    @Test
    void aProgramThatTheBundlesListDoesNotKnowIsRefused() throws Exception {
        this.game(bundle(sum("SHA-256", text("another")), "a/b/1/b-1.jar"));
        assertThrows(RefusedException.class, () -> this.fetch(Side.SERVER));
    }

    @Test
    void aClientIsItsOwnProgram() throws Exception {
        this.game(text("not read"));
        final GameFiles files = this.fetch(Side.CLIENT);
        assertEquals(files.client(), files.program());
    }

    @Test
    void twoLibrariesWithAnotherClassOfOneNameAreRefused() throws Exception {
        final Path program = this.jar("program.jar", "a/Program.class", "program");
        final Library one = new Library("g:one:1", this.jar("one.jar", "a/Type.class", "first"));
        final Library same = new Library("g:same:1", this.jar("same.jar", "a/Type.class", "first"));
        final Library other = new Library("g:other:1", this.jar("other.jar", "a/Type.class", "second"));
        final Library hiding = new Library("g:hiding:1", this.jar("hiding.jar", "a/Program.class", "another"));

        new GameFiles(program, program, List.of(one, same), this.folder).requireOneMeaning();
        assertTrue(refusal(new GameFiles(program, program, List.of(one, same, other), this.folder))
                .contains("one.jar or other.jar"));
        assertTrue(refusal(new GameFiles(program, program, List.of(one, hiding), this.folder))
                .contains("program.jar or hiding.jar"));
    }

    private static String refusal(final GameFiles files) {
        return String.valueOf(
                assertThrows(RefusedException.class, files::requireOneMeaning).getMessage());
    }

    private Path jar(final String name, final String entry, final String content) throws IOException {
        final Path jar = this.folder.resolve(name);
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry(entry));
            zip.write(text(content));
        }
        return jar;
    }

    @Test
    void aNameThatLeadsOutOfItsFolderIsRefused() throws Exception {
        this.put("client", "client", "client.jar", text("client"));
        this.put("runtime", "../client.jar", "client.jar", text("client"));
        assertThrows(RefusedException.class, () -> this.fetch(Side.CLIENT));
    }
}
