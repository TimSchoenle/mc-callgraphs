package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The targets of reflective calls under the client profile's reflection options (string constant inference with the
 * reflective members of a known class): Tai-e with the module's own plugin list on a fixture compiled in the test, only
 * the fixture analysed.
 *
 * <p>The reflective target runs before anything the caller does with the result, and {@code Method#invoke} converts
 * each argument by its runtime object (unboxing, widening), so neither a cast of the result nor the static type of an
 * argument can rule a target out; only the argument count, or the argument objects' runtime types, can, as
 * {@code invoke} refuses a wrong count or an unconvertible argument before it calls. The member arrays of
 * {@code get[Declared][Methods|Constructors|Fields]()} hold every member the JDK returns, and a {@code Field} of such
 * an array or of a constant name moves the objects its {@code get} and {@code set} calls pass.
 *
 * <p>The argument count is the only filter in force, so a target whose parameters cannot take the passed objects stays
 * a target (sound, but wider than the JVM). The comments at the fixture's methods name each such spurious target as
 * recorded in the golden graph; a sound filter by the argument objects' runtime types (planned in the Tai-e fork)
 * removes them, so these tests assert the true targets and the targets of a wrong argument count, never the absence of
 * a target the count admits.
 *
 * <p>A declared methods loop over the JDK's package-private handle field accessors (which the JVM refuses to call from
 * outside {@code java.base}) is covered by {@code EncapsulatedAccessorGraphTest} of the VarHandle model's change; the
 * disabled case here holds the same shape until that change is on this branch.
 */
