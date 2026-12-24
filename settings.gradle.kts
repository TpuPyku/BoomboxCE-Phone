// BoomboxCE Phone: the phone's YouTube Music server for BoomboxCE on the head unit (GPL-3, as BoomboxCE).
// :server - plain Kotlin/JVM (the protocol, the streams, YouTube through InnerTubeX; runs on a PC too, for checks),
// :app - the Android app around it (login, the foreground service).
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {
            content {
                includeGroup("com.github.MetrolistGroup.innertubex")
                includeGroup("com.github.MetrolistGroup.quackjs")
            }
        }
    }
}
rootProject.name = "BoomboxCE-Phone"
include(":server", ":app")
