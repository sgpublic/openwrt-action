# OpenWrt Action

每个设备是一个 Gradle 子项目。需要 Linux、JDK 17–25（推荐 21）和 Docker Engine API 访问权限。使用普通用户运行，容器沿用当前 UID/GID。构建插件直接调用 Docker API，不需要宿主机安装 Docker CLI、Git 或 Gradle。

```bash
./gradlew firmware                           # 交互选择一个设备和选项
./gradlew :beelink-eq12:firmware            # 无需交互，复用缓存
./gradlew :tenda-be12-pro:firmwareFresh     # 清除该模块 Git 和编译缓存再构建
./gradlew :beelink-eq12:firmware -Pthreads=8 -Pmenuconfig=true
./gradlew :beelink-eq12:tasks --all
```

产物在 `flavor/<原目录名>/build/outputs/bin/`，最终配置在 `build/outputs/.config`，Shell 阶段日志在 `build/logs/`（均相对该设备目录）。

## 两层 Gradle 如何配合

1. 外层 Gradle 解析设备、预设和参数。`com.bmuschko.docker-remote-api` 的 `createDockerfile` 任务生成 `build/docker/image/Dockerfile`，`buildDockerImage` 构建包含 JDK 21 和 OpenWrt 编译依赖的 `openwrt-action:local`。
2. 每个选中的设备启动一个容器。外层把项目挂到 `/workspace`，在容器内运行 `./gradlew`，传入同名任务和解析后的选项。容器内的 `OPENWRT_IN_DOCKER=true` 使插件注册实际构建阶段，不再启动 Docker，也无需挂载 Docker Socket。
3. 内层 Gradle 使用 JGit 准备源码、执行 Feeds、补丁、配置、编译和自定义任务。外层转发日志、终端和退出状态，任务结束后移除容器。`menuconfig` 需要从真实终端运行。

使用 `./gradlew` 时外层会把当前已校验的 Wrapper 发行包复制到容器专用缓存，并只读挂载插件所需的依赖 JAR，避免内层重复下载。Gradle 的离线模式不限制 JGit、Feeds 或 `make download` 访问网络。

## 宿主机路径

直接在 Docker 宿主机上运行无需配置。如果 Gradle 运行在挂载了 Docker Socket 的容器内，只需在**根目录 `gradle.properties`** 写一行，值为 Docker 守护进程所在机器上本项目的绝对路径：

```properties
openwrt.hostProjectDir=/path/on/host/openwrt-action
```

该文件已被 Git 忽略，参见 `gradle.properties.example`。插件使用相对路径映射目录，不需要在 Gradle 容器中也创建这个绝对路径。`openwrt.localPackagesDir` 默认是根项目旁的 `../openwrt-packages`，启用 `-PlocalPackages=true` 时才挂载。自定义路径也应在两个环境中保持相同的相对位置。

| Gradle 侧目录 | 容器路径 | 用途 |
| --- | --- | --- |
| 项目根目录 | `/workspace` | 同一套 Gradle 项目，Gradle 9 要求项目目录可写 |
| 根项目 `build/docker/gradle-home` | `/mnt/gradle` | 内层 `GRADLE_USER_HOME` |
| 根项目 `build/docker/project-cache` | `/workspace/.gradle` | 内层项目缓存 |
| `build-logic/build/container-libs` | `/mnt/plugin-libs` | 外层预编译的插件 JAR 与依赖，只读 |
| 设备目录 | `/mnt/flavor` | 配置与脚本的只读挂载入口 |
| 设备 `build/` | `/mnt/build` | 工作区、Git 缓存、产物 |
| 设备 `build/cache/compile/ref-<版本>/` | `/var/cache/openwrt` | 设备及版本独立的编译目录、工具链和二进制 |
| 根项目 `build/cache/{download,mirror,ccache}` | `/var/cache/openwrt/` 下对应子目录 | 跨设备共享 |
| 设备 `build/logs` | `/var/cache/openwrt/log` | 日志 |

## 设备与阶段

| 任务前缀 | 配置目录 | OpenWrt |
| --- | --- | --- |
| `:beelink-eq12:` | `BeeLink_EQ12` | v25.12.7 |
| `:cudy-tr3000:` | `Cudy_TR3000` | v24.10.5 |
| `:nanopi-r5c:` | `NanoPi_R5C` | v24.10.1 |
| `:phicomm-k2p:` | `Phicomm_K2P` | v24.10.3 |
| `:tenda-be12-pro:` | `Tenda_BE12_Pro` | main |
| `:utm-apple-silicon:` | `UTM_Apple_Silicon` | v25.12.2 |
| `:xiaomi-ax3000t:` | `Xiaomi_AX3000T` | v24.10.5 |

**注意：** 原 `NanoPi_R5C/origin.config` 选择的是 Phicomm K2P（MT7621），不是 R5C。迁移保留该文件，修正设备配置前不要将此产物用于 R5C。

每个阶段会运行前置任务。例如 `./gradlew :beelink-eq12:configure` 会从拉取源码开始，执行到 `make defconfig`。`--dry-run` 只显示外层的镜像及容器调度任务。容器内的任务链为：

```text
cloneSource → diyPart1 → updateFeeds → diyPart2 → applyPatches → installFeeds (prepare)
→ configure → download → copyFiles → compile → collectArtifacts (firmware)
→ publish（仅显式调用）
```

`diyPart1` 在 `updateFeeds` 之前执行（拉取自定义仓库、修改 `feeds.conf.default` 等）；`diyPart2` 在 `updateFeeds` 之后执行（修改默认主题、删除/替换/复制包、文本替换等）。`diy-part2-patches/*.{patch,diff}` 在安装 Feeds 前以 `patch -p1` 应用；`patches/` 在下载后复制进源码。每次构建从缓存重新创建工作副本。`:设备:menuconfig` 会打开终端菜单并保存配置；要在同次编译中使用菜单，请用 `:设备:firmware -Pmenuconfig=true`。需要永久保留的改动请合并到 `origin.config`。

