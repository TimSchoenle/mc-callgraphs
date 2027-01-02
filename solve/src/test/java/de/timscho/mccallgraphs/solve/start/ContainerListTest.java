package de.timscho.mccallgraphs.solve.start;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A server leaves out the lines about the client's own classes; a line about a class nobody has is a fault. */
class ContainerListTest {

    private static final String BOTH = "net/minecraft/Both#m()V\t1\tjava/util/HashMap";
    private static final String CLIENT = "net/minecraft/client/Only#m()V\t1\tjava/util/HashMap";

    private static ContainerList read(final Set<String> program, final String... lines) throws RefusedException {
        return ContainerList.of(
                "owners",
                String.join("\n", lines) + "\n",
                program,
                Set.of("net/minecraft/Both", "net/minecraft/client/Only", "com/mojang/inclient/Only"));
    }

    @Test
    void aServerLeavesOutTheLinesOfTheClientsClasses() throws RefusedException {
        final ContainerList list = read(Set.of("net/minecraft/Both"), BOTH, CLIENT);
        assertEquals(List.of(BOTH), list.kept());
        assertEquals(1, list.left());
    }

    @Test
    void aClassOfMojangIsLeftOutIfTheClientsJarHasItAndStaysIfALibraryHasIt() throws RefusedException {
        final String library = "com/mojang/library/A#m()V\t1\tjava/util/HashMap";
        final ContainerList list =
                read(Set.of("net/minecraft/Both"), library, "com/mojang/inclient/Only#m()V\t1\tjava/util/HashMap");
        assertEquals(List.of(library), list.kept());
        assertEquals(1, list.left());
    }

    @Test
    void aClassOfTheGameThatNeitherJarHasIsAFault() {
        assertThrows(
                RefusedException.class,
                () -> read(Set.of("net/minecraft/Both"), BOTH, "net/minecraft/Gone#m()V\t1\tjava/util/HashMap"));
    }

    @Test
    void aListWithoutALineIsAFault() {
        assertThrows(RefusedException.class, () -> read(Set.of("net/minecraft/Both"), CLIENT));
    }
}
