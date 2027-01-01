plugins {
    base
    id("mccallgraphs.repository-checks")
}

// The tests of the build logic run with the build, as no module depends on them.
tasks.check {
    dependsOn("checkCommittedFiles")
    dependsOn(gradle.includedBuild("build-logic").task(":check"))
}
