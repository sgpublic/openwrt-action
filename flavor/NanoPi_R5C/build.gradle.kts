plugins { id("openwrt.flavor") }

openwrt {
    ref = "v24.10.1"

    diyPart1 {
        if (option("localPackages") == "true") {
            replace("/mnt/openwrt-packages", "package/sgpublic", exclude = setOf(".git"))
        } else {
            github("sgpublic/openwrt-packages", "package/sgpublic", "master")
        }
        github("sbwml/packages_lang_golang", "custom-feeds/packages-sbwml/lang/golang", "24.x")
        github("immortalwrt/luci", "custom-feeds/luci-immortalwrt", "openwrt-24.10")
        github("coolsnowwolf/lede", "custom-feeds/lede", "master")
        github("jerrykuku/luci-theme-argon", "package/jerrykuku/luci-theme-argon")
        github("jerrykuku/luci-app-argon-config", "package/jerrykuku/luci-app-argon-config")
    }

    diyPart2 {
        defaultTheme("luci-theme-argon")
        delete("feeds/packages/net/frp")
        replace("custom-feeds/packages-sbwml/lang/golang", "feeds/packages/lang/golang")
        delete("package/lede-mt")
        copy("custom-feeds/lede/package/lean/mt/drivers/mt7615d", "package/lede-mt/mt7615d")
        copy("custom-feeds/lede/package/lean/mt/drivers/mt_wifi", "package/lede-mt/mt_wifi")
        replace("custom-feeds/luci-immortalwrt/applications/luci-app-zerotier", "feeds/luci/applications/luci-app-zerotier")
    }
}
