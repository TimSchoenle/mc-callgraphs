import de.timscho.mccallgraphs.build.ComposeCheckstyleConfig
import java.util.zip.ZipFile
import net.ltgt.gradle.errorprone.CheckSeverity
import net.ltgt.gradle.errorprone.errorprone

// Applied by every module.
plugins {
    `java-library`
    checkstyle
    id("net.ltgt.errorprone")
    id("com.diffplug.spotless")
}

val catalog = the<VersionCatalogsExtension>().named("libs")

fun library(alias: String) = catalog.findLibrary(alias).orElseThrow()

fun catalogVersion(alias: String): String = catalog.findVersion(alias).orElseThrow().requiredVersion

group = "de.timscho.mccallgraphs"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(catalogVersion("java").toInt())
    }
}

val checkstyleConfig: Configuration = configurations.create("checkstyleConfig") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    compileOnlyApi(library("jspecify"))
    testCompileOnly(library("jspecify"))

    errorprone(library("errorprone-core"))
    errorprone(library("nullaway"))

    // The Checkstyle plugin adds its default tool only when this configuration is empty, and the ruleset fills it.
    checkstyle(library("checkstyle"))
    checkstyle(library("checkstyle-ruleset"))
    checkstyleConfig(library("checkstyle-ruleset"))

    testImplementation(platform(library("junit-bom")))
    testImplementation(library("junit-jupiter"))
    testImplementation(library("assertj"))
    testRuntimeOnly(library("junit-platform-launcher"))
}

val composeCheckstyleConfig = tasks.register<ComposeCheckstyleConfig>("composeCheckstyleConfig") {
    description = "Writes the Checkstyle configuration: the shared ruleset with the filters of this build."
    ruleset.from(checkstyleConfig)
    entry = "checkstyle.xml"
    filters = ComposeCheckstyleConfig.projectFilters()
    destination = layout.buildDirectory.file("checkstyle-config/checkstyle.xml")
}

checkstyle {
    toolVersion = catalogVersion("checkstyle")
    config = resources.text.fromFile(composeCheckstyleConfig.flatMap { it.destination })
    maxWarnings = 0
    isIgnoreFailures = false
}

tasks.withType<Checkstyle>().configureEach {
    dependsOn(composeCheckstyleConfig)
}

spotless {
    lineEndings = com.diffplug.spotless.LineEnding.UNIX
    java {
        target("src/*/java/**/*.java")
        palantirJavaFormat(catalogVersion("palantir-java-format")).formatJavadoc(false)
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release = catalogVersion("java").toInt()
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(
        listOf("-parameters", "-Xlint:all,-processing,-serial", "-Xdoclint:all,-missing", "-Werror"),
    )
    options.errorprone {
        disableWarningsInGeneratedCode = true
        check("NullAway", CheckSeverity.ERROR)
        option("NullAway:OnlyNullMarked", "true")
        option("NullAway:JSpecifyMode", "true")
        option("NullAway:AcknowledgeRestrictiveAnnotations", "true")
        option("NullAway:CheckOptionalEmptiness", "true")
        option("NullAway:HandleTestAssertionLibraries", "true")
        check("ReferenceEquality", CheckSeverity.ERROR)
        check("MissingOverride", CheckSeverity.ERROR)
        check("UnusedVariable", CheckSeverity.ERROR)
        check("UnnecessaryParentheses", CheckSeverity.OFF)
    }
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    jvmArgs("-Duser.timezone=UTC")
}

// The solver's libraries have licences of their own, so no jar of ours holds classes of somebody else (CONTRIBUTING.md).
// These three are our own text, too: they use members that only the solver's own packages see.
val oursInPackagesOfTheSolver = setOf(
    "pascal/taie/analysis/pta/core/cs/selector/KClientHybridSelector",
    "pascal/taie/analysis/pta/core/cs/selector/KScopeHybridSelector",
    "pascal/taie/frontend/java/ir/BytecodeIndexes",
)

tasks.withType<Jar>().configureEach {
    val ours = oursInPackagesOfTheSolver
    doLast {
        val jar = (this as Jar).archiveFile.get().asFile
        val foreign = ZipFile(jar).use { zip ->
            zip.stream().map { it.name }.filter { it.endsWith(".class") && !it.startsWith("de/timscho/mccallgraphs/") }
                .filter { it.removeSuffix(".class").substringBefore('$') !in ours }.toList()
        }
        if (foreign.isNotEmpty()) {
            throw GradleException("${jar.name} holds ${foreign.size} classes of other projects, the first is ${foreign.first()}")
        }
    }
}
