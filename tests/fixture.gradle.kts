import openwrt.Stage

plugins { id("openwrt.flavor") }

openwrt {
    mount("source", "/mnt/source", true)
    mount("local-pkg", "/mnt/local-pkg", true, whenOption = "localPackages")
    source = "file:///mnt/source"
    ref = "main"
    option("edition", "Edition", "default", "default", "lite", "full")
    preset("Lite", mapOf("edition" to "lite"))

    diyPart1 {
        git(source, "package/example", "latest-tag")
        git(source, "package/pinned", "v1.9")
        if (option("localPackages") == "true") {
            replace("/mnt/local-pkg", "package/local", exclude = setOf(".git"))
        } else {
            git(source, "package/local", "v1.9")
        }
        feed("src-git", "custom", "https://example.invalid/custom.git")
    }

    diyPart2 {
        defaultTheme("luci-theme-argon")
        delete("feeds/packages/net/frp")
        replace("package/example", "feeds/packages/replaced")
        copy("package/pinned/version", "copied-version")
        replaceText("text-target", "before", "after")
    }

    before(Stage.UPDATE_FEEDS) { writeText("hook", "hook\n") }
    after(Stage.CONFIGURE) { exec("test", "-s", ".config") }
    containerTask("checkMounts") {
        run("test -w /mnt/build && test ! -w /mnt/flavor && test -w /var/cache/openwrt/download")
    }
}
