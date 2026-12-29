package openwrt

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.TagOpt
import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.BufferedOutputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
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

    fun execute(stage: Stage) = runLogged(stage.task) { log, runner ->
        val workspace = build.resolve("workspace")
        val openwrtDir = workspace.resolve("openwrt")
        val beforeDir = if (stage == Stage.CLONE_SOURCE) workspace else openwrtDir
        Files.createDirectories(beforeDir)

        val ctx = Commands(options, beforeDir, flavorDir, build, runner, log)
        spec.before[stage]?.forEach { it(ctx) }

        val replacement = spec.replacements[stage]
        when {
            replacement != null -> replacement(ctx)
            stage == Stage.CLONE_SOURCE -> {
                val source = Repositories.checkout(build.resolve("cache/git/repos"), spec.source, spec.ref, log)
                ctx.run("rm -rf openwrt")
                ctx.exec("cp", "-a", source.toString(), "openwrt")
                ctx.run(
                    """
                    cd openwrt
                    mkdir -p /var/cache/openwrt/{build_dir,staging_dir,binary}
                    ln -s /var/cache/openwrt/build_dir build_dir
                    ln -s /var/cache/openwrt/staging_dir staging_dir
                    ln -s /var/cache/openwrt/binary bin
                    """.trimIndent(),
                )
            }
            stage == Stage.DIY_PART1 -> {
                val p1 = DiyPart1(options, openwrtDir, flavorDir, build, runner, log)
                spec.diyPart1.forEach { it(p1) }
            }
            stage == Stage.DIY_PART2 -> {
                val p2 = DiyPart2(options, openwrtDir, flavorDir, build, runner, log)
                spec.diyPart2.forEach { it(p2) }
            }
            stage.command.isNotBlank() -> ctx.run(stage.command)
        }

        val afterHooks = spec.after[stage]
        if (!afterHooks.isNullOrEmpty()) {
            Files.createDirectories(openwrtDir)
            val afterCtx = Commands(options, openwrtDir, flavorDir, build, runner, log)
            afterHooks.forEach { it(afterCtx) }
        }
    }

    fun executeCustom(name: String, action: Commands.() -> Unit) = runLogged(name) { log, runner ->
        val openwrtDir = build.resolve("workspace/openwrt")
        Files.createDirectories(openwrtDir)
        action(Commands(options, openwrtDir, flavorDir, build, runner, log))
    }

    private fun runLogged(name: String, block: ((String) -> Unit, (Path, String) -> Unit) -> Unit) {
        val terminal = name == "configure" && options["menuconfig"] == "true"
        val logsDir = build.resolve("logs")
        Files.createDirectories(logsDir)
        val logOut = if (terminal) null else BufferedOutputStream(Files.newOutputStream(logsDir.resolve("$name.log")))
        try {
            val log: (String) -> Unit = { line ->
                println(line)
                logOut?.let { it.write("$line\n".toByteArray(StandardCharsets.UTF_8)); it.flush() }
            }
            block(log) { work, code -> runBash(name, work, code, terminal, logOut) }
        } catch (e: GradleException) {
            throw e
        } catch (e: Exception) {
            throw GradleException("$name: ${e.message}", e)
        } finally {
            logOut?.close()
        }
    }

    private fun runBash(name: String, work: Path, code: String, terminal: Boolean, logOut: OutputStream?) {
        Files.createDirectories(work)
        val preamble = "umask 022\nif [[ \"\$THREADS\" == auto ]]; then THREADS=\$(nproc); fi\n"
        val process = ProcessBuilder("bash", "-eo", "pipefail", "-c", preamble + code)
            .directory(work.toFile())
            .redirectErrorStream(true)
        process.environment().apply {
            putAll(spec.environment)
            put("SOURCE_URL", spec.source)
            put("SOURCE_REF", spec.ref)
            put("FLAVOR", flavor)
            options.forEach { (k, v) -> put(k.replace(Regex("([A-Z])"), "_$1").uppercase(Locale.ROOT), v) }
        }
        if (terminal) {
            val tty = File(System.getenv("OPENWRT_TTY") ?: "/dev/tty")
            process.redirectInput(tty).redirectOutput(tty)
        }
        val child = process.start()
        try {
            if (!terminal) {
                val buf = ByteArray(8192)
                child.inputStream.use { input ->
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        System.out.write(buf, 0, n); System.out.flush()
                        logOut?.write(buf, 0, n); logOut?.flush()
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

internal object Repositories {
    private val STABLE = Regex("[vV]?\\d+(?:\\.\\d+)+(?:-r\\d+)?")

    private fun compareVersions(a: String, b: String): Int {
        val x = a.replaceFirst(Regex("^[vV]"), "").split(Regex("\\.|-r"))
        val y = b.replaceFirst(Regex("^[vV]"), "").split(Regex("\\.|-r"))
        for (i in 0 until minOf(x.size, y.size)) {
            val c = BigInteger(x[i]).compareTo(BigInteger(y[i]))
            if (c != 0) return c
        }
        return if (x.size == y.size) a.compareTo(b) else x.size.compareTo(y.size)
    }

    private fun resolve(url: String, version: String): String {
        if (version.startsWith("refs/") || ObjectId.isId(version)) return version
        if (version.isEmpty() || version == "HEAD") return "HEAD"
        val refs = Git.lsRemoteRepository().setRemote(url).setTimeout(60).callAsMap()
        if (version == "latest-tag" || version == "latest-release") {
            return refs.keys.asSequence()
                .filter { it.startsWith(Constants.R_TAGS) }
                .map { it.removePrefix(Constants.R_TAGS) }
                .filter { STABLE.matches(it) }
                .maxWithOrNull(::compareVersions)
                ?.let { Constants.R_TAGS + it }
                ?: "HEAD"
        }
        if (Constants.R_HEADS + version in refs) return Constants.R_HEADS + version
        if (Constants.R_TAGS + version in refs) return Constants.R_TAGS + version
        throw GradleException("No such branch or tag: $url $version")
    }

    fun checkout(cache: Path, url: String, version: String, log: (String) -> Unit = ::println): Path {
        val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(StandardCharsets.UTF_8))
        val dir = cache.resolve(HexFormat.of().formatHex(hash))
        Files.createDirectories(dir)
        Git.init().setDirectory(dir.toFile()).call().use { git ->
            val repo = git.repository
            repo.config.apply { setString("remote", "origin", "url", url); save() }
            var attempt = 0
            while (true) {
                try {
                    val source = resolve(url, version)
                    val target = if (source.startsWith(Constants.R_TAGS)) source else "refs/remotes/origin/build"
                    log("==> $url ($source)")
                    val byId = ObjectId.isId(source)
                    git.fetch()
                        .setRemote("origin")
                        .setTagOpt(TagOpt.NO_TAGS)
                        .setDepth(1)
                        .setRefSpecs(RefSpec(if (byId) source else "+$source:$target"))
                        .setTimeout(120)
                        .call()
                    val commit = repo.resolve((if (byId) source else target) + "^{commit}")
                        ?: throw GradleException("Cannot resolve $source at $url")
                    git.checkout().setName(commit.name).setForced(true).call()
                    return dir
                } catch (e: TransportException) {
                    if (attempt == 3) throw e
                    System.err.println("Retrying $url: ${e.message}")
                    Thread.sleep(1000L shl attempt++)
                }
            }
        }
    }
}
