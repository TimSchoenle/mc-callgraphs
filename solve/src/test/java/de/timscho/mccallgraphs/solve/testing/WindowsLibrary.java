package de.timscho.mccallgraphs.solve.testing;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Marks a quick test that solves a program together with the Java it runs on. Our graphs are those of a game on Windows,
 * and the solver knows the native methods of Java for Windows only: with the Java of another system it refuses to start.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@EnabledOnOs(value = OS.WINDOWS, disabledReason = "the solver reads the Java library of Windows only")
public @interface WindowsLibrary {}
