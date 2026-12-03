# T02: 升级 `EvalCase` 路径白名单与 Java 测试联动

- **所属规格**：[../spec.md](../spec.md)（I2、AC3、AC4）
- **前置条件**：T01 完成。

## 执行步骤
1. 修改 `src/main/java/com/paicli/eval/EvalCase.java`：
   - 将 `fixture` 前缀校验升级为匹配 `evaluation/suites/<suite-id>/fixtures/<subpath>`（`<suite-id>` 仅允许 `[a-z0-9-]+`）；
   - 将非内置 `grader` 前缀校验升级为匹配 `evaluation/suites/<suite-id>/graders/<subpath>.java`；
   - 保留对空白、绝对路径、盘符 `:`、路径段 `..` / `.` 的 fail-closed 拦截。
2. 修改 `src/main/java/com/paicli/eval/PublicBenchmarkAgentMain.java`：
   - 将虚拟 staging 常量 `FIXTURE` 更新为 `"evaluation/suites/public-staging/fixtures/public-agent-workspace"`。
3. 联动更新 `src/test/java/com/paicli/eval/` 下 9 个测试类的路径常量：
   - `EvalDatasetTest.java`（同步补充 `EvalCase` 套件白名单正反用例：合法 `coding`/`pr-review` 路径通过、旧顶层路径及非法 `<suite-id>` / `..` 路径拒绝）
   - `EvalLiveMainProcessTest.java`
   - `EvalMainProcessTest.java`
   - `EvalThreeModeIsolationTest.java`
   - `EvalTrialRunnerTest.java`
   - `FixtureGraderTest.java`
   - `ReactTrialRunnerTest.java`
   - `Stage3bFixtureGraderTest.java`
   - `Stage3bSafetyGraderTest.java`

## 完成标准
- `src/main/java/com/paicli/eval/` 与 `src/test/java/com/paicli/eval/` 下零旧路径残留；
- 相关 Java 离线单测编译并全部通过。
