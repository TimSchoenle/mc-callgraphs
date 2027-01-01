plugins {
    `kotlin-dsl`
}

/** Maps a plugin of the catalog to its marker artifact, so that convention plugins can apply it by id. */
fun pluginArtifact(plugin: Provider<PluginDependency>): Provider<String> =
    plugin.map { "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version.requiredVersion}" }

dependencies {
    implementation(pluginArtifact(libs.plugins.errorprone))
    implementation(pluginArtifact(libs.plugins.spotless))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.assertj)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}
