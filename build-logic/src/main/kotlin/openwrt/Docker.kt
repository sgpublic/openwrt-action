package openwrt

import com.bmuschko.gradle.docker.tasks.AbstractDockerRemoteApiTask
import com.github.dockerjava.api.DockerClient
import com.github.dockerjava.api.async.ResultCallback
import com.github.dockerjava.api.command.WaitContainerResultCallback
import com.github.dockerjava.api.model.AccessMode
import com.github.dockerjava.api.model.Bind
import com.github.dockerjava.api.model.Frame
import com.github.dockerjava.api.model.HostConfig
import com.github.dockerjava.api.model.Volume
import com.sun.security.auth.module.UnixSystem
import org.gradle.api.GradleException
import org.gradle.api.file.FileSystemOperations
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.Path
import javax.inject.Inject

/** One outer task per flavor, even when several stages are requested together. */
abstract class Docker : AbstractDockerRemoteApiTask() {
    @get:Inject
    protected abstract val files: FileSystemOperations

    private lateinit var config: OpenWrt
    private val options = LinkedHashMap<String, String>()
    private val args = ArrayList<String>()
    private val binds = ArrayList<Bind>()
    private lateinit var root: Path
    private lateinit var host: Path
    private lateinit var flavor: Path
    private lateinit var build: Path
    private lateinit var shared: Path
    private lateinit var localPackages: Path
    private lateinit var image: String

    internal fun configureBuild(config: OpenWrt, targets: List<String>) {
        this.config = config
        val props = project.providers
        root = project.rootDir.toPath()
        flavor = project.projectDir.toPath()
        build = project.layout.buildDirectory.get().asFile.toPath()
        shared = project.rootProject.layout.buildDirectory.get().asFile.toPath()
        host = Path.of(props.gradleProperty("openwrt.hostProjectDir").getOrElse(root.toString()))
        localPackages = root.resolve(props.gradleProperty("openwrt.localPackagesDir").getOrElse("../openwrt-packages"))
        image = props.gradleProperty("openwrt.image").getOrElse("openwrt-action:local")
        project.gradle.taskGraph.whenReady {
            if (!hasTask(this@Docker)) return@whenReady
            FlavorPlugin.resolve(project, config, options)
            targets.map { "${project.path}:$it" }.filter { hasTask(it) }.forEach { args.add(it) }
            if (args.isEmpty()) throw GradleException("Select a flavor task, e.g. ${project.path}:firmware")
            args.addAll(listOf("--no-daemon", "--console=plain"))
            if (project.gradle.startParameter.isOffline) args.add("--offline")
            options.forEach { (key, value) -> args.add("-P$key=$value") }
        }
    }

    private fun mount(source: Path, target: String, readOnly: Boolean) {
        if (!readOnly) Files.createDirectories(source)
        val mapped = host.resolve(root.relativize(source)).normalize()
        binds.add(Bind(mapped.toString(), Volume(target), if (readOnly) AccessMode.ro else AccessMode.rw))
    }

