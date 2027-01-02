plugins {
    id("mccallgraphs.java-conventions")
}

description = "Rules that read a finished result and add what the solver did not say."

tasks.withType<Test>().configureEach {
    // The name of the rules is tied to their own sources.
    inputs.files(fileTree("src/main/java")).withPropertyName("ownSources").withPathSensitivity(PathSensitivity.RELATIVE)
}
