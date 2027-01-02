plugins {
    alias(libs.plugins.kotlin.jvm)
}

// Plain HTTP to a server on this machine, for development of the desktop app. Nothing in a release depends on it.
kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":core"))
    testImplementation(kotlin("test"))
}
