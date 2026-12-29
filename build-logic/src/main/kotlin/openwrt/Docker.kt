package openwrt

import com.bmuschko.gradle.docker.tasks.AbstractDockerRemoteApiTask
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
        // Clear caches before binding them: deleting an active bind mount would leave it detached.
        files.delete {
            if (options["buildCache"] == "false") delete(build.resolve("cache/compile"))
            if (options["gitCache"] == "false") delete(build.resolve("cache/git"))
        }
        // Gradle 9 requires all included project directories to be writable.
        mount(root, "/workspace", false)
        mount(root.resolve("build-logic/build/container-libs"), "/mnt/plugin-libs", true)
        mount(shared.resolve("docker/gradle-home"), "/mnt/gradle", false)
        mount(shared.resolve("docker/project-cache"), "/workspace/.gradle", false)
        mount(flavor, "/mnt/flavor", true)
        mount(build, "/mnt/build", false)
        val cache = build.resolve("cache/compile/ref-${config.ref.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
        for (dir in listOf("download", "mirror", "ccache", "log")) {
            Files.createDirectories(cache.resolve(dir))
        }
        mount(cache, "/var/cache/openwrt", false)
        for (dir in listOf("download", "mirror", "ccache")) {
            mount(shared.resolve("cache/$dir"), "/var/cache/openwrt/$dir", false)
        }
        mount(build.resolve("logs"), "/var/cache/openwrt/log", false)
        if (options["localPackages"] == "true") {
            mount(localPackages, "/mnt/openwrt-packages", true)
        }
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
                Terminal.attach(client, container)
            } else {
                object : ResultCallback.Adapter<Frame>() {
                    override fun onNext(frame: Frame) {
                        System.out.writeBytes(frame.payload)
                        System.out.flush()
                    }
                }.use { logs ->
                    client.logContainerCmd(container)
                        .withStdOut(true)
                        .withStdErr(true)
                        .withFollowStream(true)
                        .withTailAll()
                        .exec(logs)
                        .awaitCompletion()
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
}
