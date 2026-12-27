plugins {
    `java-library`
    alias(libs.plugins.spring.dependency.management)
}

dependencies {
    implementation(project(":megarepo-core"))
    implementation(project(":megarepo-repository"))
    implementation(project(":megarepo-database"))
    implementation(project(":megarepo-storage"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.data.jpa)
    testImplementation(libs.spring.boot.starter.test)
    // Who gets to run a task is decided by the database, so that has to be tested on one.
    testImplementation(libs.testcontainers.postgresql)
    testRuntimeOnly(libs.postgresql)
}
