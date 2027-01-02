package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One method with a call of another, a load of a field, and three handlers around both. */
class JvmExceptionsTest {
    private static final String READS = "a/A#reads(La/B;)V";
    private static final String OPEN = "a/B#open()V";
    private static final String DECLARED = OPEN + "\tnative\tjava.io.IOException";

    @TempDir
    private Path folder;

    private PlantedResult planted;

    @BeforeEach
    void plant() {
        this.planted = new PlantedResult(this.folder)
                .type("java/lang/Throwable", "class", "java/lang/Object")
                .type("java/lang/Exception", "class", "java/lang/Throwable")
                .type("java/lang/RuntimeException", "class", "java/lang/Exception")
                .type("java/lang/NullPointerException", "class", "java/lang/RuntimeException")
                .type("java/io/IOException", "class", "java/lang/Exception")
                .type("a/B", "class", "java/lang/Object")
                .rows("fields", "a/B#text:Ljava/lang/String; -")
                .rows("open", "M " + OPEN + " native")
                .rows("methods", OPEN + "\treached-native\t1")
                .method(
                        READS,
                        "i- this=0 params=[1] returns=[] numbers=[]",
                        "I 1@1 5 -1 1 [] a.B#open ()V dispatch",
                        "L 2@4 6 0 1 2",
                        "C 3@8 7 3",
                        "C 4@9 8 4",
                        "C 5@10 9 5",
                        "H 1 3 3 java.io.IOException",
                        "H 1 3 4 java.lang.NullPointerException",
                        "H 1 3 5 a.Never")
                .call(READS, 1, "virtual", OPEN);
    }

    private List<String> rows(final String... declared) throws IOException {
        return JvmExceptions.answer(this.planted.write(), List.of(declared)).rows();
    }

    @Test
    void aHandlerGetsWhatTheJvmAndNativeCodeThrow() throws IOException {
        assertThat(this.rows(DECLARED))
                .containsExactly(
                        "M " + READS,
                        "3@8 value caught-more * java.io.IOException",
                        "4@9 value caught-more * NullPointerException,java.lang.NullPointerException");
    }

    @Test
    void aNativeMethodThatDeclaresNothingThrowsNoCheckedException() throws IOException {
        assertThat(this.rows())
                .containsExactly(
                        "M " + READS, "4@9 value caught-more * NullPointerException,java.lang.NullPointerException");
    }

    @Test
    void aCallThatIsNotKnownCanReachEveryNativeMethod() throws IOException {
        final String other = "a/B#other()V";
        this.planted
                .rows("methods", other + "\treached\t1")
                .change("a.B#open ()V dispatch", "a.B#other ()V dispatch")
                .rows("open", "M " + READS + " body 1", "1@1 call open *");

        assertThat(this.rows(DECLARED, other + "\t-\tjava.io.IOException"))
                .contains("3@8 value caught-more * java.io.IOException");
    }

    @Test
    void withoutACallOnlyTheJvmThrows() throws IOException {
        this.planted.change("I 1@1 5 -1 1 [] a.B#open ()V dispatch", "V 1@1 5 9 null");

        assertThat(this.rows(DECLARED)).containsExactly("M " + READS, "4@9 value caught-more * NullPointerException");
    }

    @Test
    void theObjectOfTheMethodItselfIsNeverNull() throws IOException {
        this.planted
                .change("I 1@1 5 -1 1 [] a.B#open ()V dispatch", "V 1@1 5 9 null")
                .change("L 2@4 6 0 1 2", "L 2@4 6 0 0 2");

        assertThat(this.rows(DECLARED)).isEmpty();
    }
}
