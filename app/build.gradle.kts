import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val quietlyDev = providers.gradleProperty("quietlyDev").isPresent

kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":core"))
            implementation(project(":ui"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.zxing.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        // Everything between the screens and the protocol is the same on phones and computers.
        androidMain {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies {
                implementation(libs.androidx.activity.compose)
                implementation(libs.androidx.core) // FileProvider
                implementation(libs.camera.camera2)
                implementation(libs.camera.lifecycle)
                implementation(libs.camera.view)
                implementation(libs.unifiedpush)
            }
        }
        androidInstrumentedTest.dependencies {
            implementation(libs.androidx.test.runner)
            implementation(libs.androidx.test.junit)
            implementation(libs.androidx.test.uiautomator)
        }
        val desktopMain by getting {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
                runtimeOnly(libs.slf4j.nop)
                // ./gradlew :app:packageDeb -PquietlyDev makes a development package that may use http://localhost.
                if (quietlyDev) runtimeOnly(project(":dev-http"))
            }
        }
    }
}

android {
    namespace = "org.quietly.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "org.quietly.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // As the phone sees it, for example http://localhost:8080 after "adb reverse tcp:8080 tcp:8080".
        System.getenv("QUIETLY_PHONE_SERVER")?.let { testInstrumentationRunnerArguments["server"] = it }
    }
    // The Kotlin plugin takes sources and resources from src/androidDebug, and leaves out the manifest.
    sourceSets["debug"].manifest.srcFile("src/androidDebug/AndroidManifest.xml")
    sourceSets["main"].jniLibs.srcDir(rootProject.layout.projectDirectory.dir("native/build/android"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        release {
            isMinifyEnabled = false
        }
        debug {
            applicationIdSuffix = ".debug" // installs next to a release build
            versionNameSuffix = "-test"
        }
    }
    packaging {
        jniLibs { useLegacyPackaging = false }
    }
}

// libquietly_crypto for each Android ABI, cross-compiled with the NDK.
val buildCryptoAndroid by tasks.registering(Exec::class) {
    group = "build"
    description = "Builds libquietly_crypto for Android with native/build-crypto-android.sh"
    val native = rootProject.layout.projectDirectory.dir("native")
    workingDir = native.asFile
    environment("ANDROID_HOME", android.sdkDirectory.absolutePath)
    commandLine("bash", native.file("build-crypto-android.sh").asFile.absolutePath)
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(buildCryptoAndroid)
}

compose.desktop {
    application {
        mainClass = "org.quietly.app.MainKt"
        jvmArgs += listOf("-Djna.library.path=${rootProject.layout.projectDirectory.dir("native/build").asFile.absolutePath}")
        nativeDistributions {
            targetFormats(TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.Dmg, TargetFormat.Msi)
            packageName = if (quietlyDev) "quietly-dev" else "quietly"
            packageVersion = "0.1.0"
            // From :app:suggestRuntimeModules, and jdk.crypto.ec, which TLS finds only while it runs.
            modules("java.instrument", "java.management", "java.net.http", "java.sql", "jdk.crypto.ec", "jdk.unsupported")
            // Ships libquietly_crypto; Main points JNA at compose.application.resources.dir.
            appResourcesRootDir.set(layout.buildDirectory.dir("native-resources"))
        }
    }
}
val prepareDesktopNative by tasks.registering(Copy::class) {
    dependsOn(":core:buildCryptoNative")
    from(rootProject.layout.projectDirectory.dir("native/build")) { include("*.so", "*.dylib", "*.dll") }
    into(layout.buildDirectory.dir("native-resources/common"))
}
tasks.matching { it.name.startsWith("prepareAppResources") }.configureEach { dependsOn(prepareDesktopNative) }
// `./gradlew :app:run` is a development target; packages get the module only with -PquietlyDev.
val devHttp by configurations.creating
dependencies { devHttp(project(":dev-http")) }
tasks.withType<JavaExec>().matching { it.name == "run" }.configureEach {
    inputs.files(devHttp)
    // Compose sets the class path after this block, so it is added to at the last moment.
    doFirst { classpath += devHttp }
    environment("QUIETLY_ALLOW_INSECURE_LOCAL", "1")
}

tasks.matching { it.name == "run" || it.name.startsWith("package") || it.name.startsWith("createDistributable") }.configureEach {
    dependsOn(":core:buildCryptoNative")
}

// The tests exercise the real quietly-crypto library. Those with a server need QUIETLY_TEST_SERVER.
tasks.withType<Test>().matching { it.name == "desktopTest" }.configureEach {
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    dependsOn(":core:buildCryptoNative")
    systemProperty("jna.library.path", rootProject.layout.projectDirectory.dir("native/build").asFile.absolutePath)
}
