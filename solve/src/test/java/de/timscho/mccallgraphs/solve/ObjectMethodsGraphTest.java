package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.testing.SlowTest;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Reader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Records' {@code toString}, {@code hashCode} and {@code equals} sites in the call graph: Tai-e with the module's own
 * plugin list on a fixture compiled in the test, every edge read at the bytecode index of the record method's
 * invokedynamic instruction.
 */
@SlowTest
class ObjectMethodsGraphTest {

    private static final String FIXTURE = """
            package fixture;

            interface Shape { int mark(); }

            record Circle(int r) implements Shape {
                @Override public int mark() { return r; }
            }

            final class Square implements Shape {
                @Override public int mark() { return r(); }
                @Override public boolean equals(Object o) { return o instanceof Shape s && s.mark() > 0; }
                @Override public int hashCode() { return r(); }
                @Override public String toString() { return "square"; }
                private static int r() { return 0; }
            }

            final class Triangle implements Shape {
                @Override public int mark() { return hashCode(); }
                @Override public boolean equals(Object o) { return o instanceof Shape s && s.mark() > 0; }
            }

            record Box(Shape shape, int count, long[] data, String label) { }

            record Tag(Shape shape) { }

            record Hole(Shape shape) { }

            record Held(Shape shape) { }

            record Empty() { }

            record Prims(int a, double b) { }

            record Wrapped(Shape shape) {
                @Override public Shape shape() { return new Square(); }
            }

            public final class Driver {
                public static void main(String[] args) { run(); }

                static void run() {
                    Box x = new Box(new Square(), 1, new long[1], "l");
                    Box y = new Box(new Circle(2), 2, null, "m");
                    boolean same = x.equals(y) || new Tag(new Triangle()).equals("text");
                    int hash = x.hashCode() + y.hashCode();
                    int length = x.toString().length() + y.toString().length();
                    boolean blank = new Empty().toString().isEmpty();
                    boolean empty = new Empty().equals(null) || new Empty().hashCode() > 0;
                    int prims = new Prims(1, 2).hashCode();
                    String text = new Prims(3, 4).toString().strip();
                    int wrapped = new Wrapped(new Circle(3)).hashCode();
                    int hole = new Hole(null).hashCode();
                    Runnable task = () -> { };
                    task.run();
                    keep("n" + same + hash + length + blank + empty + prims + text + wrapped + hole);
                }

                static void keep(String text) { }

                static final class Server { }

                static Server server() { return null; }
            }
            """;

    private static final String ODD = "fixture/Odd#odd(Ljava/lang/Object;)Ljava/lang/String;";
    private static final String HANDLE = "fixture/Handle#handle()I";
    static final String BOOTSTRAP = "java/lang/runtime/ObjectMethods#bootstrap";
    /**
     * The server getter the module's plugin list needs ({@link NoServerPlugin}), which every fixture whose driver
     * declares it (never called, its class never allocated) passes.
     */
    static final String SERVER_GETTER = "fixture/Driver#server()Lfixture/Driver$Server;";

    @TempDir
    static Path root;

    private static Path classes = Path.of("");
    private static Map<String, Map<Integer, Set<String>>> graph = Map.of();
    private static List<String> unresolved = List.of();

