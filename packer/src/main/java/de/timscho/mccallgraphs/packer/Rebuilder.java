package de.timscho.mccallgraphs.packer;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Makes the files of a stored graph again from the published ones, and compares each with the list of contents. */
final class Rebuilder {
    private final PublishedFolder source;
    private final Path folder;
    private final StoredFolder target;
    private final Path work;
    private final RowNames names;

    Rebuilder(final PublishedFolder source, final Path folder, final Path work, final RowNames names) {
        this.source = source;
        this.folder = folder;
        this.target = new StoredFolder(folder);
        this.work = work;
        this.names = names;
    }

    List<FileFact> rebuild(final PublishedFolder.Contents contents, final BodyStep bodies)
            throws IOException, PackException {
        final List<String> files = new ArrayList<>();
        for (final FileFact fact : contents.files()) {
            files.add(fact.file());
            if (!PublishedFolder.isMade(fact.file())) {
                try (OutputStream out = this.target.create(fact.file())) {
                    requireSame(fact, this.file(fact.file(), out, Limit.published(fact.bytes()), fact.bytes()));
                }
            }
        }
        final Path settings = this.readable(PublishedFolder.SETTINGS);
        this.target.writeKey(new KeyParts(this.source.inputs(), Files.readAllLines(settings)).key());
        bodies.writeBodies(this.folder, this.readable(PublishedFolder.REST));
        for (final FileFact fact : contents.files()) {
            if (PublishedFolder.isMade(fact.file())) {
                requireSame(fact, this.target.fact(fact.file()));
            }
        }
        return this.target.writeList(files, contents.leftOut());
    }

    /** Makes the flows again; they must be of the run of the graph. */
    List<FileFact> rebuildFlows(final PublishedFolder.Contents contents, final StoredFolder graph)
            throws IOException, PackException {
        final List<String> files = new ArrayList<>();
        for (final FileFact fact : contents.files()) {
            files.add(fact.file());
            try (OutputStream out = this.target.create(fact.file())) {
                requireSame(fact, this.file(fact.file(), out, Limit.published(fact.bytes()), fact.bytes()));
            }
        }
        if (files.isEmpty() || !this.target.flows().equals(files)) {
            throw new PackException(PackException.Code.UNKNOWN_FORM, "the folder holds other files than flows");
        }
        Writer.requireSameRun(graph, this.target, files);
        return this.target.writeList(files, contents.leftOut());
    }

    /** Writes a file that is no part of the stored graph into the folder for the work. */
    private Path readable(final String name) throws IOException, PackException {
        final Path path = this.work.resolve(name);
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(path))) {
            this.file(name, out, Limit.UNLISTED, Limit.UNLISTED);
        }
        return path;
    }

    /** Makes one file; refused as soon as the published one or the one that is made has more bytes than given here. */
    private FileFact file(final String name, final OutputStream made, final long longestIn, final long longestOut)
            throws IOException, PackException {
        final Checked out = new Checked(Limit.of(made, longestOut));
        try (InputStream in = Limit.of(Unpacker.open(this.source.path(name)), longestIn)) {
            NumbersForm.copy(name, in, out, NumberForm.PUBLISHED, NumberForm.STORED, this.names::read);
        } catch (final Limit.PassedException e) {
            throw new PackException(
                    PackException.Code.CONTENT_DIFFERS, "the file " + name + " is longer than the published one", e);
        }
        out.flush();
        return out.fact(name);
    }

    private static void requireSame(final FileFact wanted, final FileFact made) throws PackException {
        if (!wanted.equals(made)) {
            throw new PackException(
                    PackException.Code.CONTENT_DIFFERS, "the file " + wanted.file() + " is not the published one");
        }
    }
}
