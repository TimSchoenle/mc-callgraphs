package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Which files a version consists of, by lists in the form of Mojang's. */
class VersionFileTest {

    private static final String SHA = "0123456789012345678901234567890123456789";
    private static final String OTHER_SHA = "9876543210987654321098765432109876543210";
    private static final String FILE = "{\"url\": \"https://example.org/%s\", \"size\": 7, \"sha1\": \"" + SHA + "\"}";

    private static Json json(final String text) throws RefusedException {
        return Json.read(text.getBytes(StandardCharsets.UTF_8), "a list");
    }

    private static String library(final String name, final String rules) {
        return "{\"name\": \"" + name + "\", \"downloads\": {\"artifact\": " + FILE.formatted("x.jar") + "}" + rules
                + "}";
    }

    private static String rule(final String action, final String system) {
        return "{\"action\": \"" + action + "\"" + system + "}";
    }

    private static String only(final String system) {
        return ", \"rules\": [" + rule("allow", ", \"os\": {\"name\": \"" + system + "\"}") + "]";
    }

    private static List<String> names(final String... libraries) throws RefusedException {
        final Json file = json("{\"downloads\": {\"client\": " + FILE.formatted("c") + ", \"server\": "
                + FILE.formatted("s") + "}, \"libraries\": [" + String.join(",", libraries) + "]}");
        return VersionFile.files(file, "1.0").stream()
                .map(VersionFile.Listed::name)
                .toList();
    }

    @Test
    void librariesWithRulesComeLastAndThoseOfOtherSystemsOnlyWithClasses() throws RefusedException {
        assertEquals(
                List.of("client", "server", "a:plain:1", "a:last:1", "a:mac:1", "a:own:1:natives-windows"),
                names(
                        library("a:plain:1", ""),
                        library("a:mac:1", only("osx")),
                        library("a:own:1:natives-windows", only("windows")),
                        library("a:own:1:natives-linux", only("linux")),
                        library("a:last:1", "")));
    }

    @Test
    void theLastRuleThatFitsDecides() throws RefusedException {
        final String notOnWindows = ", \"rules\": [" + rule("allow", "") + ","
                + rule("disallow", ", \"os\": {\"name\": \"windows\"}") + "]";
        final String notOnMac =
                ", \"rules\": [" + rule("allow", "") + "," + rule("disallow", ", \"os\": {\"name\": \"osx\"}") + "]";
        assertEquals(
                List.of("client", "server", "a:b:1:here"),
                names(library("a:b:1:gone", notOnWindows), library("a:b:1:here", notOnMac)));
    }

    @Test
    void whatTheProgramDoesNotKnowIsRefused() {
        final String byArchitecture =
                ", \"rules\": [" + rule("allow", ", \"os\": {\"name\": \"windows\", \"arch\": \"x86\"}") + "]";
        assertThrows(RefusedException.class, () -> names(library("a:b:1", byArchitecture)));
        assertThrows(RefusedException.class, () -> names(library("a:b:1", ", \"natives\": {}")));
        assertThrows(RefusedException.class, () -> names("{\"name\": \"a:b:1\"}"));
        assertThrows(RefusedException.class, () -> json("{"));
    }

    @Test
    void theVersionIsFoundByItsName() throws RefusedException {
        final Json list =
                json("{\"versions\": [{\"id\": \"1.0\", \"url\": \"https://example.org/old\", \"sha1\": \"" + OTHER_SHA
                        + "\"}, {\"id\": \"1.1\", \"url\": \"https://example.org/new\", \"sha1\": \"" + SHA + "\"}]}");

        final VersionFile.Pointer pointer = VersionFile.pointer(list, "1.1");

        assertEquals("https://example.org/new", pointer.address().toString());
        assertEquals(SHA, pointer.checksum().value());
        assertThrows(RefusedException.class, () -> VersionFile.pointer(list, "1.2"));
    }

    @Test
    void theRuntimeIsTheOneTheVersionNames() throws RefusedException {
        final Json file = json("{\"javaVersion\": {\"component\": \"new\"}}");
        final String one = "{\"manifest\": " + FILE.formatted("files") + "}";

        assertEquals(
                "https://example.org/files",
                VersionFile.runtime(json("{\"windows-x64\": {\"new\": [" + one + "]}}"), file)
                        .address()
                        .toString());
        assertThrows(RefusedException.class, () -> VersionFile.runtime(json("{\"windows-x64\": {\"new\": []}}"), file));
    }

    @Test
    void theSameFilesInAnotherOrderAreTheSame() {
        final List<String> one = List.of("library", "a:b:1", "https://example.org/b", "7", SHA, "x");
        final List<String> two = List.of("library", "a:c:1", "https://example.org/c", "7", SHA, "y");
        final List<String> changed = new ArrayList<>(two);
        changed.set(5, "z");

        assertDoesNotThrow(() -> VersionInputs.requireSame(List.of(one, two), List.of(two, one)));
        final RefusedException refused = assertThrows(
                RefusedException.class, () -> VersionInputs.requireSame(List.of(one, two), List.of(one, changed)));
        assertEquals(2, refused.faults().size());
        final RefusedException missing =
                assertThrows(RefusedException.class, () -> VersionInputs.requireSame(List.of(one), List.of(one, two)));
        assertTrue(missing.faults().getFirst().text().contains("does not name"));
    }
}
