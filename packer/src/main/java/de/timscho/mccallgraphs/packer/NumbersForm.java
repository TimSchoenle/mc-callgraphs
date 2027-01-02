package de.timscho.mccallgraphs.packer;

import de.timscho.mccallgraphs.checks.OwnWords;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/**
 * The published form of a graph: numbers that point into the pinned files, without a name, a text or a method body of
 * the game or a library. With the same files at hand the stored graph is made again from it.
 *
 * <p>Nothing is printed. An exception tells the step and counts only; words that had no number stand in {@code
 * leftovers.tsv} in the folder for the work, which is never to be published.
 */
public final class NumbersForm {
    /** The version of the published form. It goes up when an older reader can no longer read the files correctly. */
    public static final int FORMAT = 1;

    /** How a graph lies there that was made again: the one place to change it. The flows are not part of it. */
    private static final StoredFolder.Form MADE_AGAIN = StoredFolder.Form.PLAIN;

    private static final long NANOS_IN_A_MILLI = 1_000_000L;

    private NumbersForm() {}

    /**
     * Writes the published form.
     *
     * @param packed the stored graph
     * @param files the files it was made from
     * @param frontEnd the solver it was made with
     * @param published the folder to write, which must not exist
     * @param work an existing folder for files in between
     * @return the files that were written
     * @throws PackException if it did not end well; then there is no folder
     */
    public static Outcome write(
            final Path packed, final PinnedFiles files, final FrontEnd frontEnd, final Path published, final Path work)
            throws PackException {
        final long begun = System.nanoTime();
        Xz.requirePresent();
        try {
            final List<FileFact> facts = write(
                    packed,
                    JarNames.read(files),
                    OwnWords.read(),
                    new BodyStep(files, frontEnd, work),
                    published,
                    Xz.STRONGEST,
                    work);
            return new Outcome(facts, (System.nanoTime() - begun) / NANOS_IN_A_MILLI);
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "writing the published form", e);
        }
    }

    static List<FileFact> write(
            final Path packed,
            final JarNames names,
            final Set<String> own,
            final BodyStep bodies,
            final Path published,
            final String level,
            final Path work)
            throws IOException, PackException {
        try (NewFolder target = NewFolder.of(published)) {
            final Digests digests = new Digests(List.of());
            final RowNumbers numbers = new RowNumbers(names, own, digests);
            final List<FileFact> facts =
                    new Writer(packed, target.path(), work, numbers, digests, level).write(bodies, names);
            target.finish();
            return facts;
        }
    }

    /**
     * Makes the stored graph again.
     *
     * @param published the published folder
     * @param files the files the graph was made from
     * @param frontEnd the solver it was made with
     * @param packed the folder to write, which must not exist
     * @param work an existing folder for files in between
     * @return the files that were written
     * @throws PackException if it did not end well or a file is not the one that was published; then there is no folder
     */
    public static Outcome rebuild(
            final Path published, final PinnedFiles files, final FrontEnd frontEnd, final Path packed, final Path work)
            throws PackException {
        final long begun = System.nanoTime();
        Xz.requirePresent();
        try {
            // the form is known before the pinned files are read
            new PublishedFolder(published).contents();
            final List<FileFact> facts = rebuild(
                    published, JarNames.read(files), new BodyStep(files, frontEnd, work), packed, MADE_AGAIN, work);
            return new Outcome(facts, (System.nanoTime() - begun) / NANOS_IN_A_MILLI);
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "making the stored graph again", e);
        }
    }

    static List<FileFact> rebuild(
            final Path published,
            final JarNames names,
            final BodyStep bodies,
            final Path packed,
            final StoredFolder.Form form,
            final Path work)
            throws IOException, PackException {
        try (NewFolder target = NewFolder.of(packed)) {
            final PublishedFolder source = new PublishedFolder(published);
            final RowNames rows = new RowNames(names, source.digests());
            final List<FileFact> facts =
                    new Rebuilder(source, target.path(), form, work, rows).rebuild(source.contents(), bodies);
            target.finish();
            return facts;
        }
    }

    /**
     * Writes the published form of the flows of a graph, which are large and go into a folder of their own.
     *
     * @param flows the folder with the flows of the solve
     * @param graph the stored graph of the same run
     * @param files the files it was made from
     * @param published the folder to write, which must not exist
     * @param work an existing folder for the leftovers
     * @return the files that were written
     * @throws PackException if it did not end well; then there is no folder
     */
    public static Outcome writeFlows(
            final Path flows, final Path graph, final PinnedFiles files, final Path published, final Path work)
            throws PackException {
        final long begun = System.nanoTime();
        Xz.requirePresent();
        try {
            final List<FileFact> facts =
                    writeFlows(flows, graph, JarNames.read(files), OwnWords.read(), published, Xz.STRONGEST, work);
            return new Outcome(facts, (System.nanoTime() - begun) / NANOS_IN_A_MILLI);
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "writing the published form of the flows", e);
        }
    }

    static List<FileFact> writeFlows(
            final Path flows,
            final Path graph,
            final JarNames names,
            final Set<String> own,
            final Path published,
            final String level,
            final Path work)
            throws IOException, PackException {
        try (NewFolder target = NewFolder.of(published)) {
            final Digests digests = new Digests(List.of());
            final RowNumbers numbers = new RowNumbers(names, own, digests);
            final List<FileFact> facts =
                    new Writer(flows, target.path(), work, numbers, digests, level).writeFlows(new StoredFolder(graph));
            target.finish();
            return facts;
        }
    }

    /**
     * Makes the flows of a graph again. They stay packed at the lowest level, as they are too large to lie there plain.
     *
     * @param published the published folder of the flows
     * @param graph the stored graph of the same run
     * @param files the files the graph was made from
     * @param flows the folder to write, which must not exist
     * @param work an existing folder for files in between
     * @return the files that were written
     * @throws PackException if it did not end well or a file is not the one that was published; then there is no folder
     */
    public static Outcome rebuildFlows(
            final Path published, final Path graph, final PinnedFiles files, final Path flows, final Path work)
            throws PackException {
        final long begun = System.nanoTime();
        Xz.requirePresent();
        try {
            // the form is known before the pinned files are read
            new PublishedFolder(published).contents();
            final List<FileFact> facts = rebuildFlows(published, graph, JarNames.read(files), flows, work);
            return new Outcome(facts, (System.nanoTime() - begun) / NANOS_IN_A_MILLI);
        } catch (final IOException e) {
            throw new PackException(PackException.Code.IO, "making the flows again", e);
        }
    }

    static List<FileFact> rebuildFlows(
            final Path published, final Path graph, final JarNames names, final Path flows, final Path work)
            throws IOException, PackException {
        try (NewFolder target = NewFolder.of(flows)) {
            final PublishedFolder source = new PublishedFolder(published);
            final RowNames rows = new RowNames(names, source.digests());
            final List<FileFact> facts = new Rebuilder(source, target.path(), StoredFolder.Form.LIGHT, work, rows)
                    .rebuildFlows(source.contents(), new StoredFolder(graph));
            target.finish();
            return facts;
        }
    }

    /** Copies the content of one file from one form to the other. */
    static void copy(
            final String name,
            final InputStream in,
            final OutputStream out,
            final NumberForm from,
            final NumberForm to,
            final RowChange change)
            throws IOException, PackException {
        if (PublishedFolder.isBinary(name)) {
            new NumberFile(in, out, from, to, change).copy(name);
        } else {
            TextFile.copy(in, out, change);
        }
    }
}
