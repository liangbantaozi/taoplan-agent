# T04: 移除旧顶层目录并同步现行文档路径口径

- **所属规格**：[../spec.md](../spec.md)（G1、I1、I5、AC1）
- **前置条件**：T01–T03 完成；**必须先向用户列出拟删除目录清单并取得显式批准**。

## 执行步骤
1. **显式删除审批**：向用户汇报 T01–T03 已就绪，列出拟移除的旧顶层目录：
   - `evaluation/cases/`
   - `evaluation/fixtures/`（含本地未跟踪构建残留 `mvp-java/target/`）
   - `evaluation/graders/`
   待用户明确确认后再执行移除。
2. 同步更新现行文档中的当前路径口径（不改写历史快照/检查点语境）：
   - `AGENTS.md`（现行架构概览中的案例/夹具/判分器路径）
   - `README.zh-CN.md`（如引用现行评测路径）
   - `docs/evaluation-publication.md`（首段仓库结构路径说明）
   - `docs/evaluation-public-benchmark-subset.md`（现行隔离规则路径引用，历史检查点原样保留）

## 完成标准
- 旧顶层 `evaluation/{cases,fixtures,graders}/` 已完全移除，无新旧双轨并存；
- `evaluation/runner/test_evaluation_layout.py` 全部通过；
- 文档现行路径与仓库实际结构一致，历史记录未被篡改。
