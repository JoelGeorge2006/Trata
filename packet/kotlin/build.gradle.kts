// JVM build for the Trata packet Kotlin library: only used to run the shared vectors.
// The Android app does NOT depend on this build. It adds src/main/kotlin as a srcDir.
plugins {
    kotlin("jvm") version "2.2.20"
}

repositories {
    mavenCentral()
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    testImplementation("org.json:json:20240303")
}

tasks.test {
    useJUnitPlatform()
    systemProperty("trata.vectors", rootDir.resolve("../vectors/v1.json").absolutePath)
    inputs.file(rootDir.resolve("../vectors/v1.json"))
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
