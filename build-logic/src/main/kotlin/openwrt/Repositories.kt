package openwrt

import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.TransportException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.TagOpt
import org.gradle.api.GradleException
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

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

    fun checkout(
        cache: Path,
        url: String,
        version: String,
        log: (String) -> Unit = ::println,
    ): Path {
        val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(StandardCharsets.UTF_8))
        val dir = cache.resolve(HexFormat.of().formatHex(hash))
        Files.createDirectories(dir)
        Git.init().setDirectory(dir.toFile()).call().use { git ->
            val repo = git.repository
            val config = repo.config
            config.setString("remote", "origin", "url", url)
            config.save()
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
                    Thread.sleep(1000L shl attempt)
                    attempt++
                }
            }
        }
    }
}
