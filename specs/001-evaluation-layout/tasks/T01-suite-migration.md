# T01: 迁移既有自有评测资产至 `evaluation/suites/coding/`

- **所属规格**：[../spec.md](../spec.md)（G1、G2、AC1）
- **前置条件**：`plan.md` 获用户确认；基线快照 `baseline-sdd-20261129` 已就绪。

## 执行步骤
1. 创建目标目录树：
   - `evaluation/suites/coding/cases/`
   - `evaluation/suites/coding/fixtures/`
   - `evaluation/suites/coding/graders/`
2. 复制既有资产（本步不删除旧目录，待 T04 获显式删除确认后清理）：
   - 将 `evaluation/cases/*.json`（共 31 个文件，含 30 个冻结 mock 案例 + `read-only-locate-live.json`）复制到 `evaluation/suites/coding/cases/`；
   - 将 `evaluation/fixtures/{tiny-java,mvp-java}` 源码与 `pom.xml` 复制到 `evaluation/suites/coding/fixtures/`，**显式排除 `target/` 等编译输出**；
   - 将 `evaluation/graders/{tiny-java,mvp-java}` 复制到 `evaluation/suites/coding/graders/`。
3. 同步更新 `evaluation/suites/coding/cases/*.json` 内的路径字段：
   - `"evaluation/fixtures/` → `"evaluation/suites/coding/fixtures/`
   - `"evaluation/graders/` → `"evaluation/suites/coding/graders/`
   - 保持其余所有字段、顺序与语义 100% 不变。

## 完成标准
- `evaluation/suites/coding/cases/` 恰好 31 个 JSON 文件；
- `evaluation/suites/coding/fixtures/` 无 `target/` 目录或 `.class` 文件；
- 所有 31 个 JSON 文件可被正常解析，且不含旧前缀 `evaluation/fixtures/` 或 `evaluation/graders/`。
