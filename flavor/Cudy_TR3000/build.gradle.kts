plugins { id("openwrt.flavor") }

openwrt {
    ref = "v24.10.5"

    diyPart1 {
        github("sundaqiang/openwrt-packages", "package/sundaqiang", "master")
        github("vernesong/OpenClash", "package/OpenClash")
        if (option("localPackages") == "true") {
            replace("/mnt/openwrt-packages", "package/sgpublic", exclude = setOf(".git"))
        } else {
            github("sgpublic/openwrt-packages", "package/sgpublic", "master")
        }
        github("sbwml/packages_lang_golang", "custom-feeds/packages-sbwml/lang/golang", "24.x")
        github("EasyTier/luci-app-easytier", "package/EasyTier")
        github("jerrykuku/luci-theme-argon", "package/jerrykuku/luci-theme-argon")
        github("jerrykuku/luci-app-argon-config", "package/jerrykuku/luci-app-argon-config")
        github("sbwml/luci-app-mosdns", "package/sbwml-mosdns")
    }

    diyPart2 {
        defaultTheme("luci-theme-argon")
        delete("feeds/packages/net/frp")
        replace("custom-feeds/packages-sbwml/lang/golang", "feeds/packages/lang/golang")
    }
}