    private fun mounts() {
        if (!host.isAbsolute) throw GradleException("openwrt.hostProjectDir must be absolute")
        files.delete {
            if (options["buildCache"] == "false") delete(build.resolve("cache/compile"))
            if (options["gitCache"] == "false") delete(build.resolve("cache/git"))
        }
        mount(root, "/workspace", false)
        mount(root.resolve("build-logic/build/container-libs"), "/mnt/plugin-libs", true)
        mount(shared.resolve("docker/gradle-home"), "/mnt/gradle", false)
        mount(shared.resolve("docker/project-cache"), "/workspace/.gradle", false)
        mount(flavor, "/mnt/flavor", true)
        mount(build, "/mnt/build", false)
        val cache = build.resolve("cache/compile/ref-${config.ref.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
        listOf("download", "mirror", "ccache", "log").forEach { Files.createDirectories(cache.resolve(it)) }
        mount(cache, "/var/cache/openwrt", false)
        listOf("download", "mirror", "ccache").forEach { mount(shared.resolve("cache/$it"), "/var/cache/openwrt/$it", false) }
        mount(build.resolve("logs"), "/var/cache/openwrt/log", false)
        if (options["localPackages"] == "true") mount(localPackages, "/mnt/openwrt-packages", true)
        for (extra in config.mounts) {
            if (extra.whenOption != null && options[extra.whenOption] != "true") continue
            mount(root.resolve(extra.source), extra.target, extra.readOnly)
        }
    }

    override fun runRemoteCommand() {
        val tty = options["menuconfig"] == "true"
        if (tty && System.getenv("OPENWRT_TTY") == null) {
            throw GradleException("menuconfig requires a terminal. Use ./gradlew in a TTY.")
        }
        mounts()
        val user = UnixSystem()
        val client = dockerClient
        val container = client.createContainerCmd(image)
            .withHostConfig(HostConfig.newHostConfig().withInit(true).withBinds(binds))
            .withUser("${user.uid}:${user.gid}")
            .withEnv(
                "HOME=/tmp",
                "LC_ALL=C.UTF-8",
                "OPENWRT_IN_DOCKER=true",
                "GRADLE_USER_HOME=/mnt/gradle",
                "TERM=${System.getenv("TERM") ?: "xterm"}",
            )
            .withWorkingDir("/workspace")
            .withEntrypoint("./gradlew")
            .withCmd(args)
            .withTty(tty)
            .withStdinOpen(tty)
            .withAttachStdin(tty)
            .withAttachStdout(true)
            .withAttachStderr(true)
            .exec()
            .id
        try {
            client.startContainerCmd(container).exec()
            if (tty) {
                attachTerminal(client, container)
            } else {
                object : ResultCallback.Adapter<Frame>() {
                    override fun onNext(frame: Frame) {
                        System.out.writeBytes(frame.payload)
                        System.out.flush()
                    }
                }.use { logs ->
                    client.logContainerCmd(container)
                        .withStdOut(true).withStdErr(true).withFollowStream(true).withTailAll()
                        .exec(logs).awaitCompletion()
                }
            }
            WaitContainerResultCallback().use { wait ->
                val status = client.waitContainerCmd(container).exec(wait).awaitStatusCode()
                if (status != 0) throw GradleException("Container Gradle failed (exit $status)")
            }
        } finally {
            client.removeContainerCmd(container).withForce(true).exec()
        }
    }

    private fun stty(tty: File, vararg args: String): String {
        val process = ProcessBuilder(listOf("stty") + args).redirectInput(tty).redirectErrorStream(true).start()
        val result = String(process.inputStream.readAllBytes()).trim()
        if (process.waitFor() != 0) throw IOException("stty: $result")
        return result
    }

    private fun attachTerminal(client: DockerClient, id: String) {
        val tty = File(System.getenv("OPENWRT_TTY"))
        val settings = stty(tty, "-g")
        val (rows, cols) = stty(tty, "size").split(" ").map { it.toInt() }
        client.resizeContainerCmd(id).withSize(if (rows > 0) rows else 24, if (cols > 0) cols else 80).exec()
        try {
            FileInputStream(tty).use { input ->
                FileOutputStream(tty).use { output ->
                    object : ResultCallback.Adapter<Frame>() {
                        override fun onNext(frame: Frame) {
                            try { output.write(frame.payload) } catch (e: IOException) { throw UncheckedIOException(e) }
                        }
                    }.use { callback ->
                        stty(tty, "raw", "-echo")
                        client.attachContainerCmd(id)
                            .withLogs(true).withFollowStream(true)
                            .withStdIn(input).withStdOut(true).withStdErr(true)
                            .exec(callback).awaitCompletion()
                    }
                }
            }
        } finally {
            stty(tty, settings)
        }
    }
}
