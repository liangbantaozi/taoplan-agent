# 009 可复现构建

提供 Apache Maven Wrapper 3.3.2 的 only-script 启动文件，统一使用 Maven 3.9.9 和同一 ZIP 的 SHA-256。Windows PowerShell 使用 `.\mvnw.cmd`，macOS 和 Linux 使用 `sh ./mvnw`。无密钥 Windows 确定性 CI 沿用原有测试和路径，增加手动触发的三平台 Java 17 快速回归及打包工作流。

Chrome DevTools MCP 默认使用官方 0.23.0。新配置和旧版精确默认参数使用固定版本。现有配置文件保持原始内容。显式切换浏览器模式时保留自定义版本和与目标模式兼容的启动参数，连接参数按 isolated、autoConnect 或指定 CDP 端口切换。
