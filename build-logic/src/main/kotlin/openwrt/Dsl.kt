package openwrt

import org.gradle.api.GradleException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.EnumMap
import java.util.EnumSet

enum class Stage(val task: String, internal val command: String = "") {
    CLONE_SOURCE("cloneSource"),
    DIY_PART1("diyPart1"),
    UPDATE_FEEDS(
        "updateFeeds",
        """
        cache=/mnt/build/cache/git/feeds
        if [[ -d "${'$'}cache" ]]; then cp -a "${'$'}cache" feeds; fi
        ./scripts/feeds update -a
        rm -rf "${'$'}cache"
        cp -a feeds "${'$'}cache"
        """.trimIndent(),
    ),
    DIY_PART2("diyPart2"),
    APPLY_PATCHES(
        "applyPatches",
        """
        shopt -s nullglob
        for file in /mnt/flavor/diy-part2-patches/*.{patch,diff}; do
            patch --batch --forward -p1 < "${'$'}file"
        done
        """.trimIndent(),
    ),
    INSTALL_FEEDS("installFeeds", "./scripts/feeds update -i\n./scripts/feeds install -a"),
    CONFIGURE(
        "configure",
        """
        envsubst < /mnt/flavor/origin.config > .config
        make defconfig
        if [[ "${'$'}MENUCONFIG" == true ]]; then make menuconfig; fi
        mkdir -p /mnt/build/outputs
        cp .config /mnt/build/outputs/.config
        """.trimIndent(),
    ),
    DOWNLOAD("download", "make download -j\"\${THREADS}\""),
    COPY_FILES("copyFiles", "if [[ -d /mnt/flavor/patches ]]; then cp -a /mnt/flavor/patches/. .; fi"),
    COMPILE("compile", "rm -rf /var/cache/openwrt/binary/targets\nmake -j\"\${THREADS}\" || make -j1 V=s"),
    COLLECT_ARTIFACTS(
        "collectArtifacts",
        """
        out=/mnt/build/outputs/bin
        rm -rf "${'$'}out"
        mkdir -p "${'$'}out"
        for dir in /var/cache/openwrt/binary/targets/*/*; do
            [[ -d "${'$'}dir" ]] || { echo 'No firmware output found' >&2; exit 1; }
            rsync -a --exclude=/packages/ "${'$'}dir/" "${'$'}out/"
        done
        """.trimIndent(),
    ),
    PUBLISH("publish"),
}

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

    internal data class Option(val prompt: String, val defaultValue: String, val choices: List<String>) {
        fun validate(value: String): String = value.also {
            if (choices.isNotEmpty() && it !in choices) {
                throw GradleException("$prompt: expected $choices, got $it")
            }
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
        options[name] = Option(prompt, defaultValue, choices.toList()).also { it.validate(defaultValue) }
    }

    fun preset(name: String, values: Map<String, Any>) {
        if (!name.matches(Regex("[A-Z][a-zA-Z0-9]*"))) throw GradleException("Invalid preset: $name")
        presets[name] = values.toMap()
    }

    fun environment(name: String, value: String) { environment[name] = value }

    fun containerTask(name: String, commands: Commands.() -> Unit) {
        if (!name.matches(Regex("[a-zA-Z][a-zA-Z0-9_-]*"))) throw GradleException("Invalid task name: $name")
        customTasks[name] = commands
    }

    fun mount(path: String, target: String, readOnly: Boolean = true, whenOption: String? = null) {
        mounts.add(Mount(path, target, readOnly, whenOption))
    }

    fun diyPart1(block: DiyPart1.() -> Unit) { diyPart1.add(block) }
    fun diyPart2(block: DiyPart2.() -> Unit) { diyPart2.add(block) }
    fun before(stage: Stage, hook: Commands.() -> Unit) { before.computeIfAbsent(stage) { ArrayList() }.add(hook) }
    fun after(stage: Stage, hook: Commands.() -> Unit) { after.computeIfAbsent(stage) { ArrayList() }.add(hook) }
    fun replace(stage: Stage, hook: Commands.() -> Unit) { replacements[stage] = hook }
    fun disable(stage: Stage) { disabled.add(stage) }
}

