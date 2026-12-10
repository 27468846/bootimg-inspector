# BootImg Inspector · Boot 镜像解析

[![build](https://github.com/27468846/bootimg-inspector/actions/workflows/build.yml/badge.svg)](https://github.com/27468846/bootimg-inspector/actions/workflows/build.yml)
[![release](https://img.shields.io/github/v/release/27468846/bootimg-inspector)](https://github.com/27468846/bootimg-inspector/releases)
[![license](https://img.shields.io/github/license/27468846/bootimg-inspector)](LICENSE)
[![minSdk](https://img.shields.io/badge/minSdk-21-green)](app/build.gradle)
[![size](https://img.shields.io/badge/APK-33%20KB-blue)](https://github.com/27468846/bootimg-inspector/releases)

一个完全离线的 Android 小工具：手动选一个 `boot.img` / `vendor_boot.img` / 原始内核 `Image`，直接读出内核版本、编译时间、编译器、压缩格式、AVB 签名这些硬信息。

不需要 root，不需要网络，不申请任何权限，文件不上传。APK 约 33 KB，纯 Java + framework API，无第三方依赖。

## 目录

- [功能](#功能)
- [安装](#安装)
- [使用](#使用)
- [解析原理](#解析原理)
- [构建](#构建)
- [目录结构](#目录结构)
- [边界](#边界)
- [Roadmap](#roadmap)
- [贡献](#贡献)
- [许可](#许可)

## 功能

- **手动选文件**：系统文件选择器（SAF），任意目录、任意 `.img`；也能从文件管理器「用其他应用打开」
- **内核 uname**
  - `uname -r`：完整 release 串，如 `5.15.144-android13-8-00007-g53e1d8e261c2-ab11444882`
  - `uname -v`：镜像内原样版本时间串 `#1 SMP PREEMPT Tue Feb 13 18:52:32 UTC 2024`
  - `版本+时间串`：去 `#N` 前缀的紧凑写法 `SMP PREEMPT Tue Feb 13 18:52:32 UTC 2024`
  - 合成 `uname -a` 整行
  - 构建时间同时给出 UTC 与本机时区，可判断内核是否比 ROM 老
- **构建信息**：`#1 SMP PREEMPT`、clang/LLD 工具链、`build-user@build-host`、GKI 基线、commit 短哈希、`ab` build 号
- **镜像头**：boot v0/v1/v2/v3/v4、vendor_boot v3/v4；页大小、内核长度与偏移、ramdisk/second/dtb、cmdline、board、os_version 与安全补丁
- **压缩识别**：ARM64 原始 Image、GZIP、LZ4（含 legacy）、ZSTD、XZ、LZMA、BZIP2、CPIO、ELF
- **真正解压扫描**：内置 GZIP 与 LZ4 frame 解码器，压缩内核也能读到 banner，不是靠 strings 撞运气
- **AVB**：检测 `AVBf` footer，给出原始镜像大小、vbmeta 偏移与长度
- **结果处理**：长按单行复制、一键复制全部、分享文本；附文件 SHA-256 便于比对

## 安装

从 [Releases](https://github.com/27468846/bootimg-inspector/releases) 下载最新 APK 直接安装。

- `minSdk 21`（Android 5.0）以上，arm64 / arm 设备均可
- 签名方案 v1 + v2 + v3 全开，可直接覆盖升级
- 未上架任何应用商店，安装时需允许「未知来源」

## 使用

1. 打开 App，点「选择镜像文件」
2. 选中 `boot.img`（例如分区备份出来的 `boot_a.img`）
3. 看「内核」卡片里的 `uname -r` 与 `uname -v`；要发出去就点「复制全部」

选 `vendor_boot` 时不会显示内核，这是正常的：Android 13+ 的 GKI 把内核放 `boot`、ramdisk 与 cmdline 放 `vendor_boot`。

界面是单页结构：顶部标题、蓝色主按钮、下方按「内核 / 镜像头 / 文件」分卡片展示，每张卡片一个字段一行，等宽字体对齐，长按任意值即可复制。

## 解析原理

内核里的 `linux_banner` 形如：

```
Linux version <release> (<user@host>) (<clang ...>) #1 SMP PREEMPT Tue Feb 13 18:52:32 UTC 2024
```

扫描时跳过 `"Linux version %s (%s)"` 这类格式串——判定条件是 `Linux version ` 后面必须紧跟数字，因此永远取到真 banner。压缩内核先流过 GZIP / LZ4 解码器再扫描。

镜像头字段偏移：

| 字段 | boot v0–v2 | boot v3/v4 | vendor_boot v3/v4 |
| --- | --- | --- | --- |
| kernel_size | 0x08 | 0x08 | — |
| ramdisk_size | 0x10 | 0x0C | 0x18（vendor_ramdisk） |
| header_size | — | 0x14 | 0x830 |
| header_version | 0x28 | 0x28 | 0x08 |
| cmdline | 0x40 / 0x260 | 0x2C | 0x1C |
| 内核起点 | page_size | align(header_size, 4096) | — |

## 构建

Android Studio 直接打开即可（AGP 8.5.2 / compileSdk 34 / minSdk 21 / JDK 17）。

```bash
gradle assembleDebug
```

签名发布版（v1+v2+v3 全开，可被 MT 管理器与旧机型识别）：

```bash
keytool -genkeypair -keystore release.keystore -alias bootimg \
  -keyalg RSA -keysize 2048 -validity 10950

gradle assembleRelease \
  -PRELEASE_STORE_FILE=release.keystore \
  -PRELEASE_STORE_PASSWORD=*** \
  -PRELEASE_KEY_ALIAS=bootimg \
  -PRELEASE_KEY_PASSWORD=***
```

解析核心可以在电脑上直接验证（不需要 Android 环境）：

```bash
javac -d tools/out app/src/main/java/io/github/bootimginspector/BootParser.java \
      app/src/main/java/io/github/bootimginspector/Lz4FrameInputStream.java tools/TestMain.java
java -cp tools/out TestMain --selftest        # 合成镜像自检
java -cp tools/out TestMain boot_a.img        # 真实镜像
```

不想装 Gradle 时可用仓库内的 `build.sh`（aapt2 + javac + d8 + zipalign + apksigner），只需 build-tools 与 platform：

```bash
BT=/path/to/build-tools/34.0.0 PLATFORM=/path/to/android-34/android.jar ./build.sh
```

## 目录结构

```
.
├── app/src/main
│   ├── AndroidManifest.xml
│   ├── java/io/github/bootimginspector
│   │   ├── MainActivity.java         界面与结果渲染
│   │   ├── BootParser.java           镜像头 + banner 解析（纯 JVM，可脱机测试）
│   │   ├── Lz4FrameInputStream.java  LZ4 frame 解码（带 64KB 历史窗口）
│   │   └── UriSource.java            SAF 读取适配
│   └── res                           布局 / 主题 / 图标
├── tools/TestMain.java               解析核心的电脑端测试入口
├── build.sh                          无 Gradle 手工构建
└── .github/workflows                  CI
```

## 边界

- ZSTD / XZ / LZMA / BZIP2 只识别类型不解码，这几种压缩的内核读不到 banner（arm64 Android 内核实际只用 GZIP 或 LZ4）
- 加密镜像、MTK 私有头、带 GPT 的整盘 dump 不会自动定位分区，需先切出单个分区
- 超大文件（整盘镜像）是顺序扫描，速度取决于存储读速

## Roadmap

- [ ] ramdisk 解析：cpio 文件树、init 脚本、Magisk 残留检测
- [ ] MTK / QCOM 私有头识别
- [ ] vbmeta 解析（AVB 描述符、算法、rollback index）
- [ ] 多分区镜像（super / payload.bin）内嵌 boot 提取
- [ ] 解析结果导出为 JSON

## 贡献

见 [CONTRIBUTING.md](CONTRIBUTING.md)。核心逻辑必须能在电脑上跑 `tools/TestMain` 验证，不引入第三方依赖。

## 许可

[MIT](LICENSE)