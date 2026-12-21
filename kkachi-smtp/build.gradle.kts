plugins {
    `java-library`
    `java-test-fixtures`
    id("kkachi.java-conventions")
}

dependencies {
    api(project(":kkachi-store"))
    api(project(":kkachi-common")) // SubmissionConfig exposes kkachi.common.Authenticator
    testFixturesImplementation(project(":kkachi-common"))
}
