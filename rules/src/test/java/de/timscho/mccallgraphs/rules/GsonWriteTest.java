package de.timscho.mccallgraphs.rules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The solve lets Gson run the accessors of two records; the program writes one of them only. */
class GsonWriteTest {
    private static final String SITE = GsonCalls.WRITE + "[5@20]";
    private static final String NEW_VALUE = "N 0@0 1 1 de.timscho.mccallgraphs.rules.sample.Values";

    @TempDir
    private Path folder;

    private RuleAnswer answer(final PlantedResult planted) throws IOException {
        return GsonWrite.answer(planted.write(), PlantedResult.files(this.folder, GsonWorld.classes()));
    }

    private PlantedResult plant(final boolean holdsOther) {
        return GsonWorld.plant(this.folder.resolve("raw"), holdsOther);
    }

    private static List<String> ruledOut(final RuleAnswer answer) {
        return answer.rows().stream().filter(row -> !row.startsWith("limit\t")).toList();
    }

    @Test
    void theAccessorOfARecordThatIsNeverWrittenIsRuledOutWithAllItReaches() throws IOException {
        final RuleAnswer answer = this.answer(this.plant(false));

        assertThat(answer.code()).as(answer.notes().toString()).isEqualTo(RuleAnswer.DONE);
        assertThat(answer.rows())
                .containsExactly(
                        "ruled-out-call\t" + SITE + "\t" + GsonWorld.OTHER + "\tgson-write",
                        "ruled-out-call\t" + SITE + "\t" + GsonWorld.BOXES_LONG + "\tgson-write",
                        "ruled-out-call\t" + GsonWorld.OTHER + "[1@1]\t" + GsonWorld.ONLY + "\tgson-write",
                        "ruled-out-method\t" + GsonWorld.ONLY + "\tgson-write",
                        "ruled-out-method\t" + GsonWorld.OTHER + "\tgson-write",
                        "ruled-out-method\t" + GsonWorld.BOXES_LONG + "\tgson-write");
    }

    @Test
    void aListWhoseCodeIsCleanRulesOutWhatItsSetsHold() throws IOException {
        final RuleAnswer answer = this.answer(this.plant(true));

        assertThat(answer.rows()).filteredOn(row -> row.startsWith("limit\t")).hasSize(2);
        assertThat(ruledOut(answer)).hasSize(6);
    }

    @Test
    void aRecordThatCanStandInAListStays() throws IOException {
        final PlantedResult planted = this.plant(true)
                .change("V 3@3 1 2 \"text\"", "N 3@3 1 2 de.timscho.mccallgraphs.rules.sample.Values$Other");

        assertThat(ruledOut(this.answer(planted))).isEmpty();
    }

    @Test
    void aMethodThatIsReachedByAnotherWayStays() throws IOException {
        final PlantedResult planted = this.plant(false).call(GsonWorld.MAIN, 1, "static", GsonWorld.ONLY);

        assertThat(ruledOut(this.answer(planted)))
                .contains("ruled-out-method\t" + GsonWorld.OTHER + "\tgson-write")
                .doesNotContain("ruled-out-method\t" + GsonWorld.ONLY + "\tgson-write");
    }

    @Test
    void aValueOfNoKnownClassStandsTheRuleDown() throws IOException {
        final PlantedResult planted =
                this.plant(false).change(NEW_VALUE, "I 0@0 1 1 -1 [] a.Main#any ()Ljava/lang/Object; static");

        final RuleAnswer answer = this.answer(planted);

        assertThat(answer.code()).isEqualTo(RuleAnswer.STANDS_DOWN);
        assertThat(answer.rows()).singleElement().asString().contains("stands down: a value of the type Object");
    }

    @Test
    void aCallByReflectionThatCouldWriteIsNamed() throws IOException {
        final PlantedResult planted = this.plant(false)
                .method(
                        "a/Any#any()V",
                        "s- this=-1 params=[0,1] returns=[] numbers=[]",
                        "I 1@1 1 -1 0 [1,2] java.lang.reflect.Method#invoke (X)Ljava/lang/Object; dispatch")
                .rows("open", "M a/Any#any()V body 1", "1@1 call reflective *");

        final RuleAnswer answer = this.answer(planted);

        assertThat(answer.code()).isEqualTo(RuleAnswer.NAMED);
        assertThat(answer.notes()).contains("invoke: a/Any#any()V[1@1]");
        assertThat(ruledOut(answer)).hasSize(6);
    }

    @Test
    void aProgramWithoutGsonHasNoRows() throws IOException {
        final RuleAnswer answer = this.answer(new PlantedResult(this.folder.resolve("raw")));

        assertThat(answer.code()).isEqualTo(RuleAnswer.DONE);
        assertThat(answer.rows()).isEmpty();
    }
}
