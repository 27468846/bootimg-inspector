# Changelog

本项目遵循 [语义化版本](https://semver.org/lang/zh-CN/)。

## [1.1.0] - 2026-12-11

### Added
- 新增 `uname -v` 字段：镜像内原样版本时间串，如 `#1 SMP PREEMPT Tue Feb 13 18:52:32 UTC 2024`
- 新增 `版本+时间串` 字段：去掉 `#N` 前缀的紧凑写法
- 未知文件大小（部分云盘 SAF 提供方）时仍能继续解析内核

### Fixed
- 重新选择镜像或解析失败时，结果区未能正确清理

## [1.0.0] - 2026-12-11

### Added
- 手动选择 `boot.img` / `vendor_boot.img` / 原始内核 `Image`
- boot header v0–v4、vendor_boot v3/v4 解析
- 内核 `linux_banner` 提取：release、构建时间、编译器、构建账号、GKI 基线、commit
- 压缩格式识别与 GZIP / LZ4 frame 解压扫描
- AVB footer 检测、文件 SHA-256
- 单行复制、全部复制、分享
