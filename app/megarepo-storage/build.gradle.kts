plugins {
    `java-library`
    alias(libs.plugins.spring.dependency.management)
}

dependencies {
    api(project(":megarepo-core"))
    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.commons.codec)
    implementation(platform(libs.aws.sdk.bom))
    implementation(libs.aws.sdk.s3)
    // The HTTP client the SDK uses anyway, to give it the network settings of the instance.
    implementation(libs.aws.sdk.apache5.client)
    implementation(libs.httpclient5)
    testImplementation(libs.spring.boot.starter.test)
    // S3BlobStoreServersTest runs against servers that speak S3.
    testImplementation(libs.testcontainers.junit.jupiter)
}
