plugins {
    application
    id("kkachi.java-conventions")
}

dependencies {
    implementation(project(":kkachi-common"))
    implementation(project(":kkachi-store"))
    implementation(project(":kkachi-smtp"))
    implementation(project(":kkachi-pop3"))
    implementation(project(":kkachi-queue"))

    testImplementation(testFixtures(project(":kkachi-smtp")))
    testImplementation(testFixtures(project(":kkachi-pop3")))
    testImplementation(testFixtures(project(":kkachi-queue")))
}

application {
    mainClass = "kkachi.server.Main"
}

// Relative paths in the config resolve against the repo root (spec 6.1).
tasks.named<JavaExec>("run") {
    workingDir = rootDir
}

// Single runnable JAR: bundle the runtime classpath into it.
tasks.jar {
    archiveFileName = "kkachi-server.jar"
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    manifest {
        attributes["Main-Class"] = "kkachi.server.Main"
    }
    dependsOn(configurations.runtimeClasspath)
    from({
        configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) }
    })
}

// Tests run in the module directory; tell them where the repo root (example config) is.
tasks.test {
    systemProperty("kkachi.rootDir", rootDir.absolutePath)
}
