# SDD 010 实现与验收计划

## 离线验收

1. 通过 `run_trials.py --coding-manifest` 验证清单身份、离线目录清单、案例身份和适用模式。案例执行顺序来自 manifest。CI 沿用 SDD 009 Maven Wrapper，统一入口继续用 D 盘已安装 Maven 的离线构建。
2. mock sidecar 只向模型适配器提供工具响应。Java 功能案例沿用 `FixtureGrader` 编译候选和独立 grader。运行时 grader 从真实工具输出、trace、用量账本和文件差异取证。
3. 给 R1 的逐案例身份加适用的脚本与运行时 grader SHA-256。验证脚本、判分器或清单单边变化时报告不可比，以及 mock/live 标签冲突拒绝。
4. 对清单及 wrapper 做正反检查。组合执行一次 `-OwnCases -PrReview`，逐条和源结果对账，再对新增 grader 做独立正反对照。输出与备份保存在工作区 D 盘。

## 后续真实验收顺序

### 1. 冻结 2b r3 只读校准并重复

冻结 [r3 案例](../../evaluation/suites/coding/cases/read-only-locate-live.json) 字节、fixture、grader、runner、JAR 与源版本、三种模式、重复次数、Java/Python/主机、provider/model 和 endpoint 指纹。r3 单 trial 上限为 20 次模型调用、60,000 token、16 次工具、120 秒，允许的工具为 `read_file`、`list_dir`、`glob_files`。历史每模式 n=1 的 3/3 记录只作历史对照。

申请新的明确授权，包含这组工件身份、工具/外发范围、输出目录、每模式固定 n（大于 1）、每 trial 和整批的调用/token/工具/时间限额、供应商费用硬上限、未知或超时的停止规则。凭据通过现有专用机制提供。沿用 [Gate A2 入口](../../docs/evaluation-offline-quickstart.md) 的 `--backend live --confirm-live-readonly` 和授权标记，按批准的顺序用单模式、`--repetitions 1`、独立输出目录执行各 trial，形成外部有序索引。

保留每条预期记录、状态、脱敏用量、无 payload 策略和输出文件哈希。runner 汇总只得到已记账调用，缺失调度可能以 `live_call_usage_incomplete` 单独出现。每启动下一 trial 前检查这项原因、账本、退出和授权剩余，按单 trial 上限核算在途余量。遇到用量未知、超时、认证/基础设施失败或任何停止条件，保留证据并停止后续 trial。只比较同模式的原始 R1 报告并另按冻结索引统计 n，保留未启动位置。

### 2. 依据 S4 历史证据拟定有限公共验收

沿用 [S4 状态](../../docs/evaluation-delivery-status.md) 的 `closed=false`、`timeout_pending_acceptance`、`not_evaluated`、`scoreEligible=false`、费用 unknown。历史是 JavaParser 4538 / ReAct / GLM-4.5-air 非流式 n=1，4 次调度中有 1 次 unknown，候选补丁和新 JUnit XML 均缺失。旧授权已消费，保留 claims 和 noRetry。基于独立离线证据明确新尝试要检验的假设及行为，再请求新授权。当前入口的许可组合仍是 JavaParser 4538、GLM-4.5-air、ReAct、n=1。

生成新的 D 盘工件和授权记录，冻结提交与任务 spec 指纹、三控制结果与固定 verifier 本地 ID、Agent 本地 ID、运行 JAR 与镜像 JAR SHA-256、input 文件/执行身份/源清单/问题/镜像审计/tool schema 哈希。审批须绑定端点、网络和源码外发类别、只读/写入根与受保护路径、输入输出与容器边界、调用/token/工具/内部和外部时间上限、collector/verifier 时限、磁盘阈值、费用硬上限及首 unknown 停止。保留原固定 transport 条件。改 timeout、stream、thinking 或连接池需单独体现在新证据和审批中。

按现有 `PublicBenchmarkMain --solve-contract` preflight 验证身份、源文件、审批和 controls。只有新授权与 preflight 通过后，才由现有 `--solve-execute live-pilot` 启动单次受监督尝试。记录 broker dispatch/known/unknown、预算与清理、容器停止的独立确认。只有独立 verifier 和本次新鲜完整 JUnit XML 可用于候选判分。未知、停止、无判分时保留原状态并停止，不复用 claim。

### 3. 基于冻结可比报告校准发版阈值

冻结通过上面适用门禁的双版本报告及批准范围。R1 比较自有 schema 3.0 的同 backend/provider/model/endpoint、案例与 grader、脚本/runner、模式、n、预算及环境身份，版本差异由源和实际 JAR 标识。公共 S4 单次流水线按自身控制和候选证据审计。等到公共报告具备可比重复批次与批准分析口径，再纳入发版阈值。单次 S4 结果及 mock 不用于阈值。

统计成功率只以已判分的 PASS+FAIL 为分母。单列 N/A、取消、unknown、超时、基础设施、未启动和缺失覆盖，cached token 计入 input 子集一次。P50/P95 记录样本数和缺失，费用在账单可对账前为 unknown。遇到身份不匹配、适用性异常、缺指标或覆盖不完整，拒绝阈值决策。费用或总超限的停止结论来自账单和监督证据。本阶段未设置正式阈值。
