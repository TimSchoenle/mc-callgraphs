package de.timscho.mccallgraphs.solve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Which classes {@link VarHandlePlugin} treats as the JDK's {@code Unsafe} field accessors of core reflection, whose
 * static field base of an unnamed class moves nothing (the reflection model covers their access at the
 * {@code Field} call). Every other class keeps the refusal for a base of an unnamed class.
 */
class ReflectionFieldAccessorTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "jdk.internal.reflect.UnsafeStaticFieldAccessorImpl",
                "jdk.internal.reflect.UnsafeQualifiedStaticFieldAccessorImpl",
                "jdk.internal.reflect.UnsafeStaticObjectFieldAccessorImpl",
                "jdk.internal.reflect.UnsafeQualifiedStaticObjectFieldAccessorImpl"
            })
    void theReflectionPackagesUnsafeFieldAccessorsAreCovered(final String className) {
        assertThat(VarHandlePlugin.isReflectionFieldAccessor(className)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "fixture.Driver",
                "refused.Driver",
                "sun.misc.Unsafe",
                "jdk.internal.misc.Unsafe",
                "jdk.internal.reflect.MethodHandleObjectFieldAccessorImpl",
                "jdk.internal.reflect.UnsafeStaticFieldAccessor",
                "jdk.internal.reflect.inner.UnsafeStaticFieldAccessorImpl",
                "jdk.internal.reflectx.UnsafeStaticFieldAccessorImpl",
                "fixture.jdk.internal.reflect.UnsafeStaticFieldAccessorImpl",
                "UnsafeStaticFieldAccessorImpl"
            })
    void everyOtherClassKeepsTheRefusal(final String className) {
        assertThat(VarHandlePlugin.isReflectionFieldAccessor(className)).isFalse();
    }
}
