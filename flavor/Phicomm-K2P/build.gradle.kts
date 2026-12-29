plugins { id("openwrt.flavor") }

openwrt {
    ref = "v24.10.3"

    diyPart1 {
        if (option("localPackages") == "true") {
            replace("/mnt/openwrt-packages", "package/sgpublic", exclude = setOf(".git"))
        } else {
            github("sgpublic/openwrt-packages", "package/sgpublic", "master")
        }
        github("jerrykuku/luci-theme-argon", "package/jerrykuku/luci-theme-argon")
        github("jerrykuku/luci-app-argon-config", "package/jerrykuku/luci-app-argon-config")
    }

    diyPart2 {
        defaultTheme("luci-theme-argon")
    }
}
