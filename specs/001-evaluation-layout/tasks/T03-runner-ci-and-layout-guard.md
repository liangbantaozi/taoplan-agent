# T03: 联动 Runner/CI 并新增只读 Python 布局守护测试

- **所属规格**：[../spec.md](../spec.md)（G5、I1、I3、AC2）
- **前置条件**：T01、T02 完成。

## 执行步骤
1. 更新 `.github/workflows/evaluation-deterministic.yml`：
   - 将 30 个冻结案例清单路径更新为 `evaluation/suites/coding/cases/<name>.json`；
   - 在 `Test the thin runner` 步骤中加入 `evaluation.runner.test_evaluation_layout`。
2. 更新 `evaluation/runner/run_offline_evaluation.ps1`：
   - 将正则提取 CI 案例清单的表达式更新为 `evaluation/suites/coding/cases/[a-z0-9-]+\.json`。
3. 核查 `evaluation/runner/run_trials.py`、`test_run_trials.py`、`test_compare_results.py` 是否存在旧路径硬编码；如有则同步更新。
4. 新增 `evaluation/runner/test_evaluation_layout.py`（只读、零写入、`python -B` 可运行），校验：
   - 不存在旧顶层 `evaluation/{cases,fixtures,graders}/` 目录；
   - CI 清单 30 案例与 `evaluation/suites/coding/cases/`（排除 `*-live.json`）精确一致；
   - 31 个案例 JSON 引用的 `fixture` 与非内置 `grader` 路径均符合规范且存在；
   - `evaluation/public/` 仅含声明的模板文件；
   - `git ls-files evaluation/` 不包含 `target/`、`__pycache__/`、`*.pyc`、`.env`。

## 完成标准
- `test_run_trials.py`、`test_compare_results.py` 通过；
- `test_offline_configuration.ps1` 通过；
- `test_evaluation_layout.py` 除“旧顶层目录尚未移除”一项（待 T04 清理后转绿）外其余断言全部通过。
