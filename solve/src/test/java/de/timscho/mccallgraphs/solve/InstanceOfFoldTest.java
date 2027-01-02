package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The classes the premises leave without an instance ({@link InstancelessClasses}), and the option that folds them. */
class InstanceOfFoldTest {

    private static final String LEVEL = """
            package fixture;

            interface Reader { }
            class Server { }
            final class OtherServer extends Server { }
            class Level implements Reader {
                private final boolean client;
                protected Level(int seed, boolean client, long time) { this.client = client; }
                public boolean isClientSide() { return this.client; }
                public Server getServer() { return null; }
            }
            final class ClientLevel extends Level { ClientLevel() { super(0, true, 0L); } }
            class Driver { }
            """;
    private static final String GETTER = "fixture/Level#isClientSide()Z";
    private static final String SERVER_GETTER = "fixture/Level#getServer()Lfixture/Server;";
    private static final List<String> SERVERS = List.of("fixture/OtherServer", "fixture/Server");

    @TempDir
    Path root;

    @Test
    void takesTheServerAndTheLevelsWhoseEveryConstructorIsServerSide() throws IOException {
        assertThat(this.classes("""
                class ServerLevel extends Level {
                    ServerLevel(long time) { super(new Object().hashCode(), false, time); }
                    ServerLevel() { this(7L); }
                }
                final class SubLevel extends ServerLevel { }
                """))
                .containsExactly("fixture/OtherServer", "fixture/Server", "fixture/ServerLevel", "fixture/SubLevel");
    }

