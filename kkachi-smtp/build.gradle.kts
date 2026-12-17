plugins {
    `java-library`
    id("kkachi.java-conventions")
}

dependencies {
    api(project(":kkachi-store"))
    implementation(project(":kkachi-common"))
}
