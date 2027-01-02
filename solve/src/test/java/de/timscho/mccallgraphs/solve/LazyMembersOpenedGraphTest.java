package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.plugin.reflection.LazyMembers;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * Lazy reflection members ({@code reflection-members-lazy:0}) at a JDK call of {@code setAccessible}, under the
 * production profile's hybrid contexts ({@code cs:1-scopeHybrid}, the fixture's driver in the scopes). The fixture lies
 * in a package of the JDK's ({@code sun.}), so its {@code setAccessible} is a call that may open an encapsulated JDK
 * member ({@link VarHandlePlugin#isJdkAccessibleCall}); it opens every method {@code getDeclaredMethods} returns for
 * two JDK classes of handle accessors and calls each reflectively. With lazy members the receiver holds only the
 * placeholders of that call site, one per call context, and the plugin's phase end must read them as their members
 * ({@code VarHandlePlugin#addOpened}): the accessors' coarse {@code Unsafe} accesses then turn on as in the run with
 * eager members, and the two runs write the same call graph. Two lazy runs give each placeholder the same text and
 * export key, built from its call site and call context.
 */
@SlowTest
class LazyMembersOpenedGraphTest {

    private static final String FIXTURE = """
            package sun.fixture;

            import java.lang.reflect.Method;

            final class Crate { Runnable c; }
            final class Leaked implements Runnable { public void run() { } }

            public final class Driver {
                public static void main(String[] args) throws Throwable {
                    Crate crate = new Crate();
                    invokeAll(Class.forName("java.lang.invoke.DirectMethodHandle$Holder"), crate);
                    invokeAll(Class.forName("java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite"), crate);
                    readC(crate);
                    server();
                }

                static void invokeAll(Class<?> type, Crate crate) throws Throwable {
                    for (Method method : type.getDeclaredMethods()) {
                        method.setAccessible(true);
                        method.invoke(null, new Object[] {crate, new Leaked()});
                        method.invoke(null, new Object[] {crate, crate, new Leaked()});
                    }
                }

                static void readC(Crate crate) { crate.c.run(); }

                static Server server() { return null; }

                static final class Server { }
            }
            """;

    private static final String OPTIONS = "cs:1-scopeHybrid;implicit-entries:false;only-app:false;"
            + "handle-invokedynamic:false;reflection-inference:string-constant;reflection-members:true;";
    private static final String LAZY = "reflection-members-lazy:0;";
    private static final String DRIVER = "sun.fixture.Driver";
    private static final List<String> SCOPES = List.of("sun/fixture/Driver");
    private static final List<String> KEY = List.of("client fixture", "format 1");
    private static final String HOLDER = "java.lang.invoke.DirectMethodHandle$Holder";

    @TempDir
    static Path root;

    private static Run eager = Run.EMPTY;
    private static Run second = Run.EMPTY;
    private static Run first = Run.EMPTY;

    /**
     * What one run left: its graph directory, its coarse accesses and, with lazy members, its placeholders, all as
     * texts and flags, so no run's analysed world stays reachable after the next run starts.
     */
    private record Run(
            Path graph,
            List<String> unresolved,
            List<String> placeholderTexts,
            List<String> placeholderKeys,
            List<Boolean> receiverIsPlaceholder,
            boolean jdkReceiver,
            Set<String> receiverMembers,
            List<String> accessors) {

        static final Run EMPTY =
                new Run(Path.of(""), List.of(), List.of(), List.of(), List.of(), false, Set.of(), List.of());
    }

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        eager = run(jar, "eager", "");
        second = run(jar, "second", LAZY);
        first = run(jar, "first", LAZY);
    }

    /**
     * The fixture's {@code setAccessible} is a JDK call, and in the lazy run its receiver holds only placeholders,
     * which stand for the static accessors of {@code DirectMethodHandle$Holder} among other members.
     */
    @Test
    void theJdkSetAccessibleReceivesOnlyPlaceholders() {
        assertThat(first.jdkReceiver()).isTrue();
        assertThat(first.receiverIsPlaceholder()).hasSizeGreaterThan(1).containsOnly(true);
        assertThat(first.accessors()).hasSizeGreaterThan(1);
        assertThat(first.receiverMembers()).containsAll(first.accessors());
        assertThat(eager.receiverIsPlaceholder()).isNotEmpty().containsOnly(false);
    }

    /**
     * The opened accessors' coarse accesses turn on in the eager run (they are recorded as unresolved access sites),
     * and the lazy runs turn on exactly the same sites. (The plugin's counts of the objects and flow edges of the coarse
     * accesses are not compared: a lazy run holds one placeholder where the eager run holds one object per member.)
     */
    @Test
    void theOpenedAccessorsTurnOnAsInTheEagerRun() {
        assertThat(eager.unresolved()).anyMatch(site -> site.startsWith("<" + HOLDER + ":"));
        for (final Run lazy : List.of(first, second)) {
            assertThat(lazy.unresolved()).isEqualTo(eager.unresolved());
        }
    }

    /** Each lazy run writes the eager run's call graph byte for byte. */
    @Test
    void theLazyGraphIsTheEagerGraph() throws IOException {
        final List<Path> eagerFiles = files(eager.graph());
        assertThat(eagerFiles).isNotEmpty();
        for (final Run lazy : List.of(first, second)) {
            assertThat(files(lazy.graph())).isEqualTo(eagerFiles);
            for (final Path file : eagerFiles) {
                assertThat(Files.readAllBytes(lazy.graph().resolve(file)))
                        .as(file.toString())
                        .isEqualTo(Files.readAllBytes(eager.graph().resolve(file)));
            }
        }
    }

    /**
     * Under hybrid contexts the {@code getDeclaredMethods} site has one placeholder per call context of
     * {@code invokeAll}: every placeholder has a text and a key of its own, the texts name the site and the context, and
     * the two lazy runs give the same texts and keys.
     */
    @Test
    void twoHybridRunsGiveThePlaceholdersTheSameTextsAndKeys() {
        assertThat(first.placeholderTexts())
                .doesNotHaveDuplicates()
                .filteredOn(
                        text -> text.contains("sun/fixture/Driver#invokeAll(Ljava/lang/Class;Lsun/fixture/Crate;)V["))
                .hasSizeGreaterThan(1)
                .allMatch(text -> text.matches(".* LazyMembers\\{\\S+\\[\\d+]\\.getDeclaredMethods in \\[site .+]}"));
        assertThat(first.placeholderKeys()).doesNotHaveDuplicates().hasSameSizeAs(first.placeholderTexts());
        assertThat(second.placeholderTexts()).isEqualTo(first.placeholderTexts());
        assertThat(second.placeholderKeys()).isEqualTo(first.placeholderKeys());
    }

    /** The two lazy runs write byte-identical solved exports, placeholders among the receivers, that read back. */
    @Test
    void twoHybridRunsExportThePlaceholdersAlike() throws IOException {
        SolvedExports.assertAlike(first.graph(), second.graph(), KEY);
    }

    private static Run run(final Path jar, final String name, final String lazy) throws IOException {
        final Path out = root.resolve(name);
        CallGraphRun.analyse(
                out,
                root.resolve(name + "-work"),
                jar,
                List.of(),
                DRIVER,
                List.of(),
                List.of(),
                SCOPES,
                lazy + OPTIONS + ObjectMethodsGraphTest.modulePlugins(),
                "sun/fixture/Driver#server()Lsun/fixture/Driver$Server;",
                KEY);
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final VarHandleSites sites = result.getResult(VarHandleSites.KEY);
        final List<Obj> placeholders = result.getCallGraph()
                .reachableMethods()
                .flatMap(method -> method.getIR().getVars().stream())
                .flatMap(variable -> result.getPointsToSet(variable).stream())
                .filter(LazyMembers::isPlaceholder)
                .distinct()
                .toList();
        final Invoke setAccessible = setAccessibleSite();
        final List<Obj> receiverObjects =
                List.copyOf(result.getPointsToSet(((InvokeInstanceExp) setAccessible.getInvokeExp()).getBase()));
        final Set<String> receiverMembers = new HashSet<>();
        receiverObjects.forEach(object ->
                VarHandlePlugin.reflectedMembers(object).forEach(member -> receiverMembers.add(member.getSignature())));
        return new Run(
                out,
                sites.unresolved().stream()
                        .map(LazyMembersOpenedGraphTest::site)
                        .sorted()
                        .toList(),
                placeholders.stream().map(ContextText::object).sorted().toList(),
                placeholders.stream()
                        .map(placeholder -> SolvedExport.objectKey(
                                placeholder, CallGraphDump::key, Invoke::getIndex, ContextText.IR_INDEXES))
                        .sorted()
                        .toList(),
                receiverObjects.stream().map(LazyMembers::isPlaceholder).toList(),
                VarHandlePlugin.isJdkAccessibleCall(setAccessible, setAccessible.getContainer()),
                Set.copyOf(receiverMembers),
                declared(HOLDER).stream()
                        .filter(JMethod::isStatic)
                        .filter(VarHandlePlugin::isEncapsulatedJdkMethod)
                        .map(JMethod::getSignature)
                        .toList());
    }

    private static String site(final Invoke invoke) {
        return invoke.getContainer().getSignature() + "[" + invoke.getIndex() + "]";
    }

    private static Invoke setAccessibleSite() {
        return declared(DRIVER).stream()
                .filter(method -> method.getName().equals("invokeAll"))
                .flatMap(method -> method.getIR().invokes(false))
                .filter(invoke -> invoke.getMethodRef().getName().equals("setAccessible"))
                .findFirst()
                .orElseThrow();
    }

    private static Collection<JMethod> declared(final String type) {
        final JClass found =
                Objects.requireNonNull(World.get().getClassHierarchy().getClass(type), type);
        return found.getDeclaredMethods();
    }

    private static List<Path> files(final Path directory) throws IOException {
        try (Stream<Path> walk = Files.walk(directory)) {
            return walk.filter(Files::isRegularFile)
                    .map(directory::relativize)
                    .sorted()
                    .toList();
        }
    }
}