    /** A parameter handed on is false when the constructor that hands the constant in is. */
    @Test
    void followsAParameterThroughTheConstructors() throws IOException {
        assertThat(this.classes("""
                class AnyLevel extends Level {
                    AnyLevel(boolean side, long time) { super(1, side, time); }
                }
                final class ServerLevel extends AnyLevel { ServerLevel() { super(false, 1L); } }
                final class RealLevel extends AnyLevel { RealLevel() { super(true, 1L); } }
                """))
                .contains("fixture/ServerLevel")
                .doesNotContain("fixture/AnyLevel", "fixture/RealLevel");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                // One constructor that makes a client level.
                "class Odd extends Level { Odd() { super(0, false, 0L); } Odd(int k) { super(k, true, 0L); } }",
                // A value that depends on a path, a call, and a parameter written before.
                "class Odd extends Level { Odd(int k) { super(k, k > 0, 0L); } }",
                "class Odd extends Level { Odd(int k) { super(k, Boolean.getBoolean(\"x\"), 0L); } }",
                "class Odd extends Level { Odd(boolean side) { super(0, side = true, 0L); } }",
                "class Odd extends Level { Odd() { this(false); } Odd(boolean s) { super(0, s = true, 0L); } }",
                // A private constructor counts too.
                "class Odd extends Level { Odd() { super(0, false, 0L); } "
                        + "private Odd(long t) { super(0, true, t); } }",
                // An object that deserialization makes, of the class or of a subclass.
                "class Odd extends Level implements java.io.Serializable { Odd() { super(0, false, 0L); } }",
                "class Odd extends Level { Odd() { super(0, false, 0L); } } "
                        + "class Saved extends Odd implements java.io.Externalizable { "
                        + "public void writeExternal(java.io.ObjectOutput out) { } "
                        + "public void readExternal(java.io.ObjectInput in) { } }",
            })
    void refusesAClassAnInstanceOfWhichMayExist(final String odd) throws IOException {
        assertThat(this.classes(odd)).containsExactlyElementsOf(SERVERS);
    }

    /** The level interface has only the server level as an implementor that is never built, and still stays. */
    @Test
    void takesNoInterface() throws IOException {
        assertThat(this.classes("""
                interface Marker { }
                final class ServerLevel extends Level implements Marker {
                    ServerLevel() { super(0, false, 0L); }
                }
                """))
                .contains("fixture/ServerLevel")
                .doesNotContain("fixture/Marker", "fixture/Reader");
    }

    @Test
    void refusesALibraryClassThatExtendsTheHierarchy() throws IOException {
        final String level = "class ServerLevel extends Level { ServerLevel() { super(0, false, 0L); } }";
        final Path client = this.jar("client", level);
        final Path library = this.jar("library", level + " class Unknown extends ServerLevel { }");

        assertThatThrownBy(() -> InstancelessClasses.of(client, List.of(library), GETTER, SERVER_GETTER, List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fixture/Unknown");
    }

    @Test
    void refusesASubclassThatOverridesTheGetter() throws IOException {
        final Path client = this.jar("client", """
                class Odd extends Level {
                    Odd() { super(0, false, 0L); }
                    public boolean isClientSide() { return true; }
                }
                """);

        assertThatThrownBy(() -> InstancelessClasses.of(client, List.of(), GETTER, SERVER_GETTER, List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("overrides");
    }

    /** A getter that does not just return a private final field its owner's constructors alone write. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "private boolean client; Level(boolean c) { this.client = c; } "
                        + "boolean isClientSide() { return this.client; }",
                "final boolean client; Level(boolean c) { this.client = c; } "
                        + "boolean isClientSide() { return this.client; }",
                "private final boolean client; Level(boolean c) { this.client = c; } "
                        + "boolean isClientSide() { return !this.client; }",
            })
    void refusesAGetterOfAnotherShape(final String body) throws IOException {
        final Path client = VarHandleGraphTest.compile(this.root.resolve("shape"), "fixture", """
                package fixture;
                class Server { }
                class Level { %s Server getServer() { return null; } }
                class Driver { }
                """.formatted(body));

        assertThatThrownBy(() -> InstancelessClasses.of(client, List.of(), GETTER, SERVER_GETTER, List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("private final");
    }

    /** Without one level that may be client-side the premise contradicts the program. */
    @Test
    void refusesAnOwnerWhoseEveryInstanceIsServerSide() throws IOException {
        final Path client = VarHandleGraphTest.compile(this.root.resolve("none"), "fixture", """
                package fixture;
                class Server { }
                class Level {
                    private final boolean client;
                    Level(boolean client) { this.client = false; }
                    boolean isClientSide() { return this.client; }
                    Server getServer() { return null; }
                }
                class Driver { }
                """);

        assertThatThrownBy(() -> InstancelessClasses.of(client, List.of(), GETTER, SERVER_GETTER, List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no level at all");
    }

    @Test
    void theOptionIsTakenOutOfTheAnalysisOptionsAndAddsTheVerifierOnlyInItsVerifyMode() {
        final String plugins = "plugins:[" + CallGraphDump.class.getName() + "]";

        assertThat(CallGraphRun.taieOptions("cs:ci;instance-of-fold:true;" + plugins))
                .isEqualTo("cs:ci;" + plugins);
        assertThat(CallGraphRun.taieOptions("cs:ci;instance-of-fold:verify;" + plugins))
                .isEqualTo("cs:ci;plugins:[" + CallGraphDump.class.getName() + ","
                        + InstanceOfFoldVerifier.class.getName() + "]");
        assertThatThrownBy(() -> CallGraphRun.instanceOfFold("cs:ci;instance-of-fold:maybe"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CallGraphRun.instanceOfFold("cs:ci")).isEmpty();
    }

    @Test
    void refusesTheOptionWithoutThePremises() throws IOException {
        final Path client = this.jar("client", "");
        final String with = "instance-of-fold:true;plugins:[" + NoServerPlugin.class.getName() + "]";
        final String without = "instance-of-fold:true;plugins:[" + CallGraphDump.class.getName() + "]";

        this.assertRefused(client, without, SERVER_GETTER, GETTER);
        this.assertRefused(client, with, "", GETTER);
        this.assertRefused(client, with, SERVER_GETTER, "");
    }

    @Test
    void takesANamedClassWithItsSubclasses() throws IOException {
        final Path client = this.jar("client", """
                class Player { }
                class ServerPlayer extends Player { }
                final class FakePlayer extends ServerPlayer { }
                final class LocalPlayer extends Player { }
                """);

        assertThat(InstancelessClasses.of(client, List.of(), GETTER, SERVER_GETTER, List.of("fixture/ServerPlayer")))
                .containsExactly("fixture/FakePlayer", "fixture/OtherServer", "fixture/Server", "fixture/ServerPlayer");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fixture/Unknown", "fixture/Marker", "fixture/Failure", "java/lang/Thread"})
    void refusesANamedTypeThatIsNoPlainClassOfTheClient(final String type) throws IOException {
        final Path client =
                this.jar("client", "interface Marker { } class Failure extends Exception { } class Player { }");

        assertThatThrownBy(() -> InstancelessClasses.of(client, List.of(), GETTER, SERVER_GETTER, List.of(type)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(type);
    }

    @Test
    void refusesALibraryClassThatExtendsANamedClass() throws IOException {
        final Path client = this.jar("client", "class Player { }");
        final Path library = this.jar("library", "class Player { } class Unknown extends Player { }");

        assertThatThrownBy(() -> InstancelessClasses.of(
                        client, List.of(library), GETTER, SERVER_GETTER, List.of("fixture/Player")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("fixture/Unknown");
    }

    @Test
    void theNamedTypesAreTakenOutOfTheAnalysisOptionsAndStayInTheCanonicalOnes() {
        final String options = "cs:ci;instance-of-fold:true;instanceless-types:[a/B,c/D];plugins:["
                + CallGraphDump.class.getName() + "]";

        assertThat(CallGraphRun.taieOptions(options))
                .isEqualTo("cs:ci;plugins:[" + CallGraphDump.class.getName() + "]");
        assertThat(CallGraphRun.instancelessTypes(options)).containsExactly("a/B", "c/D");
        assertThat(CallGraphKey.canonicalOptions(options)).contains("instanceless-types:[a/B,c/D]");
        assertThat(CallGraphRun.instancelessTypes("cs:ci")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a/B", "[]", "[a/B,]", "[a.B]", "[a/B,a/B]", "[a/B, c/D]"})
    void refusesAValueThatIsNoListOfDistinctInternalNames(final String value) {
        assertThatThrownBy(() -> CallGraphRun.instancelessTypes("cs:ci;instanceless-types:" + value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("distinct internal names");
    }

    @Test
    void refusesTheNamedTypesWithoutTheFold() throws IOException {
        final Path client = this.jar("client", "");
        final String options = "instanceless-types:[fixture/Driver];plugins:[" + NoServerPlugin.class.getName() + "]";

        assertThatThrownBy(() -> CallGraphRun.folded(
                        client, this.root.resolve("work"), List.of(), options, SERVER_GETTER, GETTER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("needs the option instance-of-fold");
    }

    private void assertRefused(
            final Path client, final String options, final String serverGetter, final String clientSideGetter) {
        assertThatThrownBy(() -> CallGraphRun.folded(
                        client, this.root.resolve("work"), List.of(), options, serverGetter, clientSideGetter))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("needs the plugin");
    }

    private Iterable<String> classes(final String levels) throws IOException {
        return InstancelessClasses.of(this.jar("client", levels), List.of(), GETTER, SERVER_GETTER, List.of());
    }

    private Path jar(final String name, final String levels) throws IOException {
        return VarHandleGraphTest.compile(this.root.resolve(name), "fixture", LEVEL + levels);
    }
}
