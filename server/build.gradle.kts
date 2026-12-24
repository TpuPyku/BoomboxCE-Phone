plugins {
    kotlin("jvm")
    application
}

kotlin {
    jvmToolchain(21)
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }   // (the app's Android too)
}
java { targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    api("com.github.MetrolistGroup.innertubex:innertubex:v0.14.0")
    implementation("io.ktor:ktor-client-okhttp:3.6.2")
    implementation("io.ktor:ktor-client-content-negotiation:3.6.2")
    implementation("io.ktor:ktor-serialization-kotlinx-json:3.6.2")
    testImplementation(kotlin("test"))
}

application { mainClass.set("boombox.phone.ServerMainKt") }

tasks.test { useJUnitPlatform() }
