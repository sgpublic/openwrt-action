package openwrt

import org.gradle.api.GradleException
import java.nio.file.Files
import java.nio.file.Path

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
        ).filter { Files.isRegularFile(path(it)) }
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
