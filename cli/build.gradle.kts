plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
    runtimeOnly(libs.slf4j.nop) // ktor logs through SLF4J; the CLI prints its own messages
}

application {
    mainClass.set("org.quietly.cli.MainKt")
    applicationName = "quietly"
}

// Ship libquietly_crypto next to the jars; Main finds it at <install>/native.
val nativeLib = rootProject.layout.projectDirectory.dir("native/build")
distributions {
    main {
        contents {
            from(nativeLib) {
                include("*.so", "*.dylib", "*.dll")
                into("native")
            }
        }
    }
}
tasks.named("installDist") { dependsOn(":core:buildCryptoNative") }
tasks.named("distZip") { dependsOn(":core:buildCryptoNative") }
tasks.named("distTar") { dependsOn(":core:buildCryptoNative") }

tasks.named<JavaExec>("run") {
    dependsOn(":core:buildCryptoNative")
    standardInput = System.`in`
    systemProperty("jna.library.path", nativeLib.asFile.absolutePath)
}
