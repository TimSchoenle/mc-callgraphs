pluginManagement {
    includeBuild("build-logic")
    repositories {
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        // Our fork of Tai-e: the task `taie` builds it from its pinned commit into this folder.
        exclusiveContent {
            forRepository { maven(rootDir.resolve("build/tai-e")) }
            filter { includeModule("com.github.TimSchoenle", "Tai-e") }
        }
        // For the Checkstyle ruleset, which is built from a public repository.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeModule("com.github.TimSchoenle.actions", "checkstyle-library") }
        }
    }
}

rootProject.name = "mc-callgraphs"

include(
    ":fetch",
    ":reader",
    ":packer",
    ":solve",
    ":checks",
    ":rules",
    ":finish",
    ":store",
    ":gradle-plugin",
    ":cli",
)
