plugins { id("openwrt.flavor") }

openwrt {
    ref = "v24.10.5"

    diyPart1 {
        if (option("localPackages") == "true") {
            replace("/mnt/openwrt-packages", "package/sgpublic", exclude = setOf(".git"))
        } else {
            github("sgpublic/openwrt-packages", "package/sgpublic", "master")
        }
        github("sbwml/packages_lang_golang", "custom-feeds/packages-sbwml/lang/golang", "24.x")
        github("EasyTier/luci-app-easytier", "package/EasyTier")
        github("immortalwrt/luci", "custom-feeds/luci-immortalwrt", "openwrt-24.10")
        github("jerrykuku/luci-theme-argon", "package/jerrykuku/luci-theme-argon")
        github("jerrykuku/luci-app-argon-config", "package/jerrykuku/luci-app-argon-config")
        github("sbwml/luci-app-mosdns", "package/sbwml-mosdns")
        github("sirpdboy/luci-app-taskplan", "package/sirpdboy-taskplan")
        github("sirpdboy/luci-app-ddns-go", "package/sirpdboy-ddns-go")
    }

    diyPart2 {
        defaultTheme("luci-theme-argon")
        replace("custom-feeds/packages-sbwml/lang/golang", "feeds/packages/lang/golang")
        replace("custom-feeds/luci-immortalwrt/applications/luci-app-zerotier", "feeds/luci/applications/luci-app-zerotier")
    }
}