/** Execution context for a stage or hook. All operations execute immediately in order. */
open class Commands internal constructor(
    private val options: Map<String, String>,
    val workDir: Path,
    val flavorDir: Path,
    val buildDir: Path,
    internal val runner: (Path, String) -> Unit,
    internal val log: (String) -> Unit,
) {
    fun option(name: String): String =
        options[name] ?: throw IllegalArgumentException("Unknown option: $name")

    fun flag(name: String): Boolean = option(name) == "true"

    fun path(relative: String): Path = workDir.resolve(relative)

    fun delete(vararg paths: String) {
        for (p in paths) {
            val target = path(p)
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) continue
            log("==> delete $p")
            if (Files.isSymbolicLink(target)) Files.delete(target) else target.toFile().deleteRecursively()
        }
    }

    fun copy(from: String, to: String, exclude: Set<String> = emptySet()) {
        val src = path(from)
        val dst = path(to)
        if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
            throw GradleException("Source path does not exist: $from ($src)")
        }
        log("==> copy $from -> $to")
        val srcFile = src.toFile()
        srcFile.walkTopDown()
            .onEnter { it == srcFile || (!Files.isSymbolicLink(it.toPath()) && it.name !in exclude) }
            .forEach { file ->
                if (file != srcFile && file.name in exclude) return@forEach
                val filePath = file.toPath()
                val target = dst.resolve(src.relativize(filePath))
                when {
                    Files.isSymbolicLink(filePath) -> {
                        target.parent?.let(Files::createDirectories)
                        Files.deleteIfExists(target)
                        Files.createSymbolicLink(target, Files.readSymbolicLink(filePath))
                    }
                    file.isDirectory -> Files.createDirectories(target)
                    else -> {
                        target.parent?.let(Files::createDirectories)
                        Files.copy(filePath, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
                    }
                }
            }
    }

    fun replace(from: String, to: String, exclude: Set<String> = emptySet()) {
        delete(to)
        copy(from, to, exclude)
    }

    fun replaceText(file: String, target: String, replacement: String) {
        val f = path(file).toFile()
        if (!f.isFile) throw GradleException("File not found: $file ($f)")
        log("==> replaceText $file")
        f.writeText(f.readText().replace(target, replacement))
    }

    fun replaceRegex(file: String, regex: String, replacement: String) {
        val f = path(file).toFile()
        if (!f.isFile) throw GradleException("File not found: $file ($f)")
        log("==> replaceRegex $file")
        f.writeText(f.readText().replace(Regex(regex), replacement))
    }

    fun appendText(file: String, content: String) {
        val f = path(file).toFile()
        f.parentFile?.mkdirs()
        log("==> appendText $file")
        f.appendText(content)
    }

    fun writeText(file: String, content: String) {
        val f = path(file).toFile()
        f.parentFile?.mkdirs()
        log("==> writeText $file")
        f.writeText(content)
    }

    fun run(code: String) {
        if (code.isNotBlank()) runner(workDir, code)
    }

    fun exec(vararg args: String) {
        run(args.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" })
    }
}

/** DSL context for diy-part1 (after cloneSource, before updateFeeds). */
class DiyPart1 internal constructor(
    options: Map<String, String>,
    workDir: Path,
    flavorDir: Path,
    buildDir: Path,
    runner: (Path, String) -> Unit,
    log: (String) -> Unit,
) : Commands(options, workDir, flavorDir, buildDir, runner, log) {
    fun github(slug: String, dest: String, version: String = "latest-tag", localOverride: String? = null) {
        git("https://github.com/$slug.git", dest, version, localOverride)
    }

    fun git(url: String, dest: String, version: String, localOverride: String? = null) {
        if (localOverride != null && flag("localPackages")) {
            replace(localOverride, dest, exclude = setOf(".git"))
            return
        }
        val src = Repositories.checkout(buildDir.resolve("cache/git/repos"), url, version, log)
        replace(src.toString(), dest)
    }

    fun feed(type: String, name: String, url: String) {
        appendText("feeds.conf.default", "$type $name $url\n")
    }
}

/** DSL context for diy-part2 (after updateFeeds, before applyPatches). */
class DiyPart2 internal constructor(
    options: Map<String, String>,
    workDir: Path,
    flavorDir: Path,
    buildDir: Path,
    runner: (Path, String) -> Unit,
    log: (String) -> Unit,
) : Commands(options, workDir, flavorDir, buildDir, runner, log) {
    fun defaultTheme(theme: String) {
        val targets = listOf(
            "feeds/luci/collections/luci/Makefile",
            "feeds/luci/collections/luci-nginx/Makefile",
        ).filter { path(it).toFile().isFile }
        if (targets.isEmpty()) {
            throw GradleException("No LuCI collection Makefile found to set default theme: $theme")
        }
        targets.forEach { replaceText(it, "luci-theme-bootstrap", theme) }
    }

    fun defaultIp(ip: String) {
        replaceText("package/base-files/files/bin/config_generate", "192.168.1.1", ip)
    }

    fun hostname(name: String) {
        replaceText("package/base-files/files/bin/config_generate", "hostname='OpenWrt'", "hostname='$name'")
    }
}
