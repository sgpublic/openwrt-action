package openwrt

import com.bmuschko.gradle.docker.DockerRemoteApiPlugin
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.Delete

abstract class FlavorPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val spec = project.extensions.create("openwrt", OpenWrt::class.java)
        val tasks = project.tasks
        if (System.getenv("OPENWRT_IN_DOCKER") != "true") {
            project.pluginManager.apply(DockerRemoteApiPlugin::class.java)
            clean(project, "clean", "workspace", "outputs", "logs")
            clean(project, "cleanBuildCache", "cache/compile")
            clean(project, "cleanGitCache", "cache/git")
            clean(project, "cleanAll", "")
            project.afterEvaluate { registerOuter(project, spec) }
            return
        }

        val values = LinkedHashMap<String, String>()
        val init = tasks.register("initBuild") {
            doLast { resolve(project, spec, values) }
        }
        var previous = init.name
        for (stage in Stage.entries) {
            val dependency = previous
            tasks.register(stage.task) {
                group = "OpenWrt"
                dependsOn(dependency)
                onlyIf { stage !in spec.disabled }
                doLast { BuildSteps(project, spec, values).execute(stage) }
            }
            previous = stage.task
        }
        alias(project, "prepare", "installFeeds")
        alias(project, "menuconfig", "configure")
        alias(project, "firmware", "collectArtifacts")
        project.afterEvaluate {
            spec.customTasks.forEach { (name, action) ->
                tasks.register(name) {
                    group = "OpenWrt"
                    dependsOn(init)
                    doLast { BuildSteps(project, spec, values).executeCustom(name, action) }
                }
            }
            spec.presets.forEach { (name, params) ->
                if (!spec.options.keys.containsAll(params.keys)) {
                    throw GradleException("Unknown option in $name: ${params.keys}")
                }
                alias(project, "firmware$name", "firmware")
            }
        }
    }

    internal companion object {
        fun registerOuter(project: Project, spec: OpenWrt) {
            val targets = ArrayList<String>().apply {
                addAll(listOf("initBuild", "prepare", "menuconfig", "firmware"))
                Stage.entries.forEach { add(it.task) }
                spec.presets.keys.forEach { add("firmware$it") }
                addAll(spec.customTasks.keys)
            }
            val container = project.tasks.register("runInDocker", Docker::class.java) {
                dependsOn(":buildDockerImage", ":prepareContainerGradle")
                mustRunAfter("clean", "cleanAll", "cleanBuildCache", "cleanGitCache")
                configureBuild(spec, targets)
            }
            targets.forEach { alias(project, it, container.name) }
        }

        fun resolve(project: Project, spec: OpenWrt, values: MutableMap<String, String>) {
            val graph = project.gradle.taskGraph
            val selected = spec.presets.keys.filter { graph.hasTask("${project.path}:firmware$it") }
            if (selected.size > 1) throw GradleException("Choose one preset per flavor: $selected")
            val preset = if (selected.isEmpty()) emptyMap() else spec.presets.getValue(selected.first())
            spec.options.forEach { (key, option) ->
                var fallback = project.providers.gradleProperty("openwrt.$key").getOrElse(option.defaultValue)
                if (key in preset) fallback = preset.getValue(key).toString()
                val value = project.providers.gradleProperty(key).getOrElse(spec.answers[key] ?: fallback)
                values[key] = option.validate(value)
            }
            if (graph.hasTask("${project.path}:menuconfig")) values["menuconfig"] = "true"
            if (!values.getValue("threads").matches(Regex("auto|[1-9][0-9]*"))) {
                throw GradleException("threads must be auto or a positive integer")
            }
            project.logger.lifecycle("{} {} {}", project.path, spec.ref, values)
        }

        private fun alias(project: Project, name: String, dependency: String) {
            project.tasks.register(name) {
                group = "OpenWrt"
                dependsOn(dependency)
            }
        }

        private fun clean(project: Project, name: String, vararg paths: String) {
            project.tasks.register(name, Delete::class.java) {
                group = "OpenWrt cleanup"
                paths.forEach { delete(project.layout.buildDirectory.dir(it)) }
            }
        }
    }
}
