pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositories { google(); mavenCentral() }
}
rootProject.name = "Fuxi"
include(":app")

if (providers.gradleProperty("voiceDir").isPresent) include(":voice")