@SlowTest
class ReflectiveTargetGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.reflect.Constructor;
            import java.lang.reflect.Field;
            import java.lang.reflect.Method;

            final class Target {
                public void plain() { }
                public Object anyValue() { return "value"; }
                public int size() { return 1; }
                public void sideEffect() { }
                public void take(String text) { }
                public void takeLong(long value) { }
                public void pair() { }
                public void pair(Object first, Object second) { }
            }

            final class Listed {
                public void listed() { }
            }

            final class Stored implements Runnable {
                public void run() { }
            }

            final class Box {
                Runnable task;
            }

            final class Declared {
                public void zero() { }
                static void hidden() { }
                public void one(Object value) { }
                public void text(String value) { }
            }

            class Base {
                public void inherited() { }
            }

            interface Greeter {
                default void greet() { }
            }

            final class Child extends Base implements Greeter {
                public void own() { }
                private void secret() { }
            }

            final class Made implements Runnable {
                Made() { }
                Made(String name) { }
                public void run() { }
            }

            final class Held implements Runnable {
                public void run() { }
            }

            final class Holder {
                Runnable task;
            }

            final class KeptTask implements Runnable {
                public void run() { }
            }

            final class Kept {
                Runnable task = new KeptTask();
            }

            final class Escaped {
                static void fromField() { }
                static void fromFieldWithArgument(String text) { }
            }

            final class Members {
                Method[] methods;
            }

            final class Remote {
                public void accept(String text) { }
                public void accept(Integer number) { }
                public void accept(Object first, Object second) { }
            }

            public final class Driver {
                static final class Server { }

                public static void main(String[] args) throws Exception {
                    plain();
                    castResult();
                    boxedResult();
                    laterCast();
                    staticObjectArgument();
                    castConstruction();
                    widenedArgument();
                    argumentCount();
                    fieldSet();
                    declaredMethods();
                    declaredMethodsWithoutArguments();
                    declaredMethodsWithAnArgument();
                    methods();
                    superinterfaceDefault();
                    declaredConstructors();
                    declaredFieldSet();
                    declaredFieldGet();
                    useEscaped(escape());
                    argumentsBuiltElsewhere();
                    server();
                }

                static void plain() throws Exception {
                    Target.class.getMethod("plain").invoke(new Target());
                }

                static String castResult() throws Exception {
                    return (String) Target.class.getMethod("anyValue").invoke(new Target());
                }

                static Integer boxedResult() throws Exception {
                    return (Integer) Target.class.getMethod("size").invoke(new Target());
                }

                static String laterCast() throws Exception {
                    Object result = Target.class.getMethod("sideEffect").invoke(new Target());
                    if (result instanceof String) {
                        return (String) result;
                    }
                    return null;
                }

                static Object text() { return "text"; }

                static void staticObjectArgument() throws Exception {
                    Target.class.getMethod("take", String.class).invoke(new Target(), text());
                }

                static Runnable castConstruction() throws Exception {
                    Class<?> type = Target.class;
                    return (Runnable) type.getDeclaredConstructor().newInstance();
                }

                static void widenedArgument() throws Exception {
                    Target.class.getMethod("takeLong", long.class).invoke(new Target(), Integer.valueOf(1));
                }

                static void argumentCount() throws Exception {
                    Target.class.getMethod("pair").invoke(new Target());
                }

                static void fieldSet() throws Exception {
                    Box box = new Box();
                    Box.class.getDeclaredField("task").set(box, new Stored());
                    box.task.run();
                }

                static void declaredMethods() throws Exception {
                    for (Method method : Listed.class.getDeclaredMethods()) {
                        method.invoke(new Listed());
                    }
                }

                static void declaredMethodsWithoutArguments() throws Exception {
                    for (Method method : Declared.class.getDeclaredMethods()) {
                        method.invoke(new Declared());
                    }
                }

                // Spurious, admitted by the argument count: Declared#text(String) (an Integer reaches no String parameter).
                static void declaredMethodsWithAnArgument() throws Exception {
                    for (Method method : Declared.class.getDeclaredMethods()) {
                        method.invoke(new Declared(), Integer.valueOf(1));
                    }
                }

                // Real targets too: Object's public methods without parameters (getClass, hashCode, notify,
                // notifyAll, toString, wait), which getMethods() returns as well.
                static void methods() throws Exception {
                    for (Method method : Child.class.getMethods()) {
                        method.invoke(new Child());
                    }
                }

                static void superinterfaceDefault() throws Exception {
                    Child.class.getMethod("greet").invoke(new Child());
                }

                static void declaredConstructors() throws Exception {
                    for (Constructor<?> constructor : Made.class.getDeclaredConstructors()) {
                        ((Runnable) constructor.newInstance()).run();
                    }
                }

                static void declaredFieldSet() throws Exception {
                    Holder holder = new Holder();
                    for (Field field : Holder.class.getDeclaredFields()) {
                        field.set(holder, new Held());
                    }
                    holder.task.run();
                }

                static void declaredFieldGet() throws Exception {
                    Kept kept = new Kept();
                    for (Field field : Kept.class.getDeclaredFields()) {
                        ((Runnable) field.get(kept)).run();
                    }
                }

                static Members escape() {
                    Members members = new Members();
                    members.methods = Escaped.class.getDeclaredMethods();
                    return members;
                }

                static void useEscaped(Members members) throws Exception {
                    for (Method method : members.methods) {
                        method.invoke(null);
                    }
                }

                static Object[] arguments() { return new Object[] {"text"}; }

                // Spurious: Remote#accept(Integer), as the lookup by name ignores the parameter types and a String
                // reaches no Integer parameter; Remote#accept(Object, Object), as the count of an array built in
                // another method is unknown at this call, so the argument count filters nothing here.
                static void argumentsBuiltElsewhere() throws Exception {
                    Remote.class.getMethod("accept", String.class).invoke(new Remote(), arguments());
                }

                static Server server() { return null; }
            }
            """;

    /**
     * The JDK's field accessors of method and variable handles, package-private static methods only the JVM's handle
     * linkage calls, invoked through the member arrays of their classes (the shape of a full solve of 26.2).
     */
    private static final String JDK_ACCESSORS = """
            package accessors;

            import java.lang.reflect.Method;

            final class Leaked implements Runnable { public void run() { } }

            final class Crate { Runnable task; }

            public final class Driver {
                static final class Server { }

                public static void main(String[] args) throws Exception {
                    Crate crate = new Crate();
                    invokeAll(Class.forName("java.lang.invoke.DirectMethodHandle$Holder"), crate);
                    invokeAll(Class.forName("java.lang.invoke.VarHandleReferences$FieldInstanceReadWrite"), crate);
                    read(crate);
                    server();
                }

                static void invokeAll(Class<?> type, Crate crate) throws Exception {
                    for (Method method : type.getDeclaredMethods()) {
                        method.setAccessible(true);
                        method.invoke(null, new Object[] {crate, new Leaked()});
                        method.invoke(null, new Object[] {crate, crate, new Leaked()});
                    }
                }

                static void read(Crate crate) { crate.task.run(); }

                static Server server() { return null; }
            }
            """;

    @TempDir
    static Path root;

    /** The graph directory of the disabled JDK accessor case: a field, so that the golden graphs see its graph. */
    @TempDir
    Path accessorRoot;

    private static Map<String, Set<String>> graph = Map.of();

    @BeforeAll
    static void analyse() throws IOException {
        final Path out = root.resolve("graph");
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                FinalProfile.resolve(
                        "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;pfg-transfer-union:true;"
                                + profileReflection()
                                + ObjectMethodsGraphTest.modulePlugins(),
                        jar,
                        root.resolve("work")),
                "fixture/Driver#server()Lfixture/Driver$Server;",
                List.of("client fixture", "format 1"));
        graph = GraphSites.sites(out);
    }

    @Test
    void anUncastResultReachesTheTarget() {
        assertThat(callees("plain()V")).contains("fixture/Target#plain()V");
    }

    @Test
    void aCastOfTheResultDoesNotRuleOutATargetOfAWiderReturnType() {
        assertThat(callees("castResult()Ljava/lang/String;")).contains("fixture/Target#anyValue()Ljava/lang/Object;");
    }

    @Test
    void aCastToTheWrapperDoesNotRuleOutAPrimitiveReturnType() {
        assertThat(callees("boxedResult()Ljava/lang/Integer;")).contains("fixture/Target#size()I");
    }

    @Test
    void aCastOnOnePathDoesNotRuleOutAVoidTarget() {
        assertThat(callees("laterCast()Ljava/lang/String;")).contains("fixture/Target#sideEffect()V");
    }

    @Test
    void anArgumentOfAWiderStaticTypeDoesNotRuleOutTheTarget() {
        assertThat(callees("staticObjectArgument()V")).contains("fixture/Target#take(Ljava/lang/String;)V");
    }

    @Test
    void aCastOfTheNewObjectDoesNotRuleOutTheConstructor() {
        assertThat(callees("castConstruction()Ljava/lang/Runnable;")).contains("fixture/Target#<init>()V");
    }

    @Test
    void aWrapperArgumentReachesAWiderPrimitiveParameter() {
        assertThat(callees("widenedArgument()V")).contains("fixture/Target#takeLong(J)V");
    }

    /** The lookup by name yields both overloads (the parameter types are not read); the count leaves the right one. */
    @Test
    void theArgumentCountRulesOutAnOverloadOfAnotherArity() {
        assertThat(callees("argumentCount()V"))
                .contains("fixture/Target#pair()V")
                .doesNotContain("fixture/Target#pair(Ljava/lang/Object;Ljava/lang/Object;)V");
    }

    @Test
    void anObjectSetThroughAFieldOfAConstantNameReachesTheFieldsReaders() {
        assertThat(callees("fieldSet()V")).contains("fixture/Stored#run()V");
    }

    @Test
    void aMethodOfTheDeclaredMethodsArrayIsATarget() {
        assertThat(callees("declaredMethods()V")).contains("fixture/Listed#listed()V");
    }

    /** A zero-argument call reaches every declared method without parameters, the package-private static one too. */
    @Test
    void everyDeclaredMethodWithoutParametersIsATargetOfACallWithoutArguments() {
        assertThat(callees("declaredMethodsWithoutArguments()V"))
                .contains("fixture/Declared#zero()V", "fixture/Declared#hidden()V")
                .doesNotContain(
                        "fixture/Declared#one(Ljava/lang/Object;)V", "fixture/Declared#text(Ljava/lang/String;)V");
    }

    @Test
    void aDeclaredMethodTakingTheArgumentIsATarget() {
        assertThat(callees("declaredMethodsWithAnArgument()V"))
                .contains("fixture/Declared#one(Ljava/lang/Object;)V")
                .doesNotContain("fixture/Declared#zero()V", "fixture/Declared#hidden()V");
    }

    /** {@code getMethods()} holds the public methods of the class, its superclasses and its superinterfaces. */
    @Test
    void theMethodsArrayHoldsTheOwnInheritedAndDefaultMethods() {
        assertThat(callees("methods()V"))
                .contains("fixture/Child#own()V", "fixture/Base#inherited()V", "fixture/Greeter#greet()V");
    }

    @Test
    void aSuperinterfaceDefaultMethodLookedUpByNameIsATarget() {
        assertThat(callees("superinterfaceDefault()V")).contains("fixture/Greeter#greet()V");
    }

    /** The constructor of the declared constructors array runs, and the object it makes is the receiver of its use. */
    @Test
    void aConstructorOfTheDeclaredConstructorsArrayMakesAnObject() {
        assertThat(callees("declaredConstructors()V"))
                .contains("fixture/Made#<init>()V", "fixture/Made#run()V")
                .doesNotContain("fixture/Made#<init>(Ljava/lang/String;)V");
    }

    @Test
    void anObjectSetThroughADeclaredFieldReachesTheFieldsReaders() {
        assertThat(callees("declaredFieldSet()V")).contains("fixture/Held#run()V");
    }

    @Test
    void anObjectReadThroughADeclaredFieldIsItsValue() {
        assertThat(callees("declaredFieldGet()V")).contains("fixture/KeptTask#run()V");
    }

    @Test
    void aMemberArrayEscapingThroughAFieldKeepsItsMembers() {
        assertThat(callees("useEscaped(Lfixture/Members;)V"))
                .contains("fixture/Escaped#fromField()V")
                .doesNotContain("fixture/Escaped#fromFieldWithArgument(Ljava/lang/String;)V");
    }

    @Test
    void aTargetCalledWithArgumentsBuiltInAnotherMethodIsReached() {
        assertThat(callees("argumentsBuiltElsewhere()V")).contains("fixture/Remote#accept(Ljava/lang/String;)V");
    }

    /**
     * A declared methods loop over JDK classes whose package-private static field accessors only the JVM's handle
     * linkage calls (the shape that grew a full client solve's heap fourfold). The reflective calls reach those
     * accessors (the argument count admits them) and hand every array element to every parameter; the JVM refuses the
     * calls (the classes are not accessible, and {@code setAccessible} from outside {@code java.base} throws), so the
     * coarse {@code Unsafe} model inside the accessors must stay off and the leaked object reach no field. This
     * asserts that result in the graph; the count of the coarse base objects is bounded by
     * {@code EncapsulatedAccessorGraphTest}.
     */
    @Test
    @Disabled("has no golden graph yet; EncapsulatedAccessorGraphTest holds the bound")
    void aDeclaredMethodsLoopOverJdkHandleAccessorsLeaksNoObjectIntoAField() throws IOException {
        final Path out = this.accessorRoot.resolve("graph");
        CallGraphRun.analyse(
                out,
                this.accessorRoot.resolve("work"),
                VarHandleGraphTest.compile(this.accessorRoot.resolve("fixture"), "accessors", JDK_ACCESSORS),
                List.of(),
                "accessors.Driver",
                List.of(),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:false;handle-invokedynamic:false;" + profileReflection()
                        + ObjectMethodsGraphTest.modulePlugins(),
                "accessors/Driver#server()Laccessors/Driver$Server;",
                List.of("client accessors", "format 1"));
        final Map<String, Set<String>> accessors = GraphSites.sites(out);
        assertThat(callees(accessors, "accessors/Driver#invokeAll(Ljava/lang/Class;Laccessors/Crate;)V"))
                .anyMatch(callee -> callee.startsWith("java/lang/invoke/DirectMethodHandle$Holder#fieldAccess"));
        assertThat(callees(accessors, "accessors/Driver#read(Laccessors/Crate;)V"))
                .doesNotContain("accessors/Leaked#run()V");
    }

    /** The reflection options of the client profile ({@code reflection-*}), each followed by its separator. */
    private static String profileReflection() throws IOException {
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        final StringBuilder options = new StringBuilder();
        for (final String option : profile.getProperty("options").split(";", -1)) {
            if (option.startsWith("reflection-")) {
                options.append(option).append(';');
            }
        }
        assertThat(options.toString()).contains("reflection-inference:string-constant;", "reflection-members:true;");
        return options.toString();
    }

    private static Set<String> callees(final String method) {
        return callees(graph, "fixture/Driver#" + method);
    }

    /** The callees of every site of a caller in a graph read by {@link GraphSites#sites}. */
    private static Set<String> callees(final Map<String, Set<String>> sites, final String caller) {
        final Set<String> callees = new TreeSet<>();
        sites.forEach((site, targets) -> {
            if (site.startsWith(caller + " ")) {
                callees.addAll(targets);
            }
        });
        return callees;
    }
}
