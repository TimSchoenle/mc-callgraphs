import io.github.timschoenle.mccallgraphs.build.CheckCommittedFiles

tasks.withType<CheckCommittedFiles>().configureEach {
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    root = layout.projectDirectory
    privateWords = providers.gradleProperty("privateWords").orElse(providers.environmentVariable("PRIVATE_WORDS"))
}

tasks.register<CheckCommittedFiles>("checkCommittedFiles") {
    description = "Refuses local paths, mail addresses and binary files in the files of the repository."
    beforePublishing = false
}

tasks.register<CheckCommittedFiles>("checkBeforePublishing") {
    description = "The same for what is about to leave this computer: needs the list of private words and reads unpushed history."
    beforePublishing = true
}
