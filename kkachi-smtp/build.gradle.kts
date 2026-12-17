plugins {
    `java-library`
    `java-test-fixtures`
    id("kkachi.java-conventions")
}

dependencies {
    api(project(":kkachi-store"))
    implementation(project(":kkachi-common"))
    testFixturesImplementation(project(":kkachi-common"))
}
