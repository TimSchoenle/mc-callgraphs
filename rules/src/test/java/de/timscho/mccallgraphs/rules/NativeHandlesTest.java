package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A method makes a stub of a handle it is given; its caller looks the handle up by a name. */
class NativeHandlesTest {
    private static final String STUB = "a/Hooks#stub(Ljava/lang/invoke/MethodHandle;)V";
    private static final String MAKES = "a/Hooks#makes()V";
    private static final String RUNS = "a/Hooks#runs(I)V";

    @TempDir
    private Path folder;

    private PlantedResult planted;

    @BeforeEach
    void plant() {
        this.planted = new PlantedResult(this.folder)
                .rows("methods", RUNS + "\treached\t1")
                .method(
                        STUB,
                        "s- this=-1 params=[0] returns=[] numbers=[]",
                        "I 1@1 3 2 1 [0,4,5] java.lang.foreign.Linker#upcallStub (Ljava/lang/Object;)V dispatch")
                .method(
                        MAKES,
                        "s- this=-1 params=[] returns=[] numbers=[]",
                        "V 0@0 5 1 \"runs\"",
                        "Y 1@1 5 2 a.Hooks",
                        "I 2@2 5 3 0 [2,1,9] java.lang.invoke.MethodHandles$Lookup#findStatic (X)Y dispatch",
                        "I 3@3 6 -1 -1 [3] a.Hooks#stub (Ljava/lang/invoke/MethodHandle;)V static")
                .call(MAKES, 3, "static", STUB);
    }

    @Test
    void theFunctionIsFoundByItsNameThroughTheCaller() throws IOException {
        final RuleAnswer answer = NativeHandles.answer(this.planted.write());

        assertThat(answer.code()).isEqualTo(RuleAnswer.DONE);
        assertThat(answer.rows()).containsExactly("M " + STUB, "1@1 call by-function * " + RUNS);
    }

    @Test
    void withoutANameTheFunctionStaysOpen() throws IOException {
        this.planted.change("\"runs\"", "null");

        final RuleAnswer answer = NativeHandles.answer(this.planted.write());

        assertThat(answer.code()).isEqualTo(RuleAnswer.NAMED);
        assertThat(answer.rows()).containsExactly("M " + STUB, "1@1 call by-function * ?");
    }

    @Test
    void whatTheSolverFollowsOrMarksHasNoRow() throws IOException {
        this.planted.call(STUB, 1, "Edge:UpcallPlugin", RUNS);
        assertThat(NativeHandles.answer(this.planted.write()).rows()).isEmpty();
    }

    @Test
    void whatTheSolverMarksHasNoRow() throws IOException {
        this.planted.rows("open", "M " + STUB + " body 1", "1@1 call upcall *");
        assertThat(NativeHandles.answer(this.planted.write()).rows()).isEmpty();
    }

    @Test
    void anEdgeOfAnotherKindDoesNotAnswer() throws IOException {
        this.planted.call(STUB, 1, "virtual", RUNS);
        assertThat(NativeHandles.answer(this.planted.write()).rows()).hasSize(2);
    }
}
