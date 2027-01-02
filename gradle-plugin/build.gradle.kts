plugins {
    id("mccallgraphs.java-conventions")
    `java-gradle-plugin`
}

description = "Fetches the call graphs a Gradle build names and checks them."

dependencies { implementation(project(":store")) }

gradlePlugin {
    plugins.register("callGraphs") {
        id = "de.timscho.mccallgraphs"
        implementationClass = "de.timscho.mccallgraphs.plugin.CallGraphsPlugin"
    }
}