    @BeforeAll
    static void analyse() throws IOException {
        classes = root.resolve("classes");
        final Path jar = fixtureJar();
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(ODD, HANDLE),
                List.of(),
                List.of(),
                "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;" + modulePlugins(),
                SERVER_GETTER,
                List.of("client fixture", "format 1"));
        graph = sites(out);
        unresolved = Files.readAllLines(out.resolve("unresolved.txt"), StandardCharsets.UTF_8);
        System.out.println("fixture edges: " + edges(graph.keySet()) + ", of the record methods "
                + edges(graph.keySet().stream()
                        .filter(caller -> caller.matches(".*#(toString|hashCode|equals)\\(.*")
                                && !caller.startsWith("fixture/Square#")
                                && !caller.startsWith("fixture/Triangle#"))
                        .toList())
                + ", unresolved rows " + unresolved.size());
    }

    private static long edges(final Collection<String> callers) {
        return callers.stream()
                .flatMap(caller -> graph.getOrDefault(caller, Map.of()).values().stream())
                .mapToLong(Set::size)
                .sum();
    }

    @Test
    void equalsDispatchesOnTheComponentsAndCastsTheOtherRecord() throws IOException {
        assertThat(targets("Box", "equals", "(Ljava/lang/Object;)Z"))
                .as("shape dispatched on its object, the array's identity, the string, the int through eq")
                .containsExactlyInAnyOrder(
                        "fixture/Square#equals(Ljava/lang/Object;)Z",
                        "fixture/Circle#equals(Ljava/lang/Object;)Z",
                        "java/lang/Object#equals(Ljava/lang/Object;)Z",
                        "java/lang/String#equals(Ljava/lang/Object;)Z",
                        "java/lang/runtime/ObjectMethods#eq(II)Z");
        assertThat(graph.get("fixture/Square#equals(Ljava/lang/Object;)Z"))
                .as("the argument is the other record's component")
                .isNotNull()
                .allSatisfy((bci, callees) -> assertThat(callees).contains("fixture/Circle#mark()I"));
        assertThat(targets("Tag", "equals", "(Ljava/lang/Object;)Z"))
                .containsExactly("fixture/Triangle#equals(Ljava/lang/Object;)Z");
        assertThat(graph)
                .as("compared with a string, the cast to the record leaves the argument without objects")
                .doesNotContainKey("fixture/Triangle#equals(Ljava/lang/Object;)Z");
        assertThat(unresolved)
                .anyMatch(row -> row.startsWith("fixture/Triangle#equals(Ljava/lang/Object;)Z\t")
                        && row.endsWith("\tempty\tfixture/Shape#mark"));
    }

    @Test
    void hashCodeDispatchesOnTheComponentsAndHashesPrimitivesByTheirBox() throws IOException {
        assertThat(targets("Box", "hashCode", "()I"))
                .containsExactlyInAnyOrder(
                        "fixture/Square#hashCode()I",
                        "fixture/Circle#hashCode()I",
                        "java/lang/Object#hashCode()I",
                        "java/lang/String#hashCode()I",
                        "java/lang/Integer#hashCode(I)I");
        assertThat(targets("Circle", "hashCode", "()I")).containsExactly("java/lang/Integer#hashCode(I)I");
        assertThat(targets("Prims", "hashCode", "()I"))
                .containsExactlyInAnyOrder("java/lang/Integer#hashCode(I)I", "java/lang/Double#hashCode(D)I");
    }

    @Test
    void toStringCallsReferenceComponentsOnlyAndReturnsAString() throws IOException {
        assertThat(targets("Box", "toString", "()Ljava/lang/String;"))
                .as("no call for the int component")
                .containsExactlyInAnyOrder(
                        "fixture/Square#toString()Ljava/lang/String;",
                        "fixture/Circle#toString()Ljava/lang/String;",
                        "java/lang/Object#toString()Ljava/lang/String;",
                        "java/lang/String#toString()Ljava/lang/String;");
        assertThat(graph)
                .as("a record of primitives only formats them without a call")
                .doesNotContainKeys(
                        "fixture/Prims#toString()Ljava/lang/String;", "fixture/Circle#toString()Ljava/lang/String;");
        assertThat(graph.getOrDefault("fixture/Driver#run()V", Map.of()).values().stream()
                        .flatMap(Set::stream))
                .as("the strings the record methods return are objects the calls on them dispatch on")
                .contains(
                        "java/lang/String#length()I",
                        "java/lang/String#isEmpty()Z",
                        "java/lang/String#strip()Ljava/lang/String;");
    }

    @Test
    void anEmptyRecordCallsNothing() throws IOException {
        assertThat(graph)
                .doesNotContainKeys(
                        "fixture/Empty#toString()Ljava/lang/String;",
                        "fixture/Empty#hashCode()I",
                        "fixture/Empty#equals(Ljava/lang/Object;)Z");
        final List<String> recordMethods = List.of(
                "fixture/Empty#toString()Ljava/lang/String;",
                "fixture/Empty#hashCode()I",
                "fixture/Empty#equals(Ljava/lang/Object;)Z",
                "fixture/Prims#toString()Ljava/lang/String;",
                "fixture/Prims#hashCode()I",
                "fixture/Circle#toString()Ljava/lang/String;",
                "fixture/Circle#hashCode()I",
                "fixture/Circle#equals(Ljava/lang/Object;)Z",
                "fixture/Box#toString()Ljava/lang/String;",
                "fixture/Box#hashCode()I",
                "fixture/Box#equals(Ljava/lang/Object;)Z",
                "fixture/Tag#equals(Ljava/lang/Object;)Z",
                "fixture/Wrapped#hashCode()I");
        assertThat(unresolved)
                .as("nothing of a modelled site is left unresolved; a native callee (the array's identity hash) is"
                        + " listed as any native callee is, and a passage row marks an incomplete library closure"
                        + " behind a site that keeps its edges")
                .noneMatch(row -> recordMethods.contains(row.substring(0, row.indexOf('\t')))
                        && !row.contains("\tnative\t")
                        && !row.contains("\tpassage\t"))
                .contains("fixture/Box#hashCode()I\t" + indyBci("Box", "hashCode")
                        + "\tnative\tjava/lang/Object#hashCode()I");
    }

    @Test
    void theComponentsAreReadFromTheFieldsNotThroughTheAccessors() throws IOException {
        assertThat(targets("Wrapped", "hashCode", "()I"))
                .as("the overriding accessor would return a Square")
                .containsExactly("fixture/Circle#hashCode()I");
        assertThat(graph.values().stream()
                        .flatMap(sites -> sites.values().stream())
                        .flatMap(Set::stream))
                .doesNotContain(
                        "fixture/Wrapped#shape()Lfixture/Shape;",
                        "fixture/Box#shape()Lfixture/Shape;",
                        "fixture/Box#count()I",
                        "fixture/Box#data()[J",
                        "fixture/Box#label()Ljava/lang/String;");
    }

    @Test
    void onlyTheRecordBootstrapIsModelledAndARefusedSiteStaysUnresolvedWithItsReason() {
        assertThat(unresolved.stream().filter(row -> row.contains(BOOTSTRAP)))
                .containsExactly(ODD + "\t1\tindy\t" + BOOTSTRAP + ":record-class");
        assertThat(graph).doesNotContainKey(ODD);
        assertThat(unresolved)
                .as("the concatenation, whose model the analysis placed, and the lambda have their edges (a passage"
                        + " row only marks the library closure behind the site as incomplete)")
                .noneMatch(row ->
                        row.startsWith("fixture/Driver#run()V\t" + concatBci() + "\t") && !row.contains("\tpassage\t"))
                .noneMatch(row -> row.contains("LambdaMetafactory"));
    }

    @Test
    void aGeneratedCallWithoutTargetsIsListedAtItsSite() throws IOException {
        assertThat(graph).doesNotContainKey("fixture/Hole#hashCode()I");
        assertThat(unresolved)
                .as("the null component has no object to call hashCode on")
                .contains("fixture/Hole#hashCode()I\t" + indyBci("Hole", "hashCode")
                        + "\tempty\tjava/lang/Object#hashCode");
    }

    @Test
    void aMethodHandleGetterIsACallOfTheSite() throws IOException {
        assertThat(graph.getOrDefault(HANDLE, Map.of()).get(indyBci("Handle", "handle")))
                .as("the getter the bootstrap calls and the call on its result, both at the invokedynamic instruction")
                .containsExactlyInAnyOrder("fixture/Held#shape()Lfixture/Shape;", "fixture/Circle#hashCode()I");
    }

    /** The callees of a record method, all at its one invokedynamic instruction. */
    private static Set<String> targets(final String record, final String method, final String descriptor)
            throws IOException {
        final Map<Integer, Set<String>> sites =
                graph.getOrDefault("fixture/" + record + "#" + method + descriptor, Map.of());
        assertThat(sites.keySet()).as(record + "#" + method + " sites").containsExactly(indyBci(record, method));
        return sites.getOrDefault(indyBci(record, method), Set.of());
    }

    private static int indyBci(final String owner, final String method) throws IOException {
        final List<Integer> found = indyBcis(owner, method);
        assertThat(found)
                .as(owner + "#" + method + " invokedynamic instructions")
                .hasSize(1);
        return found.get(0);
    }

    private static int concatBci() {
        try {
            final List<Integer> found = indyBcis("Driver", "run");
            assertThat(found).as("the lambda and the concatenation").hasSize(2);
            return found.get(1);
        } catch (final IOException e) {
            throw new IllegalStateException("cannot read the fixture", e);
        }
    }

    private static List<Integer> indyBcis(final String owner, final String method) throws IOException {
        return indyBcis(classes, owner, method);
    }

    /** The bytecode indexes of the invokedynamic instructions of a fixture method. */
    static List<Integer> indyBcis(final Path directory, final String owner, final String method) throws IOException {
        final ClassModel model = ClassFile.of().parse(directory.resolve("fixture/" + owner + ".class"));
        final MethodModel code = model.methods().stream()
                .filter(candidate -> candidate.methodName().equalsString(method))
                .findFirst()
                .orElseThrow();
        final List<Integer> found = new ArrayList<>();
        int bci = 0;
        for (final CodeElement element : code.code().map(CodeModel::elementList).orElseThrow()) {
            if (element instanceof Instruction instruction) {
                if (instruction instanceof InvokeDynamicInstruction) {
                    found.add(bci);
                }
                bci += instruction.sizeInBytes();
            }
        }
        return found;
    }

    /** The plugin list of the module's analysis options. */
    static String modulePlugins() throws IOException {
        for (final String option : moduleOptions().split(";", -1)) {
            if (option.startsWith("plugins:")) {
                return option;
            }
        }
        throw new IllegalStateException("the module's options name no plugins");
    }

    /** The options of the module's own analysis of the client. */
    static String moduleOptions() throws IOException {
        final Properties profile = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("profiles/client.properties"), StandardCharsets.UTF_8)) {
            profile.load(reader);
        }
        return profile.getProperty("options");
    }

    /** Decodes format T into the callees of each caller per bytecode index. */
    static Map<String, Map<Integer, Set<String>>> sites(final Path directory) throws IOException {
        final List<String> names = Files.readAllLines(directory.resolve("names.txt"), StandardCharsets.UTF_8);
        final Map<String, Map<Integer, Set<String>>> result = new HashMap<>();
        for (int shard = 0; shard < 16; shard++) {
            for (final String row : Files.readAllLines(directory.resolve(Integer.toHexString(shard) + ".txt"))) {
                final String[] columns = row.split("\t", -1);
                final Map<Integer, Set<String>> sites =
                        result.computeIfAbsent(names.get(Integer.parseInt(columns[0])), key -> new HashMap<>());
                for (final String site : columns[1].split(";", -1)) {
                    addSite(names, sites, site);
                }
            }
        }
        return result;
    }

    private static void addSite(final List<String> names, final Map<Integer, Set<String>> sites, final String site) {
        final int colon = site.indexOf(':');
        if (colon < 0) {
            // The passages of a site, bci~set, are no direct callees.
            return;
        }
        final Set<String> callees =
                sites.computeIfAbsent(Integer.parseInt(site.substring(0, colon)), key -> new HashSet<>());
        for (final String id : site.substring(colon + 1).split(",", -1)) {
            callees.add(names.get(Integer.parseInt(id)));
        }
    }

    private static Path fixtureJar() throws IOException {
        final Path sources = root.resolve("src/fixture");
        Files.createDirectories(sources);
        final Path driver = Files.writeString(sources.resolve("Driver.java"), FIXTURE, StandardCharsets.UTF_8);
        Files.createDirectories(classes);
        final JavaCompiler compiler = Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "a JDK compiler");
        assertThat(compiler.run(null, null, null, "-g", "-d", classes.toString(), driver.toString()))
                .isZero();
        Files.write(classes.resolve("fixture/Odd.class"), oddClass());
        Files.write(classes.resolve("fixture/Handle.class"), handleClass());
        return jar(classes, root.resolve("fixture.jar"));
    }

    /** Writes every class file under {@code directory} into the jar {@code jar}. */
    static Path jar(final Path directory, final Path jar) throws IOException {
        final List<Path> files = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(directory)) {
            walk.filter(Files::isRegularFile).sorted().forEach(files::add);
        }
        try (OutputStream out = Files.newOutputStream(jar);
                JarOutputStream archive = new JarOutputStream(out)) {
            for (final Path file : files) {
                archive.putNextEntry(
                        new JarEntry(directory.relativize(file).toString().replace('\\', '/')));
                archive.write(Files.readAllBytes(file));
                archive.closeEntry();
            }
        }
        return jar;
    }

    /**
     * A class javac cannot write: {@code static String odd(Object)} whose one invokedynamic instruction is a
     * {@code toString} of the record bootstrap with a string where the record class belongs.
     */
    private static byte[] oddClass() {
        final MethodTypeDesc type = MethodTypeDesc.of(ConstantDescs.CD_String, ConstantDescs.CD_Object);
        return ClassFile.of()
                .build(
                        ClassDesc.of("fixture.Odd"),
                        owner -> owner.withSuperclass(ConstantDescs.CD_Object)
                                .withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL)
                                .withMethodBody(
                                        "odd",
                                        type,
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        code -> code.aload(0)
                                                .invokedynamic(DynamicCallSiteDesc.of(
                                                        bootstrap(), "toString", type, "not a class", ""))
                                                .areturn()));
    }

    /**
     * A class javac cannot write: {@code static int handle()}, whose invokedynamic instruction is a {@code hashCode}
     * of the record bootstrap on a new {@code Held} of a {@code Circle}, with the accessor's method handle as the
     * getter where javac writes the field's.
     */
    private static byte[] handleClass() {
        final ClassDesc held = ClassDesc.of("fixture.Held");
        final ClassDesc shape = ClassDesc.of("fixture.Shape");
        final ClassDesc circle = ClassDesc.of("fixture.Circle");
        final DirectMethodHandleDesc getter =
                MethodHandleDesc.ofMethod(DirectMethodHandleDesc.Kind.VIRTUAL, held, "shape", MethodTypeDesc.of(shape));
        final DynamicCallSiteDesc site = DynamicCallSiteDesc.of(
                bootstrap(), "hashCode", MethodTypeDesc.of(ConstantDescs.CD_int, held), held, "shape", getter);
        return ClassFile.of()
                .build(
                        ClassDesc.of("fixture.Handle"),
                        owner -> owner.withSuperclass(ConstantDescs.CD_Object)
                                .withFlags(AccessFlag.PUBLIC, AccessFlag.FINAL)
                                .withMethodBody(
                                        "handle",
                                        MethodTypeDesc.of(ConstantDescs.CD_int),
                                        ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                                        code -> code.new_(held)
                                                .dup()
                                                .new_(circle)
                                                .dup()
                                                .iconst_3()
                                                .invokespecial(
                                                        circle,
                                                        ConstantDescs.INIT_NAME,
                                                        constructor(ConstantDescs.CD_int))
                                                .invokespecial(held, ConstantDescs.INIT_NAME, constructor(shape))
                                                .invokedynamic(site)
                                                .ireturn()));
    }

    private static MethodTypeDesc constructor(final ClassDesc parameter) {
        return MethodTypeDesc.of(ConstantDescs.CD_void, parameter);
    }

    /** The record bootstrap, {@code java.lang.runtime.ObjectMethods#bootstrap}, as a method handle. */
    static DirectMethodHandleDesc bootstrap() {
        return MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.of("java.lang.runtime.ObjectMethods"),
                "bootstrap",
                bootstrapType());
    }

    /** The record bootstrap's method type. */
    static MethodTypeDesc bootstrapType() {
        return MethodTypeDesc.of(
                ConstantDescs.CD_Object,
                ConstantDescs.CD_MethodHandles_Lookup,
                ConstantDescs.CD_String,
                ClassDesc.of("java.lang.invoke.TypeDescriptor"),
                ConstantDescs.CD_Class,
                ConstantDescs.CD_String,
                ConstantDescs.CD_MethodHandle.arrayType());
    }
}
