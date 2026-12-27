plugins {
    `java-library`
    alias(libs.plugins.spring.dependency.management)
}

dependencies {
    api(project(":megarepo-core"))
    implementation(project(":megarepo-repository"))
    implementation(project(":megarepo-database"))
    implementation(libs.packageurl.java)
    implementation(project(":megarepo-security"))
    implementation(project(":megarepo-tasks"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.security)
    implementation(libs.commons.codec)
    testImplementation(project(":megarepo-storage"))
    testImplementation(libs.spring.boot.starter.test)
    // Pushes, deletes and the garbage collection keep out of each other's way through row
    // locks, so that has to be tested on a real database.
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.postgresql)
}
