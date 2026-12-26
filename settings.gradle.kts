pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "Fuxi"
include(":app",":mpkg")

if (providers.gradleProperty("voiceDir").isPresent) include(":voice")
