pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

if (System.getenv("OPENWRT_IN_DOCKER") != "true") {
    includeBuild("build-logic")
}

rootProject.name = "openwrt-action"
file("flavor").listFiles().orEmpty()
    .filter { it.resolve("build.gradle.kts").isFile }
    .sortedBy { it.name }
    .forEach { dir ->
        val id = dir.name.lowercase().replace('_', '-')
        include(":$id")
        project(":$id").projectDir = dir
    }

// Unqualified Gradle task selectors normally run in every subproject.
if ("firmware" in gradle.startParameter.taskNames) {
    gradle.startParameter.setTaskNames(gradle.startParameter.taskNames.map {
        if (it == "firmware") ":firmware" else it
    })
}
