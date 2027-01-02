package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One method with three joinings: of a text, of an object with a toString() of its own, of nothing known. */
class JoiningsTest {
    private static final String JOINS = "a/A#joins()V";
    private static final String MAKER = " java/lang/invoke/StringConcatFactory#makeConcatWithConstants"
            + "(Ljava/lang/invoke/MethodHandles$Lookup;)Ljava/lang/invoke/CallSite; makeConcatWithConstants ";

    @TempDir
    private Path folder;

    private PlantedResult planted;

    private static String joining(final int place, final int variable, final String type) {
        return "I " + place + "@" + place + " 9 - - [" + variable + "] dynamic" + MAKER + "(L" + type
                + ";)Ljava/lang/String; text:a";
    }

    @BeforeEach
    void plant() {
        this.planted = new PlantedResult(this.folder)
                .type("b/B", "class", "b/Above")
                .type("b/Above", "class", "java/lang/Object")
                .rows("objects", "b.B\tnew it\t0", "java.lang.Long\tnew it\t0")
                .rows("methods", "b/Above#toString()Ljava/lang/String;\treached\t1")
                .method(
                        JOINS,
                        "- this=-1 params=[] returns=[]",
                        joining(1, 3, "java/lang/String"),
                        joining(2, 4, "java/lang/Object"),
                        joining(3, 5, "java/lang/Object"));
    }

    @Test
    void eachJoiningHasItsAnswer() throws IOException {
        final RuleAnswer answer =
                Joinings.answer(this.planted.holds(JOINS, 4, 0).write());

        assertThat(answer.code()).isEqualTo(RuleAnswer.NAMED);
        assertThat(answer.rows())
                .containsExactly(
                        "dynamic-known\t" + JOINS + "[1@1]\tnothing",
                        "dynamic-known\t" + JOINS + "[2@2]\ttoString b/Above#toString()Ljava/lang/String;",
                        "dynamic-open\t" + JOINS + "[3@3]\tv5 of the type java.lang.Object holds nothing");
    }

    @Test
    void aNumberInAnObjectRunsNothingOfTheProgram() throws IOException {
        this.planted.holds(JOINS, 4, 1).holds(JOINS, 5, 1);

        assertThat(Joinings.answer(this.planted.write()).rows())
                .contains("dynamic-known\t" + JOINS + "[2@2]\tnothing, boxed java.lang.Long")
                .noneMatch(row -> row.startsWith("dynamic-open"));
    }

    @Test
    void aConstantThatIsNoTextIsNotAnswered() throws IOException {
        this.planted.change(
                "1@1 9 - - [3] dynamic" + MAKER + "(Ljava/lang/String;)Ljava/lang/String; text:a",
                "1@1 9 - - [3] dynamic" + MAKER + "(Ljava/lang/String;)Ljava/lang/String; handle:x");

        assertThat(Joinings.answer(this.planted.write()).rows())
                .contains("dynamic-open\t" + JOINS + "[1@1]\ta constant that is no text or number: handle:x");
    }
}
