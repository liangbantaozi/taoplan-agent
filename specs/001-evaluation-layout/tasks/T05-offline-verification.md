# T05: 离线全量回归与 AC1–AC5 验收

- **所属规格**：[../spec.md](../spec.md)（AC1–AC5）
- **前置条件**：T01–T04 全部完成。

## 执行步骤
1. 运行 Python 离线测试（禁用字节码写入，临时目录指向 D 盘）：
   ```powershell
   python -B -m unittest evaluation.runner.test_run_trials evaluation.runner.test_compare_results evaluation.runner.test_evaluation_layout
   ```
2. 运行 Windows 离线入口配置检查：
   ```powershell
   ./evaluation/runner/test_offline_configuration.ps1
   ```
3. 运行 Java 离线评测单元测试（使用 D 盘 Maven 本地仓库与临时目录，跳过 Docker opt-in 测试）：
   - 核对 `.github/workflows/evaluation-deterministic.yml` 中列出的离线测试类执行结果（明确区分通过、默认跳过、失败/错误）。
4. 全局只读核对 `git grep -E "evaluation/(cases|fixtures|graders)"`，确认非历史段落无残留旧路径。
5. 核对零副作用边界：无真实模型调用、无 Docker 容器/镜像新增、无 C 盘写入、历史证据与 `baseline-sdd-20261129` 零改动。
6. 更新 `specs/001-evaluation-layout/STATUS.md` 为验收完成，并停在 `001-evaluation-layout` 验收审查点（待确认后再起草 `specs/002-pr-review/spec.md`）。

## 完成标准
- AC1–AC5 全部核验通过并记录实际命令与结果。
