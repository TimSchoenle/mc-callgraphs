package de.timscho.mccallgraphs.solve.testing;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;

/** Marks a test class that solves a program with the analysis. The task {@code test} leaves it out, {@code slowTest} runs it. */
@Documented
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@Tag(SlowTest.TAG)
public @interface SlowTest {

    /** The tag the build selects by. */
    String TAG = "slow";
}
