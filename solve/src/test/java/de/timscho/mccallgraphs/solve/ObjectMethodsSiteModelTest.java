package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import de.timscho.mccallgraphs.solve.ObjectMethodsSiteModel.Argument;
import de.timscho.mccallgraphs.solve.ObjectMethodsSiteModel.Call;
import de.timscho.mccallgraphs.solve.ObjectMethodsSiteModel.Method;
import de.timscho.mccallgraphs.solve.ObjectMethodsSiteModel.Refusal;
import de.timscho.mccallgraphs.solve.ObjectMethodsSiteModel.Refused;
import de.timscho.mccallgraphs.solve.ObjectMethodsSiteModel.Shape;
import de.timscho.mccallgraphs.solve.ObjectMethodsSiteModel.Site;
import java.util.List;
import org.junit.jupiter.api.Test;

class ObjectMethodsSiteModelTest {

    private static final Argument RECORD = new Argument(Shape.CLASS_LITERAL, false);
    private static final Argument NAMES = new Argument(Shape.STRING, false);
    private static final Argument REFERENCE_FIELD = new Argument(Shape.FIELD_GETTER, false);
    private static final Argument PRIMITIVE_FIELD = new Argument(Shape.FIELD_GETTER, true);
    private static final Argument REFERENCE_METHOD = new Argument(Shape.METHOD_GETTER, false);
    private static final Argument PRIMITIVE_METHOD = new Argument(Shape.METHOD_GETTER, true);
    private static final List<Argument> COMPONENTS =
            List.of(RECORD, NAMES, REFERENCE_FIELD, PRIMITIVE_FIELD, REFERENCE_METHOD, PRIMITIVE_METHOD);

    @Test
    void toStringCallsReferenceComponentsOnlyAndReturnsAStringWhenTheResultIsKept() {
        assertThat(ObjectMethodsSiteModel.model("toString", 1, true, COMPONENTS))
                .isEqualTo(new Site(
                        Method.TO_STRING,
                        List.of(Call.REFERENCE_TO_STRING, Call.NONE, Call.REFERENCE_TO_STRING, Call.NONE),
                        true));
        assertThat(ObjectMethodsSiteModel.model("toString", 1, false, COMPONENTS))
                .isEqualTo(new Site(
                        Method.TO_STRING,
                        List.of(Call.REFERENCE_TO_STRING, Call.NONE, Call.REFERENCE_TO_STRING, Call.NONE),
                        false));
    }

    @Test
    void hashCodeAndEqualsCallEveryComponent() {
        assertThat(ObjectMethodsSiteModel.model("hashCode", 1, true, COMPONENTS))
                .isEqualTo(new Site(
                        Method.HASH_CODE,
                        List.of(
                                Call.REFERENCE_HASH_CODE,
                                Call.PRIMITIVE_HASH_CODE,
                                Call.REFERENCE_HASH_CODE,
                                Call.PRIMITIVE_HASH_CODE),
                        false));
        assertThat(ObjectMethodsSiteModel.model("equals", 2, true, COMPONENTS))
                .isEqualTo(new Site(
                        Method.EQUALS,
                        List.of(
                                Call.REFERENCE_EQUALS,
                                Call.PRIMITIVE_EQUALS,
                                Call.REFERENCE_EQUALS,
                                Call.PRIMITIVE_EQUALS),
                        false));
    }

    @Test
    void anEmptyRecordCallsNothing() {
        assertThat(ObjectMethodsSiteModel.model("equals", 2, true, List.of(RECORD, NAMES)))
                .isEqualTo(new Site(Method.EQUALS, List.of(), false));
        assertThat(ObjectMethodsSiteModel.model("toString", 1, true, List.of(RECORD, NAMES)))
                .isEqualTo(new Site(Method.TO_STRING, List.of(), true));
    }

    @Test
    void refusesEveryOtherShapeWithItsReason() {
        assertThat(ObjectMethodsSiteModel.model("compareTo", 2, true, COMPONENTS))
                .isEqualTo(new Refused(Refusal.METHOD_NAME));
        assertThat(ObjectMethodsSiteModel.model("equals", 1, true, COMPONENTS))
                .isEqualTo(new Refused(Refusal.ARGUMENT_COUNT));
        assertThat(ObjectMethodsSiteModel.model("hashCode", 2, true, COMPONENTS))
                .isEqualTo(new Refused(Refusal.ARGUMENT_COUNT));
        assertThat(ObjectMethodsSiteModel.model("toString", 1, true, List.of()))
                .isEqualTo(new Refused(Refusal.RECORD_CLASS));
        assertThat(ObjectMethodsSiteModel.model("toString", 1, true, List.of(NAMES, NAMES)))
                .isEqualTo(new Refused(Refusal.RECORD_CLASS));
        assertThat(ObjectMethodsSiteModel.model("toString", 1, true, List.of(RECORD)))
                .isEqualTo(new Refused(Refusal.NAMES));
        assertThat(ObjectMethodsSiteModel.model("toString", 1, true, List.of(RECORD, RECORD)))
                .isEqualTo(new Refused(Refusal.NAMES));
        assertThat(ObjectMethodsSiteModel.model(
                        "toString", 1, true, List.of(RECORD, NAMES, REFERENCE_FIELD, new Argument(Shape.OTHER, false))))
                .isEqualTo(new Refused(Refusal.GETTER));
        assertThat(ObjectMethodsSiteModel.model("toString", 1, true, List.of(RECORD, NAMES, NAMES)))
                .isEqualTo(new Refused(Refusal.GETTER));
    }

    @Test
    void writesEachReasonAsOneToken() {
        assertThat(List.of(Refusal.values()).stream().map(Refusal::text))
                .containsExactly(
                        "method-name", "argument-count", "record-class", "names", "getter", "primitive-helper");
    }
}
