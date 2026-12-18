// Modules apply the "kkachi.java-conventions" plugin; see buildSrc.

// Docker two-domain test (spec 11.2). Needs a running Docker engine; not part of build/check.
tasks.register<Exec>("dockerTest") {
    group = "verification"
    description = "Runs two Kkachi servers on an internal Docker network with a fake DNS and checks mail between them."
    dependsOn(":kkachi-server:jar")
    workingDir = rootDir
    commandLine("java", "docker/DockerTest.java")
}
