package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.analysis.pta.core.heap.Obj;
import pascal.taie.analysis.pta.plugin.reflection.LazyMembers;
import pascal.taie.ir.exp.InvokeInstanceExp;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

/**
 * The run's readers of reflection member objects with Tai-e's lazy members on every call site
 * ({@code reflection-members-lazy:0}): {@link EncapsulatedAccessorGraphTest}'s fixture, whose
 * {@code getDeclaredMethods} result then holds one placeholder object for all methods of a JDK class, analysed twice
 * with the module's own plugin list and the client profile's reflection options. A placeholder stands for its members
 * where the run reads the members of a {@code Method} object ({@link VarHandlePlugin#reflectedMembers}), has a
 * deterministic text and a key of its own in the solved export, and no allocating method, so the liveness of the solved
 * graph treats it as the concrete member objects.
 */
@SlowTest
class LazyMembersGraphTest {

    private static final String LAZY = "reflection-members-lazy:0;";
    private static final List<String> KEY = List.of("client fixture", "format 1");
    private static final String HOLDER = "java.lang.invoke.DirectMethodHandle$Holder";
    private static final String INVOKE_ALL = "invokeAll";

    @TempDir
    static Path root;

    private static Path first = Path.of("");
    private static Path second = Path.of("");

    @BeforeAll
    static void analyse() throws IOException {
        final Path jar =
                VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", EncapsulatedAccessorGraphTest.FIXTURE);
        second = run(jar, "second");
        first = run(jar, "first");
    }

    /**
     * The receiver of the fixture's {@code setAccessible} holds only the placeholder of the {@code getDeclaredMethods}
     * site, and it stands for the methods it reaches, the static accessors of {@code DirectMethodHandle$Holder} among
     * them; the fixture's own objects stand for no member.
     */
    @Test
    void thePlaceholderAtTheSetAccessibleReceiverStandsForTheAccessors() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final Set<Obj> objects = result.getPointsToSet(receiver());
        assertThat(objects).isNotEmpty().allMatch(LazyMembers::isPlaceholder);
        final Set<JMethod> members = new HashSet<>();
        for (final Obj object : objects) {
            members.addAll(VarHandlePlugin.reflectedMembers(object));
        }
        final List<JMethod> accessors = declared(HOLDER).stream()
                .filter(JMethod::isStatic)
                .filter(VarHandlePlugin::isEncapsulatedJdkMethod)
                .toList();
        assertThat(accessors).hasSizeGreaterThan(1);
        assertThat(members).containsAll(accessors);
        final Var crate = invokeAll().getIR().getParam(1);
        assertThat(result.getPointsToSet(crate))
                .isNotEmpty()
                .allMatch(object -> VarHandlePlugin.reflectedMembers(object).isEmpty());
    }

    /**
     * The placeholder's text names its call site, API and call context (here the empty context of {@code cs:ci}), and
     * it has no allocating method, as the concrete member objects have none.
     */
    @Test
    void thePlaceholderHasASiteTextAndNoAllocatingMethod() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        assertThat(result.getPointsToSet(receiver()))
                .singleElement()
                .satisfies(object -> assertThat(object.getContainerMethod()).isEmpty())
                .extracting(ContextText::object, InstanceOfAssertFactories.STRING)
                .matches("mock LazyReflectionMetaObj java\\.lang\\.reflect\\.Method at - LazyMembers\\{"
                        + "fixture/Driver#invokeAll\\(Ljava/lang/Class;Lfixture/Crate;\\)V\\[\\d+]"
                        + "\\.getDeclaredMethods in \\[]}");
    }

    /** Every placeholder of the run has a text and an export key of its own, the JDK's placeholders included. */
    @Test
    void everyPlaceholderHasItsOwnTextAndKey() {
        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final List<Obj> placeholders = result.getCallGraph()
                .reachableMethods()
                .flatMap(method -> method.getIR().getVars().stream())
                .flatMap(variable -> result.getPointsToSet(variable).stream())
                .filter(LazyMembers::isPlaceholder)
                .distinct()
                .toList();
        assertThat(placeholders).hasSizeGreaterThan(1);
        final Set<String> texts = new HashSet<>();
        final Set<String> keys = new HashSet<>();
        for (final Obj placeholder : placeholders) {
            texts.add(ContextText.object(placeholder));
            keys.add(SolvedExport.objectKey(placeholder, CallGraphDump::key, Invoke::getIndex, ContextText.IR_INDEXES));
            assertThat(placeholder.getContainerMethod())
                    .as(placeholder.toString())
                    .isEmpty();
        }
        assertThat(List.of(texts.size(), keys.size())).containsOnly(placeholders.size());
    }

    /** The two runs write byte-identical solved exports, placeholders among the receivers, that read back. */
    @Test
    void twoRunsExportThePlaceholdersAlike() throws IOException {
        SolvedExports.assertAlike(first, second, KEY);
    }

    private static Var receiver() {
        final Invoke site = invokeAll()
                .getIR()
                .invokes(false)
                .filter(invoke -> invoke.getMethodRef().getName().equals("setAccessible"))
                .findFirst()
                .orElseThrow();
        return ((InvokeInstanceExp) site.getInvokeExp()).getBase();
    }

    private static JMethod invokeAll() {
        return declared("fixture.Driver").stream()
                .filter(method -> method.getName().equals(INVOKE_ALL))
                .findFirst()
                .orElseThrow();
    }

    /** The methods a class of the analysed world declares. */
    private static Collection<JMethod> declared(final String className) {
        final JClass type = World.get().getClassHierarchy().getClass(className);
        assertThat(type).as(className).isNotNull();
        return Objects.requireNonNull(type).getDeclaredMethods();
    }

    private static Path run(final Path jar, final String name) throws IOException {
        final Path out = root.resolve(name);
        CallGraphRun.analyse(
                out,
                root.resolve(name + "-work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                LAZY + EncapsulatedAccessorGraphTest.OPTIONS + ObjectMethodsGraphTest.modulePlugins(),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                KEY);
        return out;
    }
}
