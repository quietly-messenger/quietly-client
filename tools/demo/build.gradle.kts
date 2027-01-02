plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.kotlin.compose)
}

// The screens of :ui on a made-up core, to try them without a server and to compare them with the approved mockups.
// Nothing here is part of the app.
kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
    }
    sourceSets {
        commonMain.dependencies {
            implementation(project(":ui"))
            implementation(compose.components.resources)
            implementation(libs.kotlinx.coroutines.core)
        }
        androidMain {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies { implementation(libs.androidx.activity.compose) }
        }
        val desktopMain by getting {
            kotlin.srcDir("src/jvmCommon/kotlin")
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
            }
        }
        val desktopTest by getting {
            dependencies { implementation(kotlin("test")) }
        }
    }
}

compose.resources { packageOfResClass = "org.quietly.demo.resources" }

android {
    namespace = "org.quietly.demo"
    compileSdk = 36
    defaultConfig {
        applicationId = "org.quietly.demo"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

compose.desktop {
    application {
        mainClass = "org.quietly.demo.MainKt"
        nativeDistributions {
            packageName = "quietly-demo"
            packageVersion = "1.0.0"
        }
    }
}

// ./gradlew :demo:desktopTest --tests '*Renders*' -Prenders=/some/folder writes a picture of every screen.
tasks.withType<Test>().configureEach {
    providers.gradleProperty("renders").orNull?.let { systemProperty("renders", it) }
    providers.gradleProperty("only").orNull?.let { systemProperty("only", it) }
}
