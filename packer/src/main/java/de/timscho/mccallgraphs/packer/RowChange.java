package de.timscho.mccallgraphs.packer;

/** What is done with each row of a file, one char for each byte: names into numbers, or back. */
@FunctionalInterface
interface RowChange {

    String of(String row) throws PackException;
}
