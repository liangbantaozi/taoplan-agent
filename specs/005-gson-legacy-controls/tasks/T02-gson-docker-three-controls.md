# T02: 新 D 盘副本离线 Docker 三控制验收与门禁绑定

## 步骤
1. 只读检查本地 Docker 引擎状态与 verifier 镜像 `taoplan-eval/sweb-gson-2479:pilot-offline` 完整 ID（必须精确匹配 `sha256:9de316ef641840a14543303d099f31f4e5be9d46aa774dc2f0c67aebf6bfa815`；若 Docker 引擎未运行则先向用户报告确认，不绕过）。
2. 在 `D:\codextest\taoplan-eval-work\stage1l-gson-controls-20261130\task\` 下复制 `pilot\google__gson-2479-archive-fallback` 固定输入文件（原目录零改动），生成初始未绑定 `public-task-preparation.json`，确认未绑定前 `requireAgentControls` 拒绝放行。
3. 串行运行 `--mode baseline`、`--mode gold`、`--mode mock-candidate`（独立复制的 `candidate.patch`），全程 `--pull=never`、`--network none`。
4. 独立校验三份运行日志与新鲜 Surefire XML 的 3 个精确方法身份及全部 3 个新容器 `Running=false`，回填绑定 `public-task-preparation.json`，验证生产 `requireAgentControls` 放行，并同步文档与 `STATUS.md`。
