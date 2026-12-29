package openwrt

enum class Stage(val task: String, internal val command: String) {
    CLONE_SOURCE("cloneSource", ""),
    DIY_PART1("diyPart1", ""),
    UPDATE_FEEDS(
        "updateFeeds",
        """
        cache=/mnt/build/cache/git/feeds
        if [[ -d "${'$'}cache" ]]; then cp -a "${'$'}cache" feeds; fi
        ./scripts/feeds update -a
        rm -rf "${'$'}cache"
        cp -a feeds "${'$'}cache"
        """.trimIndent(),
    ),
    DIY_PART2("diyPart2", ""),
    APPLY_PATCHES(
        "applyPatches",
        """
        shopt -s nullglob
        for file in /mnt/flavor/diy-part2-patches/*.{patch,diff}; do
            patch --batch --forward -p1 < "${'$'}file"
        done
        """.trimIndent(),
    ),
    INSTALL_FEEDS("installFeeds", "./scripts/feeds update -i\n./scripts/feeds install -a"),
    CONFIGURE(
        "configure",
        """
        envsubst < /mnt/flavor/origin.config > .config
        make defconfig
        if [[ "${'$'}MENUCONFIG" == true ]]; then make menuconfig; fi
        mkdir -p /mnt/build/outputs
        cp .config /mnt/build/outputs/.config
        """.trimIndent(),
    ),
    DOWNLOAD("download", "make download -j\"\${THREADS}\""),
    COPY_FILES("copyFiles", "if [[ -d /mnt/flavor/patches ]]; then cp -a /mnt/flavor/patches/. .; fi"),
    COMPILE("compile", "rm -rf /var/cache/openwrt/binary/targets\nmake -j\"\${THREADS}\" || make -j1 V=s"),
    COLLECT_ARTIFACTS(
        "collectArtifacts",
        """
        out=/mnt/build/outputs/bin
        rm -rf "${'$'}out"
        mkdir -p "${'$'}out"
        for dir in /var/cache/openwrt/binary/targets/*/*; do
            [[ -d "${'$'}dir" ]] || { echo 'No firmware output found' >&2; exit 1; }
            rsync -a --exclude=/packages/ "${'$'}dir/" "${'$'}out/"
        done
        """.trimIndent(),
    ),
    PUBLISH("publish", ""),
}
