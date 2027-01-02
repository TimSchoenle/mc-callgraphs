plugins {
    id("mccallgraphs.java-conventions")
}

description = "Packs the result of a finished solve into the form that is stored."

dependencies {
    // only for the list of our own words: there is one list, and a person has read it
    implementation(project(":checks"))
    implementation(libs.xz)
}
