package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DeclaredExceptionsTest {
    private static final String STREAM = "de/timscho/mccallgraphs/rules/sample/Stream";

    @TempDir
    private Path folder;

    @Test
    void everyMethodThatDeclaresAnExceptionHasARow() throws IOException {
        final RawResult raw = new PlantedResult(this.folder)
                .type(STREAM, "class", "java/lang/Object")
                .type("java/io/Closeable", "interface", "java/lang/Object")
                .type("a/Missing", "class", "java/lang/Object")
                .write();

        final RuleAnswer answer = DeclaredExceptions.answer(raw, PlantedResult.files(this.folder, STREAM));

        assertThat(answer.code()).isEqualTo(RuleAnswer.DONE);
        assertThat(answer.rows())
                .containsExactly(
                        "java/io/Closeable#close()V\t-\tjava.io.IOException",
                        STREAM + "#read()I\tnative\tjava.io.IOException",
                        STREAM + "#wait(I)I\t-\tjava.io.IOException,java.lang.InterruptedException");
        assertThat(answer.notes()).containsExactly("3 classes, not found 1 [a/Missing]");
    }
}
