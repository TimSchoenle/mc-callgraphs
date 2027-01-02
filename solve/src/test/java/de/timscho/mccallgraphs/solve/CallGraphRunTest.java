package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Properties;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CallGraphRunTest {

    private static final String DUMP = "plugins:[" + CallGraphDump.class.getName() + "]";
    private static final String COMMAND = "./gradlew callGraph-test";
    private static final String GETTER = "p/Level#getServer()Lp/Server;";
    private static final String OTHER_GETTER = "p/World#server()Lp/Server;";
    private static final String CLIENT_SIDE_GETTER = "p/Level#isClientSide()Z";

    /** The feature number of the client's Java in these tests: this JVM's. */
    private static final String JAVA = Integer.toString(Runtime.version().feature());

    @TempDir
    Path root;

    private void analyse(final String options) throws Exception {
        CallGraphRun.analyse(
                this.root.resolve("out"),
                this.root.resolve("work"),
                this.root.resolve("client.jar"),
                List.of(),
                "p.Main",
                List.of(),
                List.of(),
                List.of(),
                options,
                List.of("format 1"));
    }

    @Test
    void refusesATimeLimitBeforeTheAnalysisStarts() {
        assertThatThrownBy(() -> this.analyse("cs:ci;time-limit:60;" + DUMP))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("time-limit");
        assertThatThrownBy(() -> this.analyse("time-limit:60;" + DUMP)).isInstanceOf(IllegalArgumentException.class);
    }

    private Path file(final String name, final String text) throws IOException {
        final Path file = this.root.resolve(name);
        Files.createDirectories(Objects.requireNonNull(file.getParent()));
        return Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    @Test
    void rootsCarriedForwardFromAnotherReleaseAreAKeyLineOfTheirOwn() throws IOException {
        final Path client = this.file("client.jar", "not a jar");
        final Path analysis = this.file("analysis.jar", "analysis");
        final Path sources = Objects.requireNonNull(
                this.file("sources/p/A.java", "class A {}").getParent());
        final Path profile =
                this.file("profile.properties", "main=p.Main\nentries=p/A#a()V\noptions=cs:ci;" + DUMP + "\n");
        final Path out = this.root.resolve("graph");
        // The graph of the release's own root p/A#b()V.
        new CallGraphWriter()
                .write(
                        out,
                        keyOf(new CallGraphKey.Inputs(
                                client,
                                HandReadTables.release(),
                                List.of(),
                                System.getProperty("java.runtime.version"),
                                Path.of(System.getProperty("java.home")),
                                List.of(new CallGraphKey.Library("g:analysis:1", analysis)),
                                sources,
                                null,
                                "cs:ci;" + DUMP,
                                "p.Main",
                                List.of("p/A#a()V"),
                                List.of("p/A#b()V"),
                                List.of("p/"))));
        final String[] arguments = List.of(
                        "check",
                        out.toString(),
                        this.root.resolve("work").toString(),
                        client.toString(),
                        sources.toString(),
                        profile.toString(),
                        COMMAND,
                        this.file("roots.txt", "p/A#b()V\n").toString(),
                        this.file("scopes.txt", "p/\n").toString(),
                        this.file("server-getter.txt", "").toString(),
                        this.file("client-side-getter.txt", "").toString(),
                        JAVA,
                        "taie|g:analysis:1|" + analysis)
                .toArray(new String[0]);
        CallGraphRun.main(arguments);

        this.file("roots.txt", CarriedRoots.CARRIED_FROM + "26.2\np/A#b()V\n");
        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                .as("the same root carried forward from 26.2: only the origin line differs, so the graph of the"
                        + " release's own roots never stands in for it")
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the call graph graph is not current (roots-carried-from changed); run: " + COMMAND);

        this.file("roots.txt", "p/A#b()V\n" + CarriedRoots.CARRIED_FROM + "26.2\n");
        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                .as("only the first line names the source release")
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(CarriedRoots.CARRIED_FROM + "26.2");
    }

    @Test
    void aCurrentKeySkipsTheRunAndAStaleKeyFailsTheCheckWithTheCommand() throws IOException {
        // The client is no jar: the analysis would fail on it, so a run that returns did not start it.
        final Path client = this.file("client.jar", "not a jar");
        final Path analysis = this.file("analysis.jar", "analysis");
        final Path sources = Objects.requireNonNull(
                this.file("sources/p/A.java", "class A {}").getParent());
        final Path profile =
                this.file("profile.properties", "main=p.Main\nentries=p/A#a()V\noptions=cs:ci;" + DUMP + "\n");
        final Path out = this.root.resolve("graph");
        final List<String> key = keyOf(new CallGraphKey.Inputs(
                client,
                HandReadTables.release(),
                List.of(),
                System.getProperty("java.runtime.version"),
                Path.of(System.getProperty("java.home")),
                List.of(new CallGraphKey.Library("g:analysis:1", analysis)),
                sources,
                null,
                "cs:ci;" + DUMP,
                "p.Main",
                List.of("p/A#a()V"),
                List.of(),
                List.of("p/")));
        new CallGraphWriter().write(out, key);
        final String[] arguments = List.of(
                        "run",
                        out.toString(),
                        this.root.resolve("work").toString(),
                        client.toString(),
                        sources.toString(),
                        profile.toString(),
                        COMMAND,
                        this.file("roots.txt", "").toString(),
                        this.file("scopes.txt", "p/\n").toString(),
                        this.file("server-getter.txt", "").toString(),
                        this.file("client-side-getter.txt", "").toString(),
                        JAVA,
                        "taie|g:analysis:1|" + analysis)
                .toArray(new String[0]);

        CallGraphRun.main(arguments);
        arguments[0] = "check";
        CallGraphRun.main(arguments);

        this.file("profile.properties", "main=p.Main\nentries=p/A#a()V\noptions=cs:ci;only-app:true;" + DUMP + "\n");
        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the call graph graph is not current (options changed); run: " + COMMAND);
    }

    @Test
    void aSolvedGraphAwaitingItsVerifyIsNotSolvedAgain() throws IOException {
        // The client is no jar: the analysis would fail on it, so a run that returns did not start it.
        final Path client = this.file("client.jar", "not a jar");
        final Path analysis = this.file("analysis.jar", "analysis");
        final Path sources = Objects.requireNonNull(
                this.file("sources/p/A.java", "class A {}").getParent());
        final Path profile =
                this.file("profile.properties", "main=p.Main\nentries=p/A#a()V\noptions=cs:ci;" + DUMP + "\n");
        final Path out = this.root.resolve("graph");
        final List<String> key = keyOf(new CallGraphKey.Inputs(
                client,
                HandReadTables.release(),
                List.of(),
                System.getProperty("java.runtime.version"),
                Path.of(System.getProperty("java.home")),
                List.of(new CallGraphKey.Library("g:analysis:1", analysis)),
                sources,
                null,
                "cs:ci;" + DUMP,
                "p.Main",
                List.of("p/A#a()V"),
                List.of(),
                List.of("p/")));
        new CallGraphWriter().writePending(out, key);

        CallGraphRun.main(List.of(
                        "run",
                        out.toString(),
                        this.root.resolve("work").toString(),
                        client.toString(),
                        sources.toString(),
                        profile.toString(),
                        COMMAND,
                        this.file("roots.txt", "").toString(),
                        this.file("scopes.txt", "p/\n").toString(),
                        this.file("server-getter.txt", "").toString(),
                        this.file("client-side-getter.txt", "").toString(),
                        JAVA,
                        "taie|g:analysis:1|" + analysis)
                .toArray(new String[0]));

        assertThat(Files.readAllLines(out.resolve(CallGraphWriter.PENDING_KEY), StandardCharsets.UTF_8))
                .as("the pending key left for the verify step")
                .isEqualTo(key);
        assertThat(out.resolve(CallGraphWriter.KEY)).doesNotExist();
    }

    @Test
    void theServerGetterIsAKeyLineWhenTheOptionsRunTheNoServerPlugin() throws IOException {
        final String options =
                "cs:ci;plugins:[" + CallGraphDump.class.getName() + "," + NoServerPlugin.class.getName() + "]";
        final Path out = this.cachedGraph(options, List.of("server-getter " + GETTER));
        final String[] arguments = this.checkArguments(out, options, GETTER + "\n");

        CallGraphRun.main(arguments);

        this.file("server-getter.txt", OTHER_GETTER + "\n");
        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the call graph graph is not current (server-getter changed); run: " + COMMAND);
    }

    @Test
    void aPremiseWithoutAnOptionIsAKeyLineWhenItsPluginRuns() throws IOException {
        final String options =
                "cs:ci;plugins:[" + CallGraphDump.class.getName() + "," + VarHandlePlugin.class.getName() + "]";
        final Path told =
                this.cachedGraph(options, List.of("java-packages-closed taken", "static-final-own-stores taken"));
        CallGraphRun.main(this.checkArguments(told, options, ""));

        final Path silent = this.cachedGraph(options, List.of("java-packages-closed taken"));
        final String[] arguments = this.checkArguments(silent, options, "");
        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("(static-final-own-stores changed)");
    }

    @Test
    void theServerGetterIsNoKeyLineWhenTheOptionsDoNotRunTheNoServerPlugin() throws IOException {
        final String options = "cs:ci;" + DUMP;
        final Path out = this.cachedGraph(options, List.of());

        CallGraphRun.main(this.checkArguments(out, options, GETTER + "\n"));
        CallGraphRun.main(this.checkArguments(out, options, OTHER_GETTER + "\n"));
        CallGraphRun.main(this.checkArguments(out, options, ""));
    }

    @Test
    void refusesAServerGetterFileOfTwoGetters() throws IOException {
        final String options =
                "cs:ci;plugins:[" + CallGraphDump.class.getName() + "," + NoServerPlugin.class.getName() + "]";
        final Path out = this.cachedGraph(options, List.of("server-getter " + GETTER));
        final String[] arguments = this.checkArguments(out, options, GETTER + "\n" + OTHER_GETTER + "\n");

        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("more than one getter");
    }

    @Test
    void theClientSideGetterIsAKeyLineWhenTheProfileNamesOne() throws IOException {
        final String options = "cs:ci;" + DUMP;
        final Path out = this.cachedGraph(options, List.of("client-side-getter " + CLIENT_SIDE_GETTER));
        final String[] arguments = this.checkArguments(out, options, "");
        this.file("client-side-getter.txt", CLIENT_SIDE_GETTER + "\n");

        CallGraphRun.main(arguments);

        this.file("client-side-getter.txt", "");
        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("the call graph graph is not current (client-side-getter changed); run: " + COMMAND);
    }

    @Test
    void theClientsJavaIsAKeyLineAndAPositiveNumber() throws IOException {
        final String options = "cs:ci;" + DUMP;
        final String[] arguments = this.checkArguments(this.cachedGraph(options, List.of()), options, "");
        final int java = arguments.length - 2;
        assertThat(arguments[java]).isEqualTo(JAVA);

        arguments[java] = Integer.toString(Runtime.version().feature() + 1);
        for (final String mode : List.of("run", "replay", "check")) {
            arguments[0] = mode;
            assertThatThrownBy(() -> CallGraphRun.main(arguments))
                    .as(mode)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("the client's Java is " + arguments[java]);
        }

        for (final String refused : List.of("", "0", "-25", "25.0.5")) {
            arguments[java] = refused;
            assertThatThrownBy(() -> CallGraphRun.main(arguments))
                    .as(refused)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("client's Java");
        }
    }

    @Test
    void eachModeOfTheUnifiedSummariesButOffIsAKeyLine() throws IOException {
        final String options = "cs:ci;" + DUMP;
        final List<String> modes = List.of("", "off", "on");
        for (final String cached : List.of("", "off", "on", "verify")) {
            final String line = cached.isEmpty() || "off".equals(cached) ? "" : "unified-summaries " + cached;
            final Path out = this.cachedGraph(options, line.isEmpty() ? List.of() : List.of(line));
            final String[] arguments = this.checkArguments(out, options, "");
            for (final String mode : modes) {
                final String asked = mode.isEmpty() ? "off" : mode;
                final boolean current = line.isEmpty() ? "off".equals(asked) : asked.equals(cached);
                withUnifiedSummaries(mode, () -> {
                    if (current) {
                        CallGraphRun.main(arguments);
                    } else {
                        assertThatThrownBy(() -> CallGraphRun.main(arguments))
                                .as("a graph of mode '%s' where mode '%s' is asked for", cached, mode)
                                .isInstanceOf(IllegalStateException.class)
                                .hasMessage("the call graph graph is not current (unified-summaries changed); run: "
                                        + COMMAND);
                    }
                });
            }
        }
    }

    @Test
    void aGraphWithoutUnifiedSummariesDoesNotSkipARunWithThem() throws IOException {
        // The client is no jar: the analysis fails on it, so a run that fails there started it.
        final String options = "cs:ci;" + DUMP;
        final Path out = this.cachedGraph(options, List.of());
        final String[] arguments = this.checkArguments(out, options, "");
        arguments[0] = "run";
        withUnifiedSummaries("off", () -> CallGraphRun.main(arguments));
        withUnifiedSummaries(
                "on",
                () -> assertThatThrownBy(() -> CallGraphRun.main(arguments)).isNotNull());
    }

    @Test
    void aRunOnAClientRefusesToVerifyTheUnifiedSummaries() throws IOException {
        final String options = "cs:ci;" + DUMP;
        // A graph of the mode, which without the refusal would be current.
        final Path out = this.cachedGraph(options, List.of("unified-summaries verify"));
        final String[] arguments = this.checkArguments(out, options, "");
        for (final String run : List.of("run", "replay", "check")) {
            arguments[0] = run;
            withUnifiedSummaries(
                    "verify",
                    () -> assertThatThrownBy(() -> CallGraphRun.main(arguments))
                            .as(run)
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessage(UnifiedSummaries.PROPERTY
                                    + "=verify is for tests only; a run on a client takes off or on"));
        }
    }

    @Test
    void anUnknownModeOfTheUnifiedSummariesIsRefusedInEveryMode() throws IOException {
        final String options = "cs:ci;" + DUMP;
        final String[] arguments = this.checkArguments(this.cachedGraph(options, List.of()), options, "");
        for (final String run : List.of("run", "replay", "check")) {
            arguments[0] = run;
            withUnifiedSummaries(
                    "yes",
                    () -> assertThatThrownBy(() -> CallGraphRun.main(arguments))
                            .as(run)
                            .isInstanceOf(IllegalArgumentException.class)
                            .hasMessage("not off, on or verify: " + UnifiedSummaries.PROPERTY + "=yes"));
        }
    }

    /** What a test does under a mode. */
    @FunctionalInterface
    private interface Action {
        void run() throws IOException;
    }

    /** Acts with the mode's system property set, unset for an empty mode. */
    private static void withUnifiedSummaries(final String mode, final Action action) throws IOException {
        if (mode.isEmpty()) {
            System.clearProperty(UnifiedSummaries.PROPERTY);
        } else {
            System.setProperty(UnifiedSummaries.PROPERTY, mode);
        }
        try {
            action.run();
        } finally {
            System.clearProperty(UnifiedSummaries.PROPERTY);
        }
    }

    /** The key a run on a client of this JVM's Java computes for the inputs. */
    private static List<String> keyOf(final CallGraphKey.Inputs inputs) throws IOException {
        final NavigableSet<String> key = new TreeSet<>(CallGraphText.BYTE_ORDER);
        key.addAll(CallGraphKey.compute(inputs));
        key.add("client-java " + JAVA);
        return List.copyOf(key);
    }

    /** A cached graph whose key is that of {@link #checkArguments} with these options, plus the extra lines. */
    private Path cachedGraph(final String options, final List<String> extra) throws IOException {
        final Path client = this.file("client.jar", "not a jar");
        final Path analysis = this.file("analysis.jar", "analysis");
        final Path sources = Objects.requireNonNull(
                this.file("sources/p/A.java", "class A {}").getParent());
        final List<String> key = new ArrayList<>(keyOf(new CallGraphKey.Inputs(
                client,
                HandReadTables.release(),
                List.of(),
                System.getProperty("java.runtime.version"),
                Path.of(System.getProperty("java.home")),
                List.of(new CallGraphKey.Library("g:analysis:1", analysis)),
                sources,
                null,
                options,
                "p.Main",
                List.of(),
                List.of(),
                List.of("p/"))));
        key.addAll(extra);
        final Path out = this.root.resolve("graph");
        new CallGraphWriter().write(out, key);
        return out;
    }

    /** The arguments of a check of the cached graph with these options and this server getter file. */
    private String[] checkArguments(final Path out, final String options, final String getters) throws IOException {
        return List.of(
                        "check",
                        out.toString(),
                        this.root.resolve("work").toString(),
                        this.root.resolve("client.jar").toString(),
                        this.root.resolve("sources/p").toString(),
                        this.file("profile.properties", "main=p.Main\nentries=\noptions=" + options + "\n")
                                .toString(),
                        COMMAND,
                        this.file("roots.txt", "").toString(),
                        this.file("scopes.txt", "p/\n").toString(),
                        this.file("server-getter.txt", getters).toString(),
                        this.file("client-side-getter.txt", "").toString(),
                        JAVA,
                        "taie|g:analysis:1|" + this.root.resolve("analysis.jar"))
                .toArray(new String[0]);
    }

    @Test
    void refusesEntriesWithoutTheEntriesPlugin() {
        assertThatThrownBy(() -> CallGraphRun.analyse(
                        this.root.resolve("out"),
                        this.root.resolve("work"),
                        this.root.resolve("client.jar"),
                        List.of(),
                        "p.Main",
                        List.of("p/A#a()V"),
                        List.of(),
                        List.of(),
                        "cs:ci;" + DUMP,
                        List.of("format 1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(CallGraphEntries.class.getName());
    }

    @Test
    void aProbeTimeLimitIsAPositiveCountOfSecondsOrUnset() {
        assertThat(CallGraphRun.probeSeconds(null)).isEmpty();
        assertThat(CallGraphRun.probeSeconds("900")).hasValue(900);
        for (final String refused : List.of("0", "-5", "15m", "", "true")) {
            assertThatThrownBy(() -> CallGraphRun.probeSeconds(refused))
                    .as(refused)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(CallGraphRun.PROBE_SECONDS);
        }
    }

    @Test
    void aProbeNeverChecksAndNeedsAPositiveTimeLimit() throws IOException {
        final String options = "cs:ci;" + DUMP;
        final String[] arguments = this.checkArguments(this.root.resolve("graph"), options, "");
        System.setProperty(CallGraphRun.PROBE_SECONDS, "60");
        try {
            assertThatThrownBy(() -> CallGraphRun.main(arguments))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("a probe only runs the analysis");
        } finally {
            System.clearProperty(CallGraphRun.PROBE_SECONDS);
        }
        assertThatThrownBy(() -> CallGraphRun.probe(
                        this.root.resolve("out"),
                        this.root.resolve("work"),
                        this.root.resolve("client.jar"),
                        List.of(),
                        "p.Main",
                        List.of(),
                        List.of(),
                        List.of(),
                        options,
                        "",
                        "",
                        List.of("format 1"),
                        0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("positive time limit");
    }

    @Test
    void aProbeRefusesATimeLimitInTheOptions() {
        assertThatThrownBy(() -> CallGraphRun.probe(
                        this.root.resolve("out"),
                        this.root.resolve("work"),
                        this.root.resolve("client.jar"),
                        List.of(),
                        "p.Main",
                        List.of(),
                        List.of(),
                        List.of(),
                        "cs:ci;time-limit:60;" + DUMP,
                        "",
                        "",
                        List.of("format 1"),
                        60))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("time-limit");
    }

    @Test
    void refusesARunWithoutTheDumpPlugin() {
        assertThatThrownBy(() -> this.analyse("cs:ci;plugins:[]"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(CallGraphDump.class.getName());
    }

    @Test
    void aReleaseAddsItsOwnEntriesToTheProfilesEntries() {
        final Properties profile = new Properties();
        profile.setProperty("entries", " p/A#a()V ");
        profile.setProperty("entries.26.4", "p/B#b()V\n  p/C#c()V");
        profile.setProperty("entries.26.3", "p/D#d()V");

        assertThat(CallGraphRun.profileEntries(profile, "26.4")).containsExactly("p/A#a()V", "p/B#b()V", "p/C#c()V");
        assertThat(CallGraphRun.profileEntries(profile, "26.2")).containsExactly("p/A#a()V");
        assertThatThrownBy(() -> CallGraphRun.profileEntries(profile, ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(CallGraphRun.RELEASE);
        profile.remove("entries.26.4");
        profile.remove("entries.26.3");
        assertThat(CallGraphRun.profileEntries(profile, "")).containsExactly("p/A#a()V");
    }

    @Test
    void theAnalysedClientIsTheFoldedCopyUnderTheClientSidePremise() {
        final Path client = Path.of("cache", "client.jar");
        final Path work = Path.of("build", "work");

        assertThat(CallGraphRun.analysedClient(client, work, "p/Level#isClientSide()Z"))
                .as("the jar the analysis reads, which {client} names")
                .isEqualTo(work.resolve(ClientSideFold.JAR));
        assertThat(CallGraphRun.analysedClient(client, work, "")).isEqualTo(client);
    }

    @Test
    void theOptionsNameTheJarsTheAnalysisReadsNotTheirSources() {
        final CallGraphRun.Jars jars = new CallGraphRun.Jars(
                Path.of("work", "multi-release", "0", "client.jar"),
                List.of(Path.of("work", "multi-release", "1", "authlib-9.jar"), Path.of("cache", "other-1.jar")));
        final List<CallGraphKey.Library> coordinates = List.of(
                new CallGraphKey.Library("com.mojang:authlib:9/authlib-9.jar", Path.of("cache", "authlib-9.jar")),
                new CallGraphKey.Library("g:other:1/other-1.jar", Path.of("cache", "other-1.jar")));

        assertThat(jars.analysedOptions(
                        "a:{client}|{lib:com.mojang:authlib}", coordinates, Path.of("work"), "p/L#c()Z"))
                .isEqualTo("a:" + Path.of("work").resolve(ClientSideFold.JAR) + "|"
                        + Path.of("work", "multi-release", "1", "authlib-9.jar"));
        assertThat(jars.analysedOptions("a:{client}", coordinates, Path.of("work"), ""))
                .isEqualTo("a:" + Path.of("work", "multi-release", "0", "client.jar"));
    }
}
