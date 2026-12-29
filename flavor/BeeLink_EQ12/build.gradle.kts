plugins { id("openwrt.flavor") }

openwrt {
    ref = "v25.12.7"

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
        github("sirpdboy/luci-app-taskplan", "package/sirpdboy-taskplan")
        github("sirpdboy/luci-app-ddns-go", "package/sirpdboy-ddns-go")
        github("sirpdboy/luci-app-eqosplus", "package/sirpdboy/luci-app-eqosplus")
    }

    diyPart2 {
        defaultTheme("luci-theme-vantage")
        delete("feeds/packages/net/frp")
    }
}
