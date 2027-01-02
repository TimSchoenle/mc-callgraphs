plugins {
    id("mccallgraphs.java-conventions")
}

description = "Runs the analysis of one game version."

dependencies {
    // Tai-e's classes carry annotations of its own libraries, which the compiler must be able to read: so the module is
    // compiled against the libraries the run uses.
    implementation(libs.tai.e) {
        attributes { attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME)) }
    }
    // ClientSideFold rewrites the client's classes before the analysis reads them.
    implementation(libs.asm)
    // The start of a run gets the files of the game itself.
    implementation(project(":fetch"))
    // Reads the version files of the game. Tai-e brings it, too.
    implementation(libs.jackson.databind)
}

val sameJackson = tasks.register("sameJackson") {
    description = "Fails when Tai-e asks for another version of Jackson than the version catalog names."
    val module = libs.jackson.databind.get().module.toString()
    val wanted = libs.versions.jackson.get()
    val asked = configurations.runtimeClasspath.flatMap { it.incoming.resolutionResult.rootComponent }.map { root ->
        val seen = linkedSetOf<ResolvedComponentResult>()
        val open = ArrayDeque(listOf(root))
        val versions = sortedSetOf<String>()
        while (open.isNotEmpty()) {
            val component = open.removeFirst()
            if (!seen.add(component)) continue
            component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { dependency ->
                val requested = dependency.requested
                if (requested is ModuleComponentSelector && requested.moduleIdentifier.toString() == module) {
                    // A dependency without a version leaves it to the others.
                    if (requested.version.isNotEmpty()) versions.add("${requested.version} by ${component.id.displayName}")
                }
                open.add(dependency.selected)
            }
        }
        versions.toList()
    }
    inputs.property("asked", asked)
    doLast {
        val others = asked.get().filterNot { it.startsWith("$wanted by ") }
        check(others.isEmpty()) { "The version catalog names Jackson $wanted, but there are also: $others" }
        check(asked.get().size > 1) { "Nothing but this module asks for Jackson; then the version catalog alone decides." }
    }
}

tasks.compileJava { dependsOn(sameJackson) }

val slowTag = "slow"

tasks.withType<Test>().configureEach {
    maxHeapSize = "2g"
    // The version a test is for: the client rows of the fixtures' tables name it (client@fixture).
    systemProperty("mccallgraphs.release", "fixture")
    // The selectors ask the run for this option; empty is off, as in a run that does not name it.
    systemProperty("mccallgraphs.libraryCallbacks", "")
    // GoldenGraphs compares the graphs of every test, or writes them to the directory of this variable.
    systemProperty("junit.jupiter.extensions.autodetection.enabled", "true")
    systemProperty("junit.jupiter.extensions.autodetection.include", "de.timscho.mccallgraphs.solve.testing.*")
    inputs.property("goldenWrite", providers.environmentVariable("MC_CALLGRAPHS_GOLDEN_WRITE").orElse(""))
    // The tests read the module's own sources and the settings of its runs.
    inputs.files(fileTree("src/main/java")).withPropertyName("ownSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("profiles")).withPropertyName("profiles").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("trials")).withPropertyName("trials").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("libraries")).withPropertyName("libraryNotes").withPathSensitivity(PathSensitivity.RELATIVE)
}

tasks.test {
    useJUnitPlatform { excludeTags(slowTag) }
    // A test marked @WindowsLibrary is left out on Linux; the count shows when there are more of them.
    val results = reports.junitXml.outputLocation
    doLast {
        val files = results.get().asFile.listFiles { file -> file.extension == "xml" }.orEmpty()
        val leftOut = files.sumOf { file -> Regex("<skipped").findAll(file.readText()).count() }
        println("tests left out on this system: $leftOut")
    }
}

tasks.register<Test>("slowTest") {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    description = "Solves the test programs and compares their graphs with the recorded ones."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags(slowTag) }
    // -PslowTests=2 runs two at a time. Each may take the heap named above.
    maxParallelForks = providers.gradleProperty("slowTests").map { it.toInt() }.getOrElse(1)
}

// The program of a full run as jars, so that it runs without the build around it:
// java @solve/build/solver/java.args <step> <version> <client|server> <folder>
val commit = providers.exec { commandLine("git", "rev-parse", "HEAD") }.standardOutput.asText.map { it.trim() }
val changes = providers.exec { commandLine("git", "status", "--porcelain") }.standardOutput.asText.map { it.trim() }

tasks.register<Sync>("solver") {
    group = LifecycleBasePlugin.BUILD_GROUP
    description = "Puts the solver's jars and its java.args into build/solver."
    from(tasks.jar, configurations.runtimeClasspath)
    into(layout.buildDirectory.dir("solver"))
    // The task may hold no object of this script: the configuration cache cannot keep one.
    val taie = libs.versions.tai.e.get()
    val arguments = layout.buildDirectory.file("solver/java.args")
    val lines =
        commit.zip(changes) { id, changed ->
            listOf(
                "-Duser.timezone=UTC",
                "-Xmx512m",
                // A graph is made from a commit; changed files have none.
                "-Dmccallgraphs.commit=" + if (changed.isEmpty()) id else "changed",
                "-Dmccallgraphs.taie=" + taie,
                "-Dmccallgraphs.module=solve",
                "-cp",
                "solve/build/solver/*",
                "de.timscho.mccallgraphs.solve.start.SolveCommand",
            )
        }
    inputs.property("lines", lines)
    doLast { arguments.get().asFile.writeText(lines.get().joinToString("\n", postfix = "\n")) }
}

// So that `build`, here and on GitHub, shows a fault of this task before a solve needs it.
tasks.assemble { dependsOn("solver") }
