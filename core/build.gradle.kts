plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    // Desktop (Linux, macOS, Windows) runs on the JVM target. Android and iOS
    // targets are added once the platform bindings for the crypto core exist;
    // everything under commonMain is written to compile for them unchanged.
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            api(libs.ktor.client.core)
            implementation(libs.ktor.client.websockets)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmMain.dependencies {
            implementation(libs.jna)
            api(libs.ktor.client.cio)
        }
    }
}

// kotlinx-coroutines-slf4j is pulled in by ktor-client-core only for the
// ResponseObserver plugin (HTTP logging), which the client never installs.
configurations.configureEach {
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-slf4j")
}

// The JVM tests exercise the real quietly-crypto library, so build it first.
val nativeDir = rootProject.layout.projectDirectory.dir("native")
val buildCryptoNative by tasks.registering(Exec::class) {
    group = "build"
    description = "Builds libquietly_crypto with native/build-crypto.sh"
    workingDir = nativeDir.asFile
    commandLine("bash", nativeDir.file("build-crypto.sh").asFile.absolutePath)
}

tasks.named<Test>("jvmTest") {
    dependsOn(buildCryptoNative)
    systemProperty("jna.library.path", nativeDir.dir("build").asFile.absolutePath)
}
