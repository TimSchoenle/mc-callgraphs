package de.timscho.mccallgraphs.solve.start;

import java.nio.file.Path;

/**
 * The places in the folder of one run.
 *
 * @param root the folder
 */
record RunFolder(Path root) {

    RunFolder {
        root = root.toAbsolutePath().normalize();
    }

    Path inputs() {
        return this.root.resolve("inputs");
    }

    /** The settings of this run: what the analysis is told. */
    Path start() {
        return this.root.resolve("start");
    }

    Path libraryData() {
        return this.start().resolve("library-data");
    }

    /** The names of the libraries nobody has read, one per line. */
    Path unread() {
        return this.start().resolve("unread-libraries.txt");
    }

    /**
     * The names of all classes in the files the run reads. Not in the start, as the files there go into {@link
     * #recipeFiles}, and that file holds no names of the game.
     */
    Path held() {
        return this.root.resolve("classes-in-files.txt");
    }

    /** The classes the analysis asked for and did not get. */
    Path missing() {
        return this.root.resolve("missing-classes.tsv");
    }

    /**
     * What in the files of the run could write a private field of Java. Not in the start, for the reason given at {@link
     * #held}.
     */
    Path fieldWriters() {
        return this.root.resolve("field-writers.tsv");
    }

    /** The native methods with a parameter no rule of the analysis covers, and why each is harmless. */
    Path natives() {
        return this.root.resolve("natives.tsv");
    }

    Path profile() {
        return this.start().resolve("profile.properties");
    }

    /** The name of the trial; only a run with settings to try has this file. */
    Path trial() {
        return this.start().resolve("trial.txt");
    }

    /** The file with the command of the analysis. */
    Path command() {
        return this.start().resolve("command.txt");
    }

    /** Copies of the libraries as the analysis reads them. */
    Path views() {
        return this.start().resolve("views");
    }

    /** The part of the recipe that is known before the run. */
    Path plan() {
        return this.root.resolve("plan.tsv");
    }

    Path recipe() {
        return this.root.resolve("recipe.tsv");
    }

    /** The files of ours that the recipe names, in one file. */
    Path recipeFiles() {
        return this.root.resolve("recipe-files.zip");
    }

    /** What the checks before the start said. */
    Path report() {
        return this.root.resolve("start.txt");
    }

    Path log() {
        return this.root.resolve("run.log");
    }

    Path collections() {
        return this.root.resolve("gc.log");
    }

    Path memory() {
        return this.root.resolve("memory.tsv");
    }

    Path graph() {
        return this.root.resolve("graph");
    }

    /** The file that exists once the analysis has ended well. */
    Path ended() {
        return this.root.resolve("ended.txt");
    }

    /** The list of the files the run wrote. */
    Path result() {
        return this.root.resolve("result.tsv");
    }

    Path checks() {
        return this.root.resolve("checks.tsv");
    }

    /** What the digest of the flows is made of, a line for each kind of row. */
    Path digest() {
        return this.root.resolve("digest.txt");
    }

    /** Size and checksum of each part of this result, in the form of the version's own file. */
    Path accepted() {
        return this.root.resolve(AcceptedGraph.FILE);
    }

    /** What made the last step end red. */
    Path faults() {
        return this.root.resolve("faults.txt");
    }
}
