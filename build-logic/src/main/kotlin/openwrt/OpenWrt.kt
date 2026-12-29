package openwrt

import org.gradle.api.GradleException
import java.util.EnumMap
import java.util.EnumSet

open class OpenWrt {
    var source: String = "https://github.com/openwrt/openwrt.git"
    var ref: String = "main"

    internal val options = LinkedHashMap<String, Option>()
    internal val answers = LinkedHashMap<String, String>()
    internal val presets = LinkedHashMap<String, Map<String, Any>>()
    internal val diyPart1 = ArrayList<DiyPart1.() -> Unit>()
    internal val diyPart2 = ArrayList<DiyPart2.() -> Unit>()
    internal val before = EnumMap<Stage, MutableList<Commands.() -> Unit>>(Stage::class.java)
    internal val after = EnumMap<Stage, MutableList<Commands.() -> Unit>>(Stage::class.java)
    internal val replacements = EnumMap<Stage, Commands.() -> Unit>(Stage::class.java)
    internal val disabled: MutableSet<Stage> = EnumSet.noneOf(Stage::class.java)
    internal val environment = LinkedHashMap<String, String>()
    internal val customTasks = LinkedHashMap<String, Commands.() -> Unit>()
    internal val mounts = ArrayList<Mount>()

    internal data class Mount(
        val source: String,
        val target: String,
        val readOnly: Boolean,
        val whenOption: String? = null,
    )

    internal data class Option(
        val prompt: String,
        val defaultValue: String,
        val choices: List<String>,
    ) {
        fun validate(value: String): String {
            if (choices.isNotEmpty() && value !in choices) {
                throw GradleException("$prompt: expected $choices, got $value")
            }
            return value
        }
    }

    init {
        option("buildCache", "保留编译缓存", "true", "true", "false")
        option("gitCache", "保留 Git 缓存", "true", "true", "false")
        option("localPackages", "使用本地软件包目录", "false", "true", "false")
        option("menuconfig", "打开 menuconfig", "false", "true", "false")
        option("threads", "编译线程数", "auto")
        preset("Fresh", mapOf("buildCache" to false, "gitCache" to false))
    }

    fun option(name: String, prompt: String, defaultValue: String, vararg choices: String) {
        if (!name.matches(Regex("[a-z][a-zA-Z0-9]*"))) throw GradleException("Invalid option: $name")
        val option = Option(prompt, defaultValue, choices.toList())
        option.validate(defaultValue)
        options[name] = option
    }

    fun preset(name: String, values: Map<String, Any>) {
        if (!name.matches(Regex("[A-Z][a-zA-Z0-9]*"))) throw GradleException("Invalid preset: $name")
        presets[name] = values.toMap()
    }

    fun environment(name: String, value: String) {
        environment[name] = value
    }

    fun containerTask(name: String, commands: Commands.() -> Unit) {
        if (!name.matches(Regex("[a-zA-Z][a-zA-Z0-9_-]*"))) throw GradleException("Invalid task name: $name")
        customTasks[name] = commands
    }

    fun mount(path: String, target: String, readOnly: Boolean = true, whenOption: String? = null) {
        mounts.add(Mount(path, target, readOnly, whenOption))
    }

    fun diyPart1(block: DiyPart1.() -> Unit) {
        diyPart1.add(block)
    }

    fun diyPart2(block: DiyPart2.() -> Unit) {
        diyPart2.add(block)
    }

    fun before(stage: Stage, hook: Commands.() -> Unit) {
        before.computeIfAbsent(stage) { ArrayList() }.add(hook)
    }

    fun after(stage: Stage, hook: Commands.() -> Unit) {
        after.computeIfAbsent(stage) { ArrayList() }.add(hook)
    }

    fun replace(stage: Stage, hook: Commands.() -> Unit) {
        replacements[stage] = hook
    }

    fun disable(stage: Stage) {
        disabled.add(stage)
    }
}
