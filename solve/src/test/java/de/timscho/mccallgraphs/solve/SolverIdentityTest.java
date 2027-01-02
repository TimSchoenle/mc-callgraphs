package de.timscho.mccallgraphs.solve;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pascal.taie.analysis.pta.core.cs.context.TrieContext;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.solver.Identity;
import pascal.taie.ir.exp.Var;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;

/**
 * The writers compare these objects of Tai-e with {@code equals} and mean the same object. That holds as long as their classes
 * leave {@code equals} as it is; a Tai-e that changes this changes the facts, and has to be looked at first.
 */
final class SolverIdentityTest {
    @ParameterizedTest
    @ValueSource(classes = {Var.class, JMethod.class, JField.class, CSObj.class, TrieContext.class})
    void anObjectOfTheSolverEqualsOnlyItself(final Class<?> type) throws NoSuchMethodException {
        assertEquals(Object.class, type.getMethod("equals", Object.class).getDeclaringClass());
    }

    @ParameterizedTest
    @ValueSource(classes = Identity.class)
    void theTransferThatChangesNothingEqualsOnlyItself(final Class<?> type) throws NoSuchMethodException {
        assertEquals(Enum.class, type.getMethod("equals", Object.class).getDeclaringClass());
    }
}
