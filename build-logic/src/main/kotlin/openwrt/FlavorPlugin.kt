package openwrt

import com.bmuschko.gradle.docker.DockerRemoteApiPlugin
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.provider.ProviderFactory
import org.gradle.api.tasks.Delete
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader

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
        val init = tasks.register("initBuild") { doLast { resolve(project, spec, values) } }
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
            val targets = buildList {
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
            project.tasks.register(name) { group = "OpenWrt"; dependsOn(dependency) }
        }

        private fun clean(project: Project, name: String, vararg paths: String) {
            project.tasks.register(name, Delete::class.java) {
                group = "OpenWrt cleanup"
                paths.forEach { delete(project.layout.buildDirectory.dir(it)) }
            }
        }
    }
}

class Console {
    private val input = BufferedReader(InputStreamReader(System.`in`))

    private fun ask(prompt: String): String {
        print("$prompt ")
        System.out.flush()
        return try {
            input.readLine()?.trim() ?: throw GradleException("No input. Use :<flavor>:firmware for non-interactive builds.")
        } catch (e: IOException) {
            throw GradleException("Cannot read build options", e)
        }
    }

    fun select(flavors: List<String>): String {
        flavors.forEachIndexed { index, name -> println("${index + 1}. $name") }
        while (true) {
            val value = ask("选择设备（编号或名称）:")
            if (value in flavors) return value
            value.toIntOrNull()?.takeIf { it in 1..flavors.size }?.let { return flavors[it - 1] }
        }
    }

    fun configure(config: OpenWrt, properties: ProviderFactory) {
        config.options.forEach { (key, opt) ->
            if (properties.gradleProperty(key).isPresent) return@forEach
            val fallback = properties.gradleProperty("openwrt.$key").getOrElse(opt.defaultValue)
            val choices = if (opt.choices.isEmpty()) "" else " ${opt.choices}"
            while (true) {
                var value = ask("${opt.prompt}$choices ($fallback):")
                if (value.isEmpty()) break
                if (opt.choices == listOf("true", "false")) {
                    if (value.matches(Regex("(?i)y(es)?"))) value = "true"
                    if (value.matches(Regex("(?i)n(o)?"))) value = "false"
                }
                if (opt.choices.isNotEmpty() && value !in opt.choices) continue
                config.answers[key] = value
                break
            }
        }
    }
}
