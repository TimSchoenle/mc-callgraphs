import org.gradle.kotlin.dsl.support.serviceOf

plugins {
    id("mccallgraphs.java-conventions")
    `java-gradle-plugin`
    alias(libs.plugins.plugin.publish)
}

description = "Fetches the call graphs a Gradle build names and checks them."

/** Our other modules stand in no public repository, so the plugin's jar holds them. Libraries of others are fetched as files of their own. */
val ownModules = configurations.create("ownModules") {
    isCanBeConsumed = false
    isCanBeResolved = true
    attributes {
        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage.JAVA_RUNTIME))
        attribute(LibraryElements.LIBRARY_ELEMENTS_ATTRIBUTE, objects.named(LibraryElements.JAR))
    }
}

dependencies {
    compileOnly(project(":store"))
    testImplementation(project(":store"))
    ownModules(project(":store"))
    implementation(libs.xz)
}

fun librariesOfOthers(configuration: Configuration): Provider<Set<String>> =
    configuration.incoming.artifacts.resolvedArtifacts.map { artifacts ->
        artifacts.map { it.id.componentIdentifier }.filterIsInstance<ModuleComponentIdentifier>().map { it.toString() }.toSortedSet()
    }

tasks.jar {
    val archives = serviceOf<ArchiveOperations>()
    val own = ownModules.incoming.artifactView { componentFilter { it is ProjectComponentIdentifier } }.files
    from(own.elements.map { jars -> jars.map { archives.zipTree(it) } }) { exclude("META-INF/MANIFEST.MF") }
    from(rootProject.files("COPYING", "COPYING.LESSER", "THIRD-PARTY-NOTICES.md")) { into("META-INF") }
    duplicatesStrategy = DuplicatesStrategy.FAIL

    // Only what stands here as a dependency is named to those who use the plugin.
    val needed = librariesOfOthers(ownModules)
    val named = librariesOfOthers(configurations.runtimeClasspath.get())
    doLast {
        if (needed.get() != named.get()) {
            throw GradleException("our modules need the libraries ${needed.get()}, the plugin names ${named.get()}")
        }
    }
}

// The tests use the jar as it is handed to others, not the folders of this build.
tasks.pluginUnderTestMetadata {
    pluginClasspath.setFrom(tasks.jar, configurations.runtimeClasspath)
}

gradlePlugin {
    website = "https://github.com/TimSchoenle/mc-callgraphs"
    vcsUrl = "https://github.com/TimSchoenle/mc-callgraphs.git"
    plugins.register("callGraphs") {
        id = "de.timscho.mccallgraphs"
        implementationClass = "de.timscho.mccallgraphs.plugin.CallGraphsPlugin"
        displayName = "Call graphs of Minecraft: Java Edition"
        description = "Fetches the call graph of a game version once, checks every file against the lock file of the build, and hands it to the tasks that read it."
        tags = listOf("call-graph", "static-analysis", "bytecode", "minecraft")
    }
}

// Uploads to the Gradle Plugin Portal. A key left on someone's machine must not be enough: only a job on GitHub that was handed both secrets may go on.
// `--validate-only` ends here as well without them, as the portal itself answers it and wants the key for that.
tasks.publishPlugins {
    val names = listOf("GRADLE_PUBLISH_KEY", "GRADLE_PUBLISH_SECRET", "GITHUB_ACTIONS")
    val handed = names.map { name -> providers.environmentVariable(name).map { it.isNotBlank() }.orElse(false) }
    doFirst {
        val missing = names.filterIndexed { place, _ -> !handed[place].get() }
        if (missing.isNotEmpty()) {
            throw GradleException("only a job on GitHub with the keys of the portal uploads the plugin; missing here: $missing")
        }
    }
}

// It would write the key into a file of this machine.
tasks.login { enabled = false }
