package openwrt

import org.gradle.api.GradleException
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes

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

    fun path(relative: String): Path = workDir.resolve(relative)

    fun delete(vararg paths: String) {
        for (p in paths) {
            val target = path(p)
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) continue
            log("==> delete $p")
            deleteTree(target)
        }
    }

    fun copy(from: String, to: String, exclude: Set<String> = emptySet()) {
        val src = path(from)
        val dst = path(to)
        if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) {
            throw GradleException("Source path does not exist: $from ($src)")
        }
        log("==> copy $from -> $to")
        copyTree(src, dst, exclude)
    }

    fun replace(from: String, to: String, exclude: Set<String> = emptySet()) {
        delete(to)
        copy(from, to, exclude)
    }

    fun replaceText(file: String, target: String, replacement: String) {
        val targetPath = path(file)
        if (!Files.isRegularFile(targetPath)) {
            throw GradleException("File not found: $file ($targetPath)")
        }
        log("==> replaceText $file")
        val content = Files.readString(targetPath, StandardCharsets.UTF_8)
        Files.writeString(targetPath, content.replace(target, replacement), StandardCharsets.UTF_8)
    }

    fun replaceRegex(file: String, regex: String, replacement: String) {
        val targetPath = path(file)
        if (!Files.isRegularFile(targetPath)) {
            throw GradleException("File not found: $file ($targetPath)")
        }
        log("==> replaceRegex $file")
        val content = Files.readString(targetPath, StandardCharsets.UTF_8)
        Files.writeString(targetPath, content.replace(Regex(regex), replacement), StandardCharsets.UTF_8)
    }

    fun appendText(file: String, content: String) {
        val targetPath = path(file)
        targetPath.parent?.let { Files.createDirectories(it) }
        log("==> appendText $file")
        Files.writeString(
            targetPath,
            content,
            StandardCharsets.UTF_8,
            StandardOpenOption.CREATE,
            StandardOpenOption.APPEND,
        )
    }

    fun writeText(file: String, content: String) {
        val targetPath = path(file)
        targetPath.parent?.let { Files.createDirectories(it) }
        log("==> writeText $file")
        Files.writeString(targetPath, content, StandardCharsets.UTF_8)
    }

    fun run(code: String) {
        if (code.isNotBlank()) runner(workDir, code)
    }

    fun exec(vararg args: String) {
        run(args.joinToString(" ") { quote(it) })
    }

    internal companion object {
        fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

        fun deleteTree(target: Path) {
            if (Files.isSymbolicLink(target) || !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                Files.deleteIfExists(target)
                return
            }
            Files.walkFileTree(
                target,
                object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }

        fun copyTree(src: Path, dst: Path, exclude: Set<String> = emptySet()) {
            if (Files.isSymbolicLink(src)) {
                dst.parent?.let { Files.createDirectories(it) }
                Files.deleteIfExists(dst)
                Files.createSymbolicLink(dst, Files.readSymbolicLink(src))
                return
            }
            if (!Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS)) {
                dst.parent?.let { Files.createDirectories(it) }
                Files.copy(
                    src,
                    dst,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.COPY_ATTRIBUTES,
                    LinkOption.NOFOLLOW_LINKS,
                )
                return
            }
            Files.walkFileTree(
                src,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (dir != src && dir.fileName.toString() in exclude) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        Files.createDirectories(dst.resolve(src.relativize(dir)))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (file.fileName.toString() in exclude) {
                            return FileVisitResult.CONTINUE
                        }
                        val target = dst.resolve(src.relativize(file))
                        if (attrs.isSymbolicLink) {
                            Files.deleteIfExists(target)
                            Files.createSymbolicLink(target, Files.readSymbolicLink(file))
                        } else {
                            Files.copy(
                                file,
                                target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.COPY_ATTRIBUTES,
                                LinkOption.NOFOLLOW_LINKS,
                            )
                        }
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
    }
}
