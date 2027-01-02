plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.android.library)
}

kotlin {
    // Desktop (Linux, macOS, Windows) runs on the JVM target, Android on its own.
    // Both bind quietly-crypto through JNA, so they share src/jvmCommon. An iOS
    // target needs a cinterop binding of the same C ABI; commonMain is ready for it.
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        // The same database tests run on desktop and, as instrumented tests, on an Android device.
        jvmTest {
            kotlin.srcDir("src/storeTest/kotlin")
        }
        androidInstrumentedTest {
            kotlin.srcDir("src/storeTest/kotlin")
            dependencies {
                implementation(kotlin("test-junit"))
                implementation(libs.androidx.test.runner)
                implementation(libs.androidx.test.junit)
            }
        }
        commonMain.dependencies {
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            api(libs.ktor.client.core)
            implementation(libs.ktor.client.websockets)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmMain {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies {
                implementation(libs.jna)
                implementation(libs.ktor.client.java)
                implementation(libs.sqlite.jdbc)
            }
        }
        jvmTest.dependencies {
            // Android's engine, so that the tests with a server find what it does in another way.
            implementation(libs.ktor.client.okhttp)
            implementation("com.squareup.okhttp3:okhttp") { version { strictly(libs.versions.okhttp.get()) } }
        }
        androidMain {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies {
                // The AAR carries JNA's native dispatch library for each Android ABI.
                implementation("${libs.jna.get()}@aar")
                implementation(libs.ktor.client.okhttp)
                implementation(libs.sqlcipher.android)
                implementation(libs.androidx.sqlite)
                // OkHttp 5.5 needs compileSdk 37 (AGP 9); pin a release that builds with compileSdk 36.
                implementation("com.squareup.okhttp3:okhttp") { version { strictly(libs.versions.okhttp.get()) } }
            }
        }
    }
}

android {
    namespace = "org.quietly.client.core"
    compileSdk = 36
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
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
    // Most of the time they wait for a server, and no class shares anything with another one.
    maxParallelForks = 3
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    dependsOn(buildCryptoNative)
    systemProperty("jna.library.path", nativeDir.dir("build").asFile.absolutePath)
}
