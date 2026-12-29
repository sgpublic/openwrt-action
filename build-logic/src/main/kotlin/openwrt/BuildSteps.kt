package openwrt

import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

/** Runs inside the builder only. The container is shared by all stages of this build. */
internal class BuildSteps(
    project: Project,
    private val spec: OpenWrt,
    private val options: Map<String, String>,
) {
    private val build: Path = project.layout.buildDirectory.get().asFile.toPath()
    private val flavorDir: Path = Path.of("/mnt/flavor")
    private val flavor: String = project.projectDir.name

    fun execute(stage: Stage) {
        try {
            withLog(stage.task) { log, runner ->
                val workspace = build.resolve("workspace")
                val openwrtDir = workspace.resolve("openwrt")
                val beforeDir = if (stage == Stage.CLONE_SOURCE) workspace else openwrtDir
                Files.createDirectories(beforeDir)

                val beforeCtx = Commands(options, beforeDir, flavorDir, build, runner, log)
                spec.before[stage]?.forEach { it(beforeCtx) }

                val replacement = spec.replacements[stage]
                if (replacement != null) {
                    replacement(beforeCtx)
                } else {
                    when (stage) {
                        Stage.CLONE_SOURCE -> {
                            val source = Repositories.checkout(
                                build.resolve("cache/git/repos"),
                                spec.source,
                                spec.ref,
                                log,
                            )
                            beforeCtx.run("rm -rf openwrt")
                            beforeCtx.exec("cp", "-a", source.toString(), "openwrt")
                            beforeCtx.run(
                                """
                                cd openwrt
                                mkdir -p /var/cache/openwrt/{build_dir,staging_dir,binary}
                                ln -s /var/cache/openwrt/build_dir build_dir
                                ln -s /var/cache/openwrt/staging_dir staging_dir
                                ln -s /var/cache/openwrt/binary bin
                                """.trimIndent(),
                            )
                        }

                        Stage.DIY_PART1 -> {
                            val ctx = DiyPart1(options, openwrtDir, flavorDir, build, runner, log)
                            spec.diyPart1.forEach { it(ctx) }
                        }

                        Stage.DIY_PART2 -> {
                            val ctx = DiyPart2(options, openwrtDir, flavorDir, build, runner, log)
                            spec.diyPart2.forEach { it(ctx) }
                        }

                        else -> {
                            if (stage.command.isNotBlank()) beforeCtx.run(stage.command)
                        }
                    }
                }

                val afterHooks = spec.after[stage]
                if (!afterHooks.isNullOrEmpty()) {
                    Files.createDirectories(openwrtDir)
                    val afterCtx = Commands(options, openwrtDir, flavorDir, build, runner, log)
                    afterHooks.forEach { it(afterCtx) }
                }
            }
        } catch (e: GradleException) {
            throw e
        } catch (e: Exception) {
            throw GradleException("${stage.task}: ${e.message}", e)
        }
    }

    fun executeCustom(name: String, action: Commands.() -> Unit) {
        try {
            withLog(name) { log, runner ->
                val openwrtDir = build.resolve("workspace/openwrt")
                Files.createDirectories(openwrtDir)
                val ctx = Commands(options, openwrtDir, flavorDir, build, runner, log)
                action(ctx)
            }
        } catch (e: GradleException) {
            throw e
        } catch (e: Exception) {
            throw GradleException("$name: ${e.message}", e)
        }
    }

    private fun withLog(
        name: String,
        block: (log: (String) -> Unit, runner: (Path, String) -> Unit) -> Unit,
    ) {
        val terminal = name == "configure" && options["menuconfig"] == "true"
        val logsDir = build.resolve("logs")
        Files.createDirectories(logsDir)
        val logOut: OutputStream? = if (terminal) {
            null
        } else {
            BufferedOutputStream(Files.newOutputStream(logsDir.resolve("$name.log")))
        }
        try {
            val log: (String) -> Unit = { line ->
                println(line)
                logOut?.let {
                    it.write((line + "\n").toByteArray(StandardCharsets.UTF_8))
                    it.flush()
                }
            }
            val runner: (Path, String) -> Unit = { work, code ->
                runBash(name, work, code, terminal, logOut)
            }
            block(log, runner)
        } finally {
            logOut?.close()
        }
    }

    private fun runBash(
        name: String,
        work: Path,
        code: String,
        terminal: Boolean,
        logOut: OutputStream?,
    ) {
        Files.createDirectories(work)
        val preamble = "umask 022\nif [[ \"\$THREADS\" == auto ]]; then THREADS=\$(nproc); fi\n"
        val process = ProcessBuilder("bash", "-eo", "pipefail", "-c", preamble + code)
            .directory(work.toFile())
            .redirectErrorStream(true)
        val env = process.environment()
        env.putAll(spec.environment)
        env["SOURCE_URL"] = spec.source
        env["SOURCE_REF"] = spec.ref
        env["FLAVOR"] = flavor
        options.forEach { (k, v) ->
            env[k.replace(Regex("([A-Z])"), "_$1").uppercase(Locale.ROOT)] = v
        }
        if (terminal) {
            val tty = File(System.getenv("OPENWRT_TTY") ?: "/dev/tty")
            process.redirectInput(tty).redirectOutput(tty)
        }
        val child = process.start()
        try {
            if (!terminal) {
                val buffer = ByteArray(8192)
                child.inputStream.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        System.out.write(buffer, 0, read)
                        System.out.flush()
                        logOut?.write(buffer, 0, read)
                        logOut?.flush()
                    }
                }
            }
            val status = child.waitFor()
            if (status != 0) throw GradleException("$name exited $status")
        } finally {
            if (child.isAlive) child.destroy()
        }
    }
}
