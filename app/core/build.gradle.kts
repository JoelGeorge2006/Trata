// Pure Kotlin/JVM: domain model, extraction, urgency, read-back, flow, wire mapper.
// No Android imports, so everything here is tested on the laptop JVM.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
    // The packet library (read-only, owned by packet/). Never copy or edit it from app/.
    sourceSets["main"].kotlin.srcDir("../../packet/kotlin/src/main/kotlin")
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.json)
}

tasks.test {
    useJUnitPlatform()
    systemProperty("trata.vectors", rootDir.resolve("../packet/vectors/v1.json").absolutePath)
    testLogging {
        events("passed", "failed", "skipped")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = false
    }
}
