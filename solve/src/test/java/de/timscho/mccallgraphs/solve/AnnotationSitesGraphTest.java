package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import de.timscho.mccallgraphs.solve.testing.WindowsLibrary;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import pascal.taie.World;
import pascal.taie.analysis.pta.PointerAnalysis;
import pascal.taie.analysis.pta.PointerAnalysisResult;
import pascal.taie.language.annotation.Annotation;

/**
 * Two occurrences of one annotation with equal element values are two objects of the analysis (one per annotation
 * instance); the export keys and the context texts name each by the element it is attached to, so the export does not
 * refuse them as two objects with one key.
 */
@WindowsLibrary
final class AnnotationSitesGraphTest {

    private static final String FIXTURE = """
            package fixture;

            import java.lang.annotation.Annotation;
            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;

            public class Driver {
                @Retention(RetentionPolicy.RUNTIME) @interface Tag { }

                @Tag static final class First { }

                @Tag static final class Second { }

                static void one(@Tag int value) { }

                static void two(@Tag int value) { }

                public static void main(String[] args) throws Exception {
                    Annotation tag = args.length > 0
                            ? First.class.getAnnotation(Tag.class)
                            : Second.class.getAnnotation(Tag.class);
                    String name = args.length > 2 ? "one" : "two";
                    Annotation parameterTag = Driver.class.getDeclaredMethod(name, int.class)
                            .getParameterAnnotations()[0][0];
                    Object receiver = args.length > 1 ? tag : args.length > 3 ? parameterTag : new Object();
                    receiver.hashCode();
                }
            }
            """;

    private static final String OPTIONS = "cs:ci;implicit-entries:false;only-app:true;handle-invokedynamic:false;"
            + "reflection-inference:string-constant;"
            + "plugins:[" + CallGraphEntries.class.getName() + "," + CallGraphDump.class.getName() + "]";

    private static final List<String> KEY = List.of("client fixture", "format x");

    @TempDir
    static Path root;

    @Test
    void twoOccurrencesOfOneAnnotationAreExportedAsTwoObjectsNamedByTheirClasses() throws IOException {
        final Path jar = VarHandleGraphTest.compile(root.resolve("fixture"), "fixture", FIXTURE);
        final Path out = root.resolve("graph");
        CallGraphRun.analyse(
                out,
                root.resolve("work"),
                jar,
                List.of(),
                "fixture.Driver",
                List.of(),
                List.of(),
                List.of(),
                OPTIONS,
                KEY);

        final PointerAnalysisResult result = World.get().getResult(PointerAnalysis.ID);
        final List<String> texts = result.getObjects().stream()
                .filter(object -> object.getAllocation() instanceof Annotation)
                .map(ContextText::object)
                .sorted()
                .toList();
        assertThat(texts)
                .containsExactly(
                        "mock AnnotationObj fixture.Driver$Tag at - @fixture.Driver$Tag on class fixture.Driver$First",
                        "mock AnnotationObj fixture.Driver$Tag at - @fixture.Driver$Tag on class fixture.Driver$Second",
                        "mock AnnotationObj fixture.Driver$Tag at - @fixture.Driver$Tag on parameter 0 of "
                                + "fixture/Driver#one(I)V",
                        "mock AnnotationObj fixture.Driver$Tag at - @fixture.Driver$Tag on parameter 0 of "
                                + "fixture/Driver#two(I)V");
        assertThat(SolvedGraphFile.read(SolvedExports.of(out), KEY).objects().descriptors())
                .as("all four annotations are objects of the export: the receivers of the hashCode call")
                .filteredOn("AnnotationObj"::equals)
                .hasSize(4);
        assertThatThrownBy(() -> AnnotationSites.text(new Annotation("fixture.Driver$Tag", Map.of())))
                .as("an annotation that no element of the world holds is refused, not named by its own text")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("attached to no class");
    }
}
