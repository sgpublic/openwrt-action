import openwrt.Console
import openwrt.OpenWrt
import com.bmuschko.gradle.docker.DockerRemoteApiPlugin
import com.bmuschko.gradle.docker.tasks.image.Dockerfile
import com.bmuschko.gradle.docker.tasks.image.DockerBuildImage

buildscript {
    if (System.getenv("OPENWRT_IN_DOCKER") == "true") {
        dependencies {
            classpath(fileTree("/mnt/plugin-libs") { include("*.jar") })
        }
    } else {
        repositories {
            mavenCentral()
            gradlePluginPortal()
        }
        dependencies {
            classpath("openwrt:openwrt-build-logic")
        }
    }
}

defaultTasks(":firmware")

if (System.getenv("OPENWRT_IN_DOCKER") != "true") {
    apply<DockerRemoteApiPlugin>()
    val image = providers.gradleProperty("openwrt.image")
    val context = layout.buildDirectory.dir("docker/image")
    // Seed only the active Wrapper installation. Never share a writable Gradle user home.
    val dists = gradle.gradleUserHomeDir.resolve("wrapper/dists")
    val installation = gradle.gradleHomeDir?.parentFile
    tasks.register<Copy>("prepareContainerGradle") {
        mustRunAfter("cleanAll")
        dependsOn(gradle.includedBuild("build-logic").task(":stageContainerLibraries"))
        if (installation != null && installation.parentFile.parentFile == dists) {
            val marker = "${installation.parentFile.name}.zip.ok"
            val target = layout.buildDirectory.dir("docker/gradle-home/wrapper/dists/${installation.relativeTo(dists)}")
            from(installation) {
                include("${gradle.gradleHomeDir!!.name}/**", marker)
            }
            into(target)
            onlyIf { installation.resolve(marker).isFile && !target.get().file(marker).asFile.exists() }
        } else {
            // A system Gradle installation has no verified Wrapper distribution.
            onlyIf { false }
        }
    }
    val createDockerfile = tasks.register<Dockerfile>("createDockerfile") {
        mustRunAfter("cleanAll")
        destFile.set(context.map { it.file("Dockerfile") })
        from("ubuntu:24.04")
        runCommand(
            "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y " +
                "openjdk-21-jdk-headless build-essential clang flex bison g++ gawk " +
                "gcc-multilib g++-multilib gettext git libncurses5-dev libssl-dev " +
                "python3-setuptools rsync swig unzip zlib1g-dev file wget qemu-utils " +
                "curl ca-certificates patch perl python3 libelf-dev python3-pyelftools " +
                "&& rm -rf /var/lib/apt/lists/*"
        )
        environmentVariable("OPENWRT_IN_DOCKER", "true")
        environmentVariable("GRADLE_USER_HOME", "/mnt/gradle")
        workingDir("/workspace")
        entryPoint("./gradlew")
    }
    tasks.register<DockerBuildImage>("buildDockerImage") {
        group = "OpenWrt"
        if (!image.isPresent) dependsOn(createDockerfile)
        onlyIf { !image.isPresent }
        inputDir.set(context)
        images.add("openwrt-action:local")
        mustRunAfter("cleanAll", "cleanDownloadCache", "cleanCompilerCache")
    }
}

tasks.register("firmware") {
    group = "OpenWrt"
    description = "选择设备和构建选项"
    dependsOn(provider {
        val console = Console()
        val id = console.select(subprojects.map { it.name }.sorted())
        val module = project(":$id")
        console.configure(module.extensions.getByType<OpenWrt>(), module.providers)
        ":$id:firmware"
    })
}

tasks.register<Delete>("cleanDownloadCache") {
    delete(layout.buildDirectory.dir("cache/download"), layout.buildDirectory.dir("cache/mirror"))
}
tasks.register<Delete>("cleanCompilerCache") { delete(layout.buildDirectory.dir("cache/ccache")) }
tasks.register<Delete>("cleanAll") {
    dependsOn(subprojects.map { "${it.path}:cleanAll" })
    delete(layout.buildDirectory)
}
