# 009 实施计划

1. 备份工作区前态，用 Apache 公布的 SHA-512 核对本地 Maven 发行 ZIP，再记录 Wrapper 使用的 SHA-256。
2. 接入 Wrapper、Windows 确定性 CI 和按需运行的三平台构建冒烟。
3. 核对 Chrome DevTools MCP 发行版本及三个参数，更新 Java 默认配置、模式切换和当前用户指南。
4. 用隔离的 D 盘缓存和构建目录验证 Windows Wrapper、Git Bash 脚本入口及 Java 17 定向测试。
