package openwrt

import java.nio.file.Path

/** DSL context for diy-part1 (after cloneSource, before updateFeeds). */
class DiyPart1 internal constructor(
    options: Map<String, String>,
    workDir: Path,
    flavorDir: Path,
    buildDir: Path,
    runner: (Path, String) -> Unit,
    log: (String) -> Unit,
) : Commands(options, workDir, flavorDir, buildDir, runner, log) {
    fun github(
        slug: String,
        dest: String,
        version: String = "latest-tag",
        localOverride: String? = null,
    ) {
        git("https://github.com/$slug.git", dest, version, localOverride)
    }

    fun git(
        url: String,
        dest: String,
        version: String,
        localOverride: String? = null,
    ) {
        if (localOverride != null && option("localPackages") == "true") {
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
