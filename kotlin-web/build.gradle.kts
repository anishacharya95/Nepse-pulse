plugins {
    kotlin("multiplatform") version "2.4.21"
}

// Kotlin/JS runtime artifacts (stdlib and DOM APIs) are published to Maven Central.
repositories {
    mavenCentral()
}

kotlin {
    js {
        browser()
        // Node is used only to run the market-math unit tests (gradle jsNodeTest).
        nodejs()
        binaries.executable()
    }
    sourceSets {
        jsMain.dependencies {
            // Browser APIs are accessed through Kotlin/JS interop.
        }
        jsTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}
