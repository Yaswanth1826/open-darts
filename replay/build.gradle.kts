import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Runs the real core vision code (and the core tests) on a plain JDK 11+, without the Android plugin, for the chronological tracker replay.
plugins {
    id("org.jetbrains.kotlin.multiplatform") version "2.2.21"
}

kotlin {
    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }
    sourceSets {
        commonMain { kotlin.srcDir("../core/src/commonMain/kotlin") }
        commonTest {
            kotlin.srcDir("../core/src/commonTest/kotlin")
            dependencies { implementation(kotlin("test")) }
        }
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("replay.dir", System.getProperty("replay.dir") ?: "")
    systemProperty("replay.out", System.getProperty("replay.out") ?: "")
    systemProperty("replay.mode", System.getProperty("replay.mode") ?: "")
    systemProperty("replay.expand", System.getProperty("replay.expand") ?: "1")
    jvmArgs("-Xmx3g")
    testLogging { events("failed"); showStandardStreams = true }
}
