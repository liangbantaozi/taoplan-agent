# 008 统一离线 PR Review 入口

在 Windows 统一离线入口添加 `-PrReview`，支持单独运行或和 `-OwnCases` 一起运行。通过现有版本化清单选择八个案例，使用 mock `review` 模式、一次重复、120 秒外层 trial 超时及既有独立 grader。

报告保留各 suite 的过程状态、运行状态、grader 判定及证据。八个 trial 均有可用证据且 grader 通过时，PR Review scope 验收通过。预期预算停止保留 `completed / budget_exceeded / pass`。可用证据中的 grader 失败映射为退出 1，超时、证据缺失、未启动或基础设施错误映射为退出 2。退出 2 优先于 1。

既有三个开关沿用原行为。案例、CI 迁移、Docker 和真实模型测试留给各自阶段。
