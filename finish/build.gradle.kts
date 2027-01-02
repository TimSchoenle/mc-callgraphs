plugins {
    id("mccallgraphs.java-conventions")
}

description = "Makes the published package of a graph from a finished and checked run."

dependencies {
    implementation(project(":rules"))
    implementation(project(":packer"))
    implementation(project(":checks"))
    // The slow test solves a small program in a process of its own.
    testRuntimeOnly(project(":solve"))
}

val slowTag = "slow"

tasks.withType<Test>().configureEach {
    // The options of a run and the lists of public names stand beside this module.
    inputs.files(fileTree("../solve/profiles")).withPropertyName("profiles").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("../solve/versions/0.1")).withPropertyName("example").withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.test { useJUnitPlatform { excludeTags(slowTag) } }

tasks.register<Test>("slowTest") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Solves a small program, packs its result and makes the graph again."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags(slowTag) }
}

// The program as jars, so that it runs without the build around it: java @finish/build/finish/java.args pack <folder>
// It is no part of the solver, whose jars are named in the key of every graph.
tasks.register<Sync>("finish") {
    group = LifecycleBasePlugin.BUILD_GROUP
    description = "Puts the jars that pack a result and their java.args into build/finish."
    from(tasks.jar, configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("finish"))
    // The task may hold no object of this script: the configuration cache cannot keep one.
    val arguments = layout.buildDirectory.file("finish/java.args")
    val lines =
        listOf(
            "-Duser.timezone=UTC",
            "-Xmx3g",
            "-XX:+UseSerialGC",
            // One of the rules follows objects through fields and calls itself for each step.
            "-Xss16m",
            "-Dmccallgraphs.module=solve",
            "-cp",
            "finish/build/finish/*",
            "de.timscho.mccallgraphs.finish.FinishCommand",
        )
    inputs.property("lines", lines)
    doLast { arguments.get().asFile.writeText(lines.joinToString("\n", postfix = "\n")) }
}

// So that `build`, here and on GitHub, shows a fault of this task before a solve needs it.
tasks.assemble { dependsOn("finish") }
