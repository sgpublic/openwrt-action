import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    `kotlin-dsl`
}

group = "openwrt"

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

repositories {
    mavenCentral()
    gradlePluginPortal()
}

dependencies {
    implementation("com.bmuschko:gradle-docker-plugin:10.0.0")
    implementation("org.eclipse.jgit:org.eclipse.jgit:7.8.1.202611041320-r")
}

tasks.register<Sync>("stageContainerLibraries") {
    from(tasks.named("jar"))
    from(configurations.runtimeClasspath.get().incoming.artifactView {
        componentFilter { it is ModuleComponentIdentifier }
    }.files)
    into(layout.buildDirectory.dir("container-libs"))
}

gradlePlugin {
    plugins {
        create("flavor") {
            id = "openwrt.flavor"
            implementationClass = "openwrt.FlavorPlugin"
        }
    }
}
