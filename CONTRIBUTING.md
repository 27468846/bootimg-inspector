# 贡献指南

感谢愿意改进这个工具。提交前请确认以下几点。

## 环境

- JDK 17
- Android SDK Platform 34 + Build-Tools 34.0.0
- 不引入第三方依赖，保持“纯 framework + 零依赖”是项目的硬约束

## 本地验证

界面之外的逻辑都要能在电脑上跑，改完 `BootParser` / `Lz4FrameInputStream` 请先跑一遍：

```bash
javac -d tools/out app/src/main/java/io/github/bootimginspector/BootParser.java \
      app/src/main/java/io/github/bootimginspector/Lz4FrameInputStream.java tools/TestMain.java
java -cp tools/out TestMain /path/to/boot.img
```

没有真实镜像时先跑内置自检，它会现场合成 raw 与 gzip 两种镜像并校验解析结果：

```bash
java -cp tools/out TestMain --selftest
```

自检通过后再用真机镜像复核，期望输出至少包含 `uname -r` 与 `uname -v` 两行。

## 提交规范

- 一个 PR 只做一件事，标题用中文或英文均可
- commit message 采用 `feat:` / `fix:` / `docs:` / `refactor:` / `chore:` 前缀
- 新增解析字段请同步更新 `README.md` 的字段表与 `CHANGELOG.md`
- 不要提交 `release.keystore`、`local.properties`、`build/` 与任何 `.apk`

## 代码风格

- Java 8 语法，无注释也可读：命名要自解释，不写“这是什么”的废话注释
- 所有 IO 走 `BootParser.Source` 抽象，不要直接在解析层碰 `ContentResolver`
- 解析失败一律抛出带中文原因的异常，由界面层展示，不要静默吞掉
