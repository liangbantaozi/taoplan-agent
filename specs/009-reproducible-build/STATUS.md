# 009 验证状态

2026-12-01。本地采用 JDK 17.0.20.1 和 Maven 3.9.9。选用已有完整发行 ZIP 的 3.9.9，按 [Apache 发布的 SHA-512](https://archive.apache.org/dist/maven/maven-3/3.9.9/binaries/apache-maven-3.9.9-bin.zip.sha512) 校验本地发行包后，将该 ZIP 的 SHA-256 固定到 Wrapper。Windows PowerShell 和 Windows Git Bash 的 Wrapper 版本检查均通过。两份 Apache 脚本与本地保留的 3.3.2 脚本在 LF 归一化后字节一致。

最终用 Windows Wrapper、原样 POM 的隔离副本和 D 盘派生缓存完成离线定向打包。Surefire XML 汇总为 4 类 87 项通过，0 失败、0 错误、0 跳过。检查了 shaded JAR 的 Java 17 声明、入口类和 SHA-256（`5c52f3b510181db5e4306df5a1f68bf513fe2e39fb538ab2bcdc677491d23846`）。此前 Windows Git Bash 也使用原样 POM 完成同样的定向打包，发生在最后一次浏览器参数兼容修正之前。

工作流静态检查确认既有确定性 CI 仅迁移三处 Maven 入口并指定 Wrapper 缓存路径。三平台手动 workflow 已写入，GitHub Actions、macOS/Linux 真机、Wrapper 冷下载、全量或 `-Pquick` 回归、真实 Chrome MCP 连接均未运行。Chrome 0.23.0 官方配置用于核对参数，实际 Java 回归使用 fake manager。

证据在 `D:/codextest/TaoPlanAgent/tmp/sdd-009-20261201-230707-ec5aca/`。保留 8 份前态字节及哈希、两个离线缓存缺插件的失败日志、成功构建日志与 `final-verification.json`。本阶段构建 JVM、缓存、临时目录及产物均指向工作区内 D 盘目录。仓库 POM 和仓库根目录的构建产物未交给这次验证写入。
