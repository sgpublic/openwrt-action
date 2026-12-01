# Raspberry Pi 4 Model B

适用于 Raspberry Pi 4B（含 4 GB 内存型号），使用 64 位
`bcm27xx/bcm2711` 的 `rpi-4` 设备配置，固定 OpenWrt `v25.12.6`。

## 编译

按照仓库首页配置 Docker 编译环境，运行 `builder/local_builder.sh`，
在风味选择器中选择 `RaspberryPi_4B`。

此风味只使用 OpenWrt 官方软件源，包含 LuCI 和 HTTPS 支持，保留上游网络默认设置。
无需本地第三方软件包目录。根分区设置为 512 MiB，不会自动占满整张 SD 卡。
产物位于 `flavor/RaspberryPi_4B/outputs/bin/`。

## SD 卡首次安装

选择 `openwrt-25.12.6-bcm27xx-bcm2711-rpi-4-squashfs-factory.img.gz`，
根据同目录 `sha256sums` 校验下载文件后，使用支持压缩镜像的烧录工具
（如 Raspberry Pi Imager 的“Use custom”）写入整张 SD 卡。
烧录会清除卡上原有数据；写入完成后安全弹出，再插入断电的树莓派。
首次安装请使用 `factory` 镜像，后续通过 OpenWrt 升级使用 `sysupgrade` 镜像。

## 首次启动

1. 用网线将电脑直接连接到树莓派的板载以太网口，然后通电。
2. 等待启动完成，电脑通过 DHCP 获取地址；必要时手动设置为
   `192.168.1.2/24`。
3. 打开 <http://192.168.1.1> 或执行 `ssh root@192.168.1.1`。
4. 默认没有 root 密码，请首先设置密码。Wi-Fi 默认关闭。

板载网口默认属于 LAN，并提供 DHCP 服务。首次初始化时请与现有路由器 LAN
隔离，避免地址或 DHCP 冲突。此风味不预设 WAN；如需作为路由器使用，
请另行配置 USB 网卡或 VLAN 等上网接口。

## 上游参考

- [OpenWrt 25.12.6 官方 Pi 4 下载目录](https://downloads.openwrt.org/releases/25.12.6/targets/bcm27xx/bcm2711/)
- [rpi-4 设备定义](https://github.com/openwrt/openwrt/blob/v25.12.6/target/linux/bcm27xx/image/Makefile)
- [板载网口的 LAN 默认设置](https://github.com/openwrt/openwrt/blob/v25.12.6/target/linux/bcm27xx/base-files/etc/board.d/02_network)
