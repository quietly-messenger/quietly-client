plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

// A throwaway test app for piece K0 of the v2 plan. It holds no product code and has no network access.
android {
    namespace = "org.quietly.phonecheck"
    compileSdk = 36
    defaultConfig {
        applicationId = "org.quietly.phonecheck"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    sourceSets["main"].jniLibs.srcDir(rootProject.layout.projectDirectory.dir("native/build/android"))
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("${libs.jna.get()}@aar")
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
}

tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }.configureEach {
    dependsOn(":app:buildCryptoAndroid")
}
