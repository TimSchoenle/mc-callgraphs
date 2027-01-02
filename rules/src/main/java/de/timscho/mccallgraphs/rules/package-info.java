/**
 * Rules that read a finished result and add what the solver did not say. They take nothing away: each row is a mark, and
 * a reader decides by it. They read the files of the result and the pinned jars, and nothing of the solver's code.
 */
@NullMarked
package de.timscho.mccallgraphs.rules;

import org.jspecify.annotations.NullMarked;
