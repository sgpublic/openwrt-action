#!/usr/bin/env bash
# Exercise the full Gradle/Docker pipeline without downloading an OpenWrt toolchain.
set -euo pipefail
cd "$(dirname "$0")/.."
root=$PWD
mkdir -p build
tmp=$(mktemp -d "$root/build/smoke.XXXXXX")
trap 'rm -rf "$tmp"' EXIT
host=${1:-$root}
module="$tmp/flavor/Test_Router"
mkdir -p "$module"/{patches,diy-part2-patches}
cp -r gradlew gradle build.gradle.kts settings.gradle.kts "$tmp/"
mkdir "$tmp/build-logic"
cp -r build-logic/{src,*.gradle.kts} "$tmp/build-logic/"
cp tests/fixture.gradle.kts "$module/build.gradle.kts"
echo 'TEST=$EDITION' > "$module/origin.config"
echo extra > "$module/patches/extra"
cat > "$module/diy-part2-patches/change.patch" <<'EOF'
--- a/marker
+++ b/marker
@@ -1 +1 @@
-original
+patched
EOF
mkdir -p "$tmp/local-pkg/.git"
echo local-copy > "$tmp/local-pkg/version"
echo secret > "$tmp/local-pkg/.git/secret"
src="$tmp/source"
git init -q -b main "$src"
mkdir -p "$src/scripts"
cat > "$src/scripts/feeds" <<'EOF'
#!/bin/bash
mkdir -p feeds
if [[ "$1" == "update" && "$2" == "-a" ]]; then
  mkdir -p feeds/luci/collections/{luci,luci-nginx} feeds/packages/net/frp
  echo 'LUCI_DEPENDS:=+luci-theme-bootstrap' > feeds/luci/collections/luci/Makefile
  echo 'LUCI_DEPENDS:=+luci-theme-bootstrap' > feeds/luci/collections/luci-nginx/Makefile
  echo 'frp' > feeds/packages/net/frp/Makefile
fi
echo "$@" >> feeds/calls
EOF
chmod +x "$src/scripts/feeds"
cat > "$src/Makefile" <<'EOF'
all:
	grep -qx patched marker
	grep -qx extra extra
	grep -qx hook hook
	grep -qx 'install -a' feeds/calls
	grep -qx 'src-git custom https://example.invalid/custom.git' feeds.conf.default
	grep -qx 'LUCI_DEPENDS:=+luci-theme-argon' feeds/luci/collections/luci/Makefile
	grep -qx 'LUCI_DEPENDS:=+luci-theme-argon' feeds/luci/collections/luci-nginx/Makefile
	test ! -e feeds/packages/net/frp
	grep -qx good feeds/packages/replaced/version
	grep -qx old copied-version
	grep -qx after text-target
	grep -qx good package/example/version
	grep -qx old package/pinned/version
	test -f package/example/界面.txt
	test -f downloaded
	mkdir -p bin/targets/test/device/packages
	cp .config bin/targets/test/device/test.bin
	cp package/local/version bin/targets/test/device/local-version
	test ! -e package/local/.git/secret
defconfig:
	test -s .config
menuconfig:
	test -t 0 && test -t 1
	@echo INPUT_READY
	timeout 15 grep -qx keypress -m1
	echo TTY_OK >> .config
download:
	touch downloaded
EOF
echo original > "$src/marker"
echo before > "$src/text-target"
touch "$src/界面.txt"
commit() {
    echo "$1" > "$src/version"
    git -C "$src" add .
    git -C "$src" -c user.name=Test -c user.email=test@example.org commit -qm "$1"
    git -C "$src" tag "$2"
}
commit old v1.9
commit good v1.10
commit prerelease v2.0-rc1

build() {
    ./gradlew --offline --console plain -p "$tmp" \
        "-Popenwrt.hostProjectDir=${host%/}/${tmp#"$root"/}" \
        -Popenwrt.image=openwrt-action:local "$@"
}
build :test-router:firmwareLite
grep -qx TEST=lite "$module/build/outputs/bin/test.bin"
grep -qx old "$module/build/outputs/bin/local-version"
test ! -d "$module/build/outputs/bin/packages"
build :test-router:firmware -PlocalPackages=true
grep -qx local-copy "$module/build/outputs/bin/local-version"
build :test-router:clean
test ! -d "$module/build/outputs"
test -d "$module/build/cache/git/repos"
printf '1\n\n\n\n\n2\nfull\n' | build firmware
grep -qx TEST=full "$module/build/outputs/bin/test.bin"
build :test-router:checkMounts
if command -v python3 >/dev/null; then
    python3 - ./gradlew --offline --console plain -p "$tmp" \
        "-Popenwrt.hostProjectDir=${host%/}/${tmp#"$root"/}" \
        -Popenwrt.image=openwrt-action:local :test-router:menuconfig <<'PY'
import os, pty, select, subprocess, sys
master, slave = pty.openpty()
child = subprocess.Popen(sys.argv[1:], stdin=slave, stdout=slave, stderr=slave)
os.close(slave)
received = b""
try:
    while b"INPUT_READY" not in received:
        if not select.select([master], [], [], 90)[0]:
            raise TimeoutError("menuconfig did not request input")
        chunk = os.read(master, 4096)
        sys.stdout.buffer.write(chunk)
        received += chunk
    os.write(master, b"keypress\n")
    sys.exit(child.wait(timeout=45))
finally:
    os.close(master)
    if child.poll() is None:
        child.terminate()
PY
    grep -qx TTY_OK "$module/build/outputs/.config"
    echo "menuconfig received keyboard input"
fi
echo "Gradle/Docker smoke test passed"