## 参数和预设

| `-P` 参数 | 默认值 | 作用 |
| --- | --- | --- |
| `buildCache` | `true` | 设为 `false` 在开始时清除该模块编译缓存 |
| `gitCache` | `true` | 设为 `false` 在开始时清除该模块 Git 和 Feeds 缓存 |
| `localPackages` | `false` | 挂载宿主机本地软件包目录到 `/mnt/openwrt-packages` |
| `menuconfig` | `false` | 在配置阶段运行 `make menuconfig` |
| `threads` | `auto` | `nproc` 或正整数 |

优先级：`-Pthreads=4` 等显式值 > 交互输入 > 任务预设 > `gradle.properties` 中的 `openwrt.threads` 等默认值 > 内置默认值。设置 `openwrt.image` 可以直接使用已有的兼容镜像（需含 JDK 和编译依赖），跳过镜像构建。同一模块一次只能选择一个预设。不要在多个进程中同时构建同一个模块。

## 新增设备和自定义 DSL

在 `flavor/` 下新建目录，放入 `origin.config` 和 `build.gradle.kts` 即可。目录名转小写、下划线转连字符后即为模块名。无需编写 Shell 脚本，全部逻辑通过 Kotlin DSL 完成：

```kotlin
import openwrt.Stage

plugins { id("openwrt.flavor") }

openwrt {
    source = "https://github.com/openwrt/openwrt.git"
    ref = "v25.12.7"
    option("edition", "固件类型", "full", "lite", "full")
    preset("Lite", mapOf("edition" to "lite", "threads" to 4))
    environment("CUSTOM_IP", "192.168.6.1")
    // mount("../my-files", "/mnt/custom", readOnly = true, whenOption = "localPackages")

    diyPart1 {
        if (option("localPackages") == "true") {
            replace("/mnt/openwrt-packages", "package/sgpublic", exclude = setOf(".git"))
        } else {
            github("sgpublic/openwrt-packages", "package/sgpublic", "master")
        }
        github("anothaDev/luci-theme-vantage", "package/vantage")
        github("sundaqiang/openwrt-packages", "package/sundaqiang", "master")
        // feed("src-git", "custom", "https://github.com/example/custom-feed.git")
    }

    diyPart2 {
        defaultTheme("luci-theme-vantage")
        delete("feeds/packages/net/frp")
        // replace("custom-feeds/packages-sbwml/lang/golang", "feeds/packages/lang/golang")
        // copy("custom-feeds/lede/package/lean/mt/drivers/mt7615d", "package/lede-mt/mt7615d")
        // replaceText("package/base-files/files/bin/config_generate", "192.168.1.1", "192.168.6.1")
    }

    before(Stage.COMPILE) {
        if (option("edition") == "lite") exec("echo", "Lite build")
        run("git rev-parse HEAD > /mnt/build/outputs/revision")
    }
    // after(Stage.CONFIGURE) { ... }
    // replace(Stage.COMPILE) { ... }
    // disable(Stage.APPLY_PATCHES)
    containerTask("checkTools") { exec("make", "--version") }
}
```

阶段名见 `build-logic/src/main/kotlin/openwrt/Stage.kt`。`diyPart1`、`diyPart2` 以及任意阶段的 `before` / `after` / `replace` / `containerTask` 均支持纯 JVM 文件与文本操作（`delete`、`copy`、`replace`、`replaceText`、`replaceRegex`、`appendText`、`writeText`、以及 `workDir` / `flavorDir` / `buildDir` 路径访问），也可通过 `run()` 执行 Bash 或 `exec()` 按独立参数执行命令；所有操作按书写顺序即时执行并统一记录到 `build/logs/<阶段>.log`。工作目录为设备的 `build/workspace/openwrt`（`cloneSource` 之前为其父目录）。选项以大写下划线环境变量传入（如 `LOCAL_PACKAGES`、`EDITION`），`origin.config` 支持 `envsubst`。独立 `containerTask` 不自动拉取源码。

`github()` 省略版本时由 JGit 查询远端引用，按数字段比较版本（可带 `v` 前缀和 `-rN` 后缀），排除预发布及设备专属标签。没有匹配标签则使用远端 HEAD，网络错误重试后终止。不调用 GitHub API。也可显式传分支、`refs/tags/...`、完整提交哈希，或使用 `git(url, destination, version)`。Git 标签不等同于 GitHub Release。OpenWrt 自带的 Feeds 和 Makefile 仍可使用镜像中的 Git。

## 清理与测试

```bash
./gradlew :beelink-eq12:clean            # 工作区、日志、产物，保留缓存
./gradlew :beelink-eq12:cleanBuildCache  # 该设备的编译缓存
./gradlew :beelink-eq12:cleanGitCache    # 该设备的源码、软件包及 Feeds 缓存
./gradlew cleanDownloadCache             # 共享下载与镜像缓存
./gradlew cleanCompilerCache             # 共享 ccache
./gradlew cleanAll                       # 所有设备及根项目的 build 目录
./gradlew buildDockerImage
bash tests/smoke.sh                      # 容器内运行时加参数：宿主机项目绝对路径
```

测试脚本需要宿主机 Git 来创建本地测试仓库，使用小型 Makefile 验证完整任务链，不编译 OpenWrt 工具链。安装 Python 3 时还会通过伪终端测试 `menuconfig` 输入。GitHub Actions 的 **Build OpenWrt** 工作流可选择设备并上传产物，发布 Release 需勾选 `release`。
