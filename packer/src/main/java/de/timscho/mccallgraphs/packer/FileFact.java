package de.timscho.mccallgraphs.packer;

/**
 * What is known of a file that was written.
 *
 * @param file its name
 * @param bytes its size
 * @param sha256 its checksum, in hexadecimal digits
 */
public record FileFact(String file, long bytes, String sha256) {}
