plugins { id("openwrt.flavor") }

openwrt {
    ref = "main"

    diyPart1 {
        github("sundaqiang/openwrt-packages", "package/sundaqiang", "master")
        github("vernesong/OpenClash", "package/OpenClash")
        if (option("localPackages") == "true") {
            replace("/mnt/openwrt-packages", "package/sgpublic", exclude = setOf(".git"))
        } else {
            github("sgpublic/openwrt-packages", "package/sgpublic", "master")
        }
        github("EasyTier/luci-app-easytier", "package/EasyTier")
        github("anothaDev/luci-theme-vantage", "package/vantage")
        github("sbwml/luci-app-mosdns", "package/sbwml-mosdns")
    }

    diyPart2 {
        defaultTheme("luci-theme-vantage")
        delete("feeds/packages/net/frp")
    }
}
