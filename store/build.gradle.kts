plugins {
    id("mccallgraphs.java-conventions")
}

description = "Gets a released graph, checks every file and makes the full graph once."

dependencies {
    implementation(project(":fetch"))
    implementation(project(":packer"))
}
