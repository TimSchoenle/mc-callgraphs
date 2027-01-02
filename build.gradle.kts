plugins {
    base
    id("mccallgraphs.repository-checks")
}

// The tests of the build logic run with the build, as no module depends on them.
tasks.check {
    dependsOn("checkCommittedFiles")
    dependsOn(gradle.includedBuild("build-logic").task(":check"))
}

// Our fork of Tai-e, built here from the commit the version catalog names. Needed once after a checkout and after a change of that commit.
tasks.register<de.timscho.mccallgraphs.build.BuildTaie>("taie") {
    group = LifecycleBasePlugin.BUILD_GROUP
    description = "Builds our fork of Tai-e from its pinned commit."
    repository = providers.gradleProperty("taieRepository").orElse("https://github.com/TimSchoenle/Tai-e.git")
    commit = libs.versions.tai.e
    java = providers.environmentVariable("TAIE_JAVA")
    target = layout.buildDirectory.dir("tai-e")
    sources = layout.buildDirectory.dir("tai-e-sources")
}
