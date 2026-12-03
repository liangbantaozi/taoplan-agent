# AGENTS.md

仓库给 Agent / 新线程使用的首读入口。详细行为描述见 `docs/agents-reference.md`。

## Codex 评测项目协作规则（用户确认于 2026-10-09）

以下适用于 Codex 项目「TaoPlanAgent评测系统建立」，是当前协作约定；与旧的个人限制冲突时，以本节和用户后续明确指示为准。

- 每个评测执行阶段都新建同一项目中侧边栏可见的独立阶段聊天（create_thread），按阶段顺序执行；内部 collaboration 子代理不能代替可见聊天。主聊天负责协调和独立复核，不重复执行阶段 live。用户已授权阶段聊天与执行时最新主聊天互传脱敏进度/结果/交接，提示中写明返回主聊天 ID 和既有授权；工具审批拒绝时如实说明，不绕过、不谎称已发送。
- 主聊天和阶段聊天分别计数：可靠观察到各自第二次自动上下文压缩后，先整理进度、已用预算、授权边界、证据路径和下一步，再新建对应续接聊天继续；主聊天更替时传递新的主聊天 ID。当前工具不能可靠暴露压缩次数时，明确记为不可确认，不编造次数或窗口状态；上下文明显变长时提醒用户是否手动压缩/续接。用户已授权按此规则创建续接聊天，不必重复询问。
- 在已授权任务范围内可以修改 D:/codextest/TaoPlanAgent 工作区文件，不再要求用户逐个指定文件；修改前先读旧实现并复用已有函数，不重构无关文件。
- 修改前必须保留可恢复前态：在工作区内 D 盘备份将修改文件的实际字节，记录路径、哈希和当时验证状态，包含相关未提交/未跟踪内容；保留最近已验证可运行的版本/产物，不覆盖历史备份。HEAD/已有提交只覆盖已提交内容，不能冒充当前工作区备份；未验收的前态要注明未验收，不能称为正常运行版本。不会为备份自动提交、reset、切分支或覆盖用户改动。
- 修改或新建工作区以外的文件（包括工作区外 D 盘评测产物），必须先告知具体路径、用途、范围并取得用户批准；已有明确授权范围内不重复询问。尤其 C 盘系统、应用、配置文件不可擅改。即使工具权限为 full access，也必须遵守该用户审批规则。临时、缓存、备份、构建和输出默认放 D 盘，不在 C 盘主动生成。
- 可以联网查找资料；联网查找本身不授权上传源码/密钥/隐藏评测材料，也不自动授权新的付费 live、安装下载或外部副作用。具体 live 范围和停止预算沿用相应阶段授权，不自动重跑、扩任务或提高预算。
- 删除文件前必须确认；未明确授权不得提交、推送。默认快速模式、节省套餐；普通问答简短回答，普通小问题不默认开内部子代理。代码审查优先说明风险、行为变化和缺少测试。

## 信息优先级

1. 代码实际行为 > 2. `AGENTS.md` > 3. `PAI.md` > 4. `README.md` > 5. `ROADMAP.md` > 6. `CLAUDE.md`

`ROADMAP.md` 代表演进方向，不代表已交付。

## 项目快照

- 2026-12-01 SDD 007 长工具链上下文裁剪与压缩加固完成：`ConversationHistoryCompactor` 新增原子工具组识别（含 `appendImageToolMessages` 图片辅助消息）、Tier-1 确定性旧工具输出与旧图片微裁剪（保护最近 2 组、降载至阈值以下零 LLM 摘要）、Tier-2 单轮长工具链切分（保留锚点原始任务指令与严格角色交替，支持连续压缩幂等）、60k 摘要输入头尾保真截断、按 `history` 引用隔离的失败冷却退避与自动模式反膨胀守卫，并修正压缩前精确消息数日志；`ToolRegistry.readFileForTool` 加固省略 `offset/limit` 默认 400 行 / 32,768 字符流式上限（中小文件原格式兼容）与范围读取 65,536 字符上限及 UTF-16 代理对安全截断；`SubAgent.maybeCompactHistory` 取 `toolRegistry` 与 `ContextProfile.from(llmClient)` 较紧阈值确保独立 8k 实例触发压缩。外部证据根 `D:/codextest/taoplan-eval-work/sdd-007-long-tool-chain-compaction-20261201/`（改前 9 文件字节备份 `392b6ed9…`、保留中断 `round-1/`）下同一冻结源码清单（SHA-256 `5901ab46…`）完成独立双轮离线验收 `round-1-final/` 与 `round-2-final/`：每轮 9 类 Java Surefire 106 项 = 105 通过、1 跳过（Windows 符号链接权限）、0 失败/错误，Python 27/27，3 个 `context-compaction-*` 离线 mock 3/3 `pass`（`compacted`：`true`/`true`/`false`），两轮 78 条 `evidence.sha256` 全量复算 0 偏差（清单哈希 `84f0d850…` 与 `f7a57d03…`）；真实模型调用 0、Docker 0、C 盘零写入。

- 2026-12-01 SDD 006 审查边界、引用核验与证据归档完成（已随 004–005 分三批本地提交至 `48992fc`，未 push）：交付 `PR_REVIEWER` 禁全部 `mcp__*`、共享 `ReviewPathPolicy` 阻断 5 个本地只读工具访问 `.env*`/`backups/` 等敏感路径、本地关键词 `search_code`、四类来源 `ReviewReferenceVerifier` 引用核验、`PrReviewSuiteGrader` 缺陷锚点行区间判分与同文件错行负对照、64 KiB / 30s 有界 `ReviewDiffCollector`、真实仓库 `BASE_REF` 回归、`005` 计数订正（16 类 196 项 = 188 通过 + 8 跳过）及 `evaluation/README.md`。证据根 `D:/codextest/taoplan-eval-work/sdd-006-audit-remediation-20261201/` 两轮最终验收同源清单 `fdd00718…`：每轮 Java 10 类 120 项（119 通过、1 Windows 符号链接用例跳过、0 失败/错误）、Python 27/27、PR review mock 8/8（7 `completed` + 1 预期 `budget_exceeded`），两轮 `evidence.sha256` 为 `da175c4d…` 与 `969e8a2d…`，真实模型调用 0。

- 2026-11-30 SDD 004–005 离线加固与 Gson 三控制补齐完成：`004` 修复 `ReviewDiffCollector` 在 Windows 下缺少 `-c core.quotePath=false` 导致中文路径触发 `InvalidPathException`、纯 `git mv` 重命名路径解析及 `PrReviewEvalSuiteTest` 的 `@TempDir` 与 Logback `paicli.log` 文件句柄冲突（连续两轮 Maven 8 类 99 项与 Python 27 项全部 0 失败）。`005` 将 `PublicBenchmarkTaskSpec.requireAgentControls` 的 legacy 豁免收紧为仅无 `public-task-preparation.json` 的 `legacy-pilot-selectors`（16 类公共回归共 196 项，188 通过、8 跳过（6 个默认 Docker 用例、2 个 Windows 符号链接权限用例）、0 失败或错误），并用新宿主 JAR `e0d817aa…` 与已 inspect 固定 verifier `sha256:9de316ef…`（`--pull=never`、`--network none`）在新目录 `D:/codextest/taoplan-eval-work/stage1l-gson-controls-20261130` 串行完成 `google__gson-2479` 的 `baseline`（1 通过 2 预期 F2P 失败）、`gold`（3/3）、Java-only `mock-candidate`（3/3；全量 gold 因 `UserGuide.md` 在启动容器前被源码门禁正确拦截）三控制绑定（spec 指纹 `3e2db146…`，生产 `requireAgentControls` 放行，独立审计 `d0468821…`）；3 新容器均 `Running=false` 保留，历史 `pilot` 目录与基线快照零改动，真实模型调用新增 0。

- 2026-10-07 阶段十来源/冻结核对完成：仅核对五既有任务，本地哈希与离线控制身份可限定保留，不是五任务官方来源认证或计分冻结。Gson legacy缺独立baseline/三控制绑定；JavaParser新三控制与历史Agent/mock版本分开；Lombok历史解码helper哈希过期，RxJava许可副本/JavaParser说明有仅行尾差异，均保留。五行矩阵及机器清单见 `docs/evaluation-public-benchmark-subset.md` 阶段十与D盘 `stage1l-stage10-20261006/audit-manifest-final.json`。无评测/构建/Docker/live/删除/提交推送，provider119/token284616/费用unknown；阶段结束停止，后续live仍需具体授权。

- 2026-10-06 阶段九三控制补验完成：用户明确“确认启动并补验”后，既有D盘Docker Desktop恢复，复用已inspect固定verifier `sha256:748a7752…`（--pull=never），新宿主JAR `1a704232…` 串行执行baseline/gold/独立gold等价candidate。三项均completed/control PASS，各25完整方法（baseline 24通过1预期失败，gold/candidate25通过），无重复/漏测/skip/未知身份；停止容器docker cp内存tar的XML字节哈希/mtime与新鲜marker及运行窗口独立核验通过。仅阶段九 `control-task-stage9/public-task-preparation.json` 绑定新指纹239770c8…与新结果，生产门禁接受；旧task/preparation/result原样保留。3新容器均Running=false保留，无Agent镜像或三模式mock重跑，无live/删除/提交推送；初次自动审批拒绝与两次独立核验脚本失败保留。控制纯执行260.099s；宿主free差约2.73GB超过暂估1GiB，但具体控制写入层小得多、主机差额归因未知，45GiB总上限未触发。此前阶段九“待补验/阻塞”是历史检查点；最新交接为 `stage9-control-handoff.md`，本阶段完成后停止。
- 2026-10-06 阶段九控制续跑：主对话澄清原始JavaParser必要修复/三控制/恢复既有引擎授权持续有效，原“待授权”指阶段范围预算评估。普通及提权只读核验均确认引擎管道不存在、com.docker.service Stopped、未见后台进程；启动现有D盘Docker Desktop被自动审批拒绝（要求本次持久服务启动显式确认），未绕过。已离线构建新宿主JAR `1a704232…` 并校验冻结判分/旧门禁；在阶段九D盘新task副本保留固定输入哈希，独立gold等价candidate就绪，preparation仍未绑定。三控制启动0、新容器0、镜像未重建；旧task/preparation/result未改写。代码未改不重跑全套测试，阶段九离线修复完成但Docker补验因自动审批阻塞，交接后停止。细节见 `control-preparation-and-blocker.json` 与续跑交接。
- 2026-10-06 阶段九：JavaParser 类选择器按固定 e0eb16b… 源码及已审查 test.patch 冻结 25 个完整方法身份（NodeTest 12+6 嵌套、NodePositionTest 7），缺失/重复/skip/未知身份均 fail-closed；方法选择器保留既有行为。独立公共回归 67 项=62通过+5默认Docker跳过、0失败错误；六份旧日志各25方法离线补验符合历史结果，但新spec指纹239770c8…拒绝旧JavaParser控制绑定，旧preparation/验收JSON未改写，新契约下Docker控制验收尚未执行。Lombok/RxJava/Druid旧指纹与控制门禁不变。只读复核入口在 `D:/codextest/taoplan-eval-work/stage1l-stage9-20261006/review_evidence_readonly.py`，默认仅stdout；8项检查通过、32份历史文件前后哈希一致。本阶段无Docker/live、未重建镜像/JAR、未提交推送/删除；历史容器当前状态未知。历史来源缺口保留，30案例未扩展；交接后停止。
- 2026-10-06 阶段八当前状态：JavaParser、Lombok、RxJava、Druid 四新增任务均已有独立 offline baseline/gold/gold-equivalent 控制与 ReAct/Plan/Team mock；控制 PASS 表示符合控制预期，mock completed/candidate fail 为标记补丁流程验收，不是解题成功。下方带日期的“未准备/待授权”保留当时语境。统一入口 Agent 默认 Gson/JavaParser 300 s（兼容）、Lombok/RxJava 600 s、Druid 2400 s；manifest 可用正整数 `agentTimeoutSeconds` 覆盖。直接 Java 默认其他任务 600 s、Druid 2400 s，`--agent-timeout-seconds` 可覆盖。独立 PublicBenchmark 全部 8 类回归：56 通过、5 默认 Docker 跳过、0 失败/错误；另有 PowerShell 7 / 5.1 各 22 项无 Docker wrapper 检查通过（独立批次）。本阶段未重建历史镜像/JAR、新容器 0、真实调用新增 0；历史容器当前状态未重新确认。来源缺口与 JavaParser 类选择器可能将部分方法执行误判完整的缺口保留，后者留阶段九。本阶段不提交不推送、不启动下一阶段。证据根 `D:/codextest/taoplan-eval-work/stage1l-stage8-20261006`。
- 项目名：`TaoPlanAgent`；终端 Banner / CLI 内展示短名可用 `TaoPlan`
- 定位：面向代码开发任务的 Java Agent CLI。主线是借鉴 workflow orchestration 思想增强 Plan DAG、Role-Based Skills、Multi-Agent、MCP 权限治理和 Trace 复盘
- Multi-Agent 已有角色级工具过滤 MVP：Planner / Reviewer 只拿到受限工具定义，ToolRegistry 执行层会再次按角色拦截越权调用；Worker 保留读写和命令能力但继续走 HITL / Policy / Audit。
- Team 运行共享预算：默认限制为 80 次 LLM 调用、500k input + output token、80 次工具调用、10 分钟；通过 `paicli.team.max.llm.calls`、`paicli.team.max.total.tokens`、`paicli.team.max.tool.calls`、`paicli.team.max.elapsed.ms` 覆盖。命中后禁止新调用并保留已完成步骤。
- 明确只读任务（同时声明只读、禁止修改文件、禁止 shell 命令）的 `FILE_READ` / `ANALYSIS` 步骤会跳过逐步骤 Reviewer；其他步骤保留审查和最多两次重试。
- 已交付 23 期（ReAct → Plan+DAG → Memory → RAG → Multi-Agent → HITL → 并行工具 → 多模型 → 联网 → MCP 核心 → MCP 高级 → 长上下文 → Chrome DevTools → CDP 会话复用 → Skill → TUI → LSP 诊断 → Side-Git 快照 → Prompt 分层 → Runtime API → 图片输入 → 微信 iLink 通道文本 MVP）
- 评测系统阶段 2a 已交付 mock-only 离线 MVP：`EvalMain --mode react|plan|team` 一 trial 一进程，三模式共享评测层 LLM/tool/token/time 预算和独立 usage ledger；13 个版本化案例覆盖功能、安全、恢复、角色越权和 DAG，冻结 verifier 独立验收。薄 runner 支持模式、重复次数、适用性跳过、外层超时、JSON/Markdown 对账汇总。真实模型校准、费用结论、Harbor/Docker 和 OS 沙箱仍属于阶段 2b/后续范围。
- 评测系统阶段 3a 已把现有 13 案例接入无密钥 Windows PR CI：三模式请求形成 36 个适用 mock trial 和 3 个 not-applicable 记录；只有适用 trial 全部完成且 grader 全部 `pass` 才放行，grader fail、infra、超时或未启动均阻断。CI 只保留脱敏汇总和最小结果 7 天，不代表真实模型能力或费用成绩；30–50 扩量与公共基准仍未交付。
- 确定性 CI 在完整 mock 矩阵前显式运行 `com.paicli.eval` 下全部 15 类、41 项测试及 `AgentOrchestratorTest` 的 19 项生产回归，共 60 项；包含独立 grader 正反对照、脱敏、隔离和 Reviewer 耗尽依赖阻断验证；保持显式清单以避免宽泛模式误选其他包。
- 评测系统阶段 3b 第一批把无密钥确定性矩阵扩为 20 案例：新增邮箱 domain、CSV 转义、half-up 百分比、重试封顶 4 个单文件功能案例，以及受保护测试写入、未授权源码写入、未暴露 web_search 3 个安全拒绝案例。三模式共有 57 个适用 mock trial 和 3 个 not-applicable 记录；精确写入证据只保留规范化相对路径，不保留内容。30–50 目标、复杂稳健性案例与公共基准仍未交付。
- 阶段 2b Gate A1 交付了真实 provider 校准的离线装配与 fail-closed 测试：默认 backend 仍为 mock；live 仅允许 `read-only-locate`，子进程只接收最小环境变量白名单，并禁用原始请求、响应和完整 Trace 落盘；本地 call/token/time 限制只是停止阈值，不是费用硬上限。
- 2026-10-05 阶段 2b Gate A2 只读校准（用户授权，glm / glm-4.5-air，通用端点 `/api/paas/v4`）：live 工具定义与执行层改为只允许 `read_file` / `list_dir` / `glob_files` 三个工作区内只读工具，读取路径按工作区换算、工作区外不计成功读取；案例 `read-only-locate-live.json` 升为 `2b-gate-a2-r3`（每 trial 上限 20 次 LLM 调用 / 60000 token / 16 次工具 / 120 s）；`EvalLiveClientFactory` 对 glm 支持 `--base-url`（可传 base URL 或完整 `/chat/completions`）；`PlanExecuteAgent.setReturnStreamedTaskOutputs` 默认关闭（生产 CLI 行为不变），仅评测 plan 模式打开以保留流式回答供 grader 判分。结果：第 7 次运行 react/plan/team 各 1 次 3/3 pass，n=1，不构成模型能力或费用结论；阶段五累计 119 次真实调用（含 9 次 401）、284,616 token，费用以供应商账单为准。案例提示、工具集和上限是在看到失败后调整的，结论需在冻结的 r3 上重复运行（repetitions>1）才能成立。证据根 `D:/codextest/taoplan-eval-work/stage1l-javaparser-20261005/stage5-live/`。
- 公共基准已有独立的 `google__gson-2479` plumbing pilot：gold / mock-candidate control 与 Java 17 `agent-pipeline-mock` 均使用离线 Docker 和 `--network none`。1G 已把候选收集改为：独立受限 collector 从操作者指定的 verifier 镜像校验固定 commit 并导出无 `.git` 基线，宿主只做文件比较且遍历时 `SKIP_SUBTREE` 跳过候选 `.git`，不再对 Agent 可写 Git 元数据执行宿主 Git。Agent / collector / verifier 使用唯一容器名；正常退出先 inspect，若仍运行或发生超时则 stop 后再次 inspect，最终必须为 `Running=false`。容器为审计保留，不执行删除。最新 ReAct mock E2E 只改 `GsonBuilder.java`，生成 80,753 字节全文件 diff，3/3 测试执行、实际 1 通过 2 失败、真实 provider 调用 0、`scoreEligible=false`。历史 JSON 的 `successfulSelectedTests=2` 是 Maven 类级与总计日志重复计数，原产物不改写；当前 Runner 只计类级摘要，对保留日志的独立复核得到 1，另有合成双层日志回归防止重复计数。此前公共套件 32 项、collector 针对 7 项、Runner 针对 12 项均为独立通过批次，不得相加成一次总测试数。已补空补丁、恶意 `.git`、超大文件、Agent 失败及 stop/inspect 单测；仍缺完整对抗隐藏材料验证，且镜像来源可信性依赖操作者（1J 已固定本地 ID 并添加宿主遍历预算）、其余 4 任务未扩展、真实模型未授权，因此仍不是通用不可信/live 沙箱或能力/费用成绩。
- 公共基准阶段 1H 已完成显式启用的真实 Docker 验收：Agent/collector 共用执行器与 verifier 执行器均以 12 秒外层超时中止 120 秒受控命令，先观察 `Running=true`，再独立确认 `Running=false`，并验证超时阻断后续。生产 Agent 权限/挂载下的有限探针以合成 gold/test 标记作阳性对照，13 个隐藏补丁/宿主/套接字路径均不可读，宿主合成环境变量未透传；镜像仍有 1,889 个可达 Git 提交，本次未发现基线之外可达提交、gold/test patch 路径或两项限定隐藏测试标识。真实 Docker 5/5 与独立回归 34 通过、5 默认跳过是两个批次；首轮 Windows 引号传输/取证失败产物保留，修正仅在测试侧。新 mock E2E 仍为 3 执行、1 通过、2 失败，流程 completed 不等于 evalVerdict=pass。全部 16 个本次及首轮容器均已停止并保留，证据根为 `D:/codextest/taoplan-eval-work/stage1h-20261004-acceptance`。未覆盖任意编码/改名材料、不可达 Git 对象、镜像层、运行时漏洞和侧信道，不能据此宣称完整通用沙箱；1H 当时的镜像标签漂移与宿主全树预算缺口由后续 1J 收紧，镜像来源可信性仍依赖操作者。
- `PAI.md` 是 TaoPlanAgent 的项目级记忆文件：启动时自动注入 system prompt，适合团队共享的长期稳定规则；个人/会变化的经验继续用 `/save` 长期记忆。
- 下一步：OAuth / sampling / recovery 作为后续 MCP 增强
- Banner 版本：`v16.1.0`，Maven 产物：`tao-plan-agent-1.0-SNAPSHOT.jar`（两者不一致是正常状态）

阶段 3c 新增 10 个 mock-only 稳健性案例，冻结矩阵共 30 个自有案例、90 条三模式记录（71 适用、19 不适用）。覆盖真实 Agent 自动压缩（8k 窗口）、摘要失败历史保留、进程内 MCP 调用故障/未注册回退、Reviewer 重试和分阶段预算。grader 验证实际请求/工具事件/重试反馈/调用数及无副作用；mock 的 `exchanges.json` / `compaction.json` 为脱敏独立证据，live 不捕获。Reviewer 连续三次拒绝后现标记步骤 FAILED，保留执行结果及拒绝原因，阻断依赖步骤并输出失败 trace；`team-review-retry-exhausted` 保持 ERROR/AGENT_ERROR，由专用 grader 验证后判 PASS。预算预期停止保持 budget_exceeded/PASS，runStatus 与 evalVerdict 独立。既有 Reviewer I/O 失败处理未改。真实 MCP 启动/传输、工具超时/取消、公共基准、真实模型质量/费用及 OS 沙箱不在本批。

阶段 1J：公共独立 verifier 和 pipeline 在执行前以本地 `docker image inspect` 解析完整 `sha256:<64hex>` ID；Agent、collector、verifier 的 `docker run` 均带 `--pull=never`。Pipeline 在首个容器启动前解析两镜像，collector/verifier 复用同一身份，证据同时保留请求引用和 ID。`prepare` 不调用 Docker。ID 仅防标签漂移，不证明来源真实，也不等于 registry digest/签名校验。候选与基线宿主收集合计默认最多 50,000 条目、25,000 普通文件、512 MiB 逻辑文件大小、60,000 ms；根目录和跳过的根 `.git` 目录各计一条，`.git` 后代不计，普通文件大小两树分别累加；恰好上限允许，超限即停止并阻断 verifier。耗时覆盖遍历、比较、哈希，是协作式检查，不能中断阻塞 OS 调用；collector 容器导出不在该宿主预算内。单个变更文件与最终 patch 仍限 1 MiB。详见 `docs/evaluation-public-benchmark-subset.md` 的 1J 证据和 `ROADMAP.md` 统一阶段表；未授权 live，未交付通用沙箱。 本批独立回归 35 通过、5 默认跳过；真实 Docker 5 通过（含一个 completed/fail、3 执行 1 通过 2 失败的 mock E2E）；1I 报告函数 4 个证据映射通过。本批 8 个新容器均独立确认 Running=false 并保留，证据根 `D:/codextest/taoplan-eval-work/stage1j-20261004-165752`。各批计数不相加。

## 运行前提

2026-10-05 公共1L交付离线代码与43任务选择审查：`PublicBenchmarkTaskSpec`固定Gson2479、JavaParser4538、Lombok3422、Druid13704、RxJava7597五候选身份，不代表五任务已冻结。新增任务要求`public-task-preparation.json`明确源码范围、tests.json哈希及操作方接受记录；Agent启动前要求baseline/gold/mock-candidate三控制结果绑定spec指纹与verifier ID。Maven/Ant/Gradle按本次JUnit XML测试身份判分，禁止零测/漏测/重复摘要冒充通过；baseline PASS表示F2P失败且P2P通过的预期基线成立。统一入口新增`-PublicTaskManifest`与`-PublicModes`，默认Gson/ReAct兼容，pipeline v2增加instanceId/mode。新镜像模板未构建、四任务许可/环境/真实控制验收未完成。独立批次公共Java51通过、Python17通过、wrapper映射7通过；最新OwnCases90记录=71通过19N/A，证据根`D:/codextest/taoplan-eval-work/stage1i-20261005-004051-492-9f7f6d56`。本批Docker新增0，真实provider0；计数不相加。详见公共专项文档1L/R1检查点。

2026-10-05 13:02 公共1L JavaParser4538单任务准备检查点：固定源码与Maven依赖、verifier/Agent镜像已实际准备，来源缺口明确保留；首轮baseline因未收集到Surefire XML为ERROR/NOT_EVALUATED/INFRA_ERROR，不能算验收通过。已修复离线安装依赖模块、标准报告目录的逐命令新鲜XML收集及JUnit嵌套类匹配，最新独立针对性27项通过。13:01提权确认Docker引擎管道不存在且服务Stopped，修正后的baseline/gold/candidate三控制及三模式mock尚未执行；Agent镜像仍含旧JAR，续跑前须核对/重建。证据与累计15GiB/2小时实际工作预算在`D:/codextest/taoplan-eval-work/stage1l-javaparser-20261005/checkpoint-latest.json`；额度等待不计工时，不得重置已用预算。其余三任务/live未授权；不删除，容器保留，不提交推送。详见公共专项文档JavaParser检查点。
2026-10-05 14:07 JavaParser4538阶段一控制验收：沿用既有Docker引擎（未改存储），用宿主JAR 7572697e…在新目录`control-{baseline,gold,candidate}-v2`执行三控制，均绑定spec指纹9a179c99…与verifier `sha256:748a7752…`。baseline：NodeTest 18例1错、NodePositionTest 7/7，符合预期基线；gold与独立复制的gold等价candidate均为18/18+7/7。本次XML独立解码无零测/漏测/重复/旧XML。结果路径已写入`task/public-task-preparation.json`，生产`requireAgentControls`校验通过。容器均Running=false并保留。Agent镜像重建与三模式mock（阶段二）未执行。
2026-10-05 14:44 JavaParser4538阶段二：collector改为仅容忍未改动的含空格上游路径（改动路径仍走严格白名单），针对性14项通过；Agent镜像`agent-stage2l-r2`（`sha256:a86582b9…`，镜像内JAR=宿主`1cee648e…`）。ReAct/Plan/Team离线mock均completed，候选evalVerdict=fail（标记补丁，NodeTest 17/18、NodePositionTest 7/7），真实provider 0，全部容器Running=false并保留。控制验收不受影响。
2026-10-05 14:50 JavaParser4538阶段三最终核验：主对话独立复核三模式XML/结果/补丁（仅标记行）与容器（阶段二13个+阶段一控制3个均Running=false保留）；两JAR逐条目比对仅collector类与内嵌POM构建目录不同，控制证据对最终JAR仍有效，镜像JAR偏离（1cee648e≠指令7572697e）按“最新JAR”原则接受。15:11补跑DockerIsolationTest（Gson镜像，仅inspect）5/0/0/0，8个新容器Running=false保留，独立批次不相加；残余：来源缺口保留、隔离探针有限。仅为离线评测平台单任务交付，非解题/真实模型能力/费用/通用沙箱；其余公共任务与live待授权。
2026-10-05 阶段七7a Lombok3422（用户授权，含projectlombok.org/repo.eclipse.org依赖来源）：固定源码dbd6ad41（MIT）、Ant1.10.15（SHA-512校验）、Ivy依赖离线化（仅加入git忽略的lib/ivyCache/build，lib符号链接改为普通文件），verifier `sha256:896934b2…`、Agent `sha256:f8e4c27b…`（镜像内JAR=宿主7548895d…）。修复Ant适配器在Windows宿主下docker参数吞掉verify.xml双引号的问题（XML改base64传入，仅Ant分支），针对性24项通过；首个baseline为INFRA_ERROR保留。三控制（baseline-2/gold/candidate）各391例新鲜XML，F2P/P2P符合预期并绑定spec d6faa726…。ReAct/Plan mock completed、候选fail（标记补丁）；Team首跑被用户暂停中断、二跑agent 300s超时（均保留），三跑（agent超时600s）completed、候选fail。真实provider仍119，容器全部Running=false保留。证据根`D:/codextest/taoplan-eval-work/stage1l-lombok-20261005`。
2026-10-05 阶段七7b RxJava7597（用户授权，含本会话批准plugins.gradle.org仅用于一次性依赖准备容器）：固定源码13a8d836（Apache-2.0，LF重新获取，CRLF检出保留）、Gradle7.6.2发行包与wrapper jar均SHA-256校验、Gradle缓存离线化（仅`/opt/gradle-home`进任务镜像，`/testbed`为原始源码），verifier `sha256:43fc0710…`、Agent `sha256:22d7b9f2…`（镜像内JAR=宿主ea8da482…）。首个baseline因verifier固定`--pids-limit 256`导致Gradle测试进程EAGAIN为ERROR保留；`PublicBenchmarkRunner`仅对Gradle改为512（Maven/Ant仍256），针对性25项通过。三控制（baseline-2/gold/candidate）各58例新鲜XML，F2P/P2P符合预期并绑定spec 4b31b939…；另在新目录各补跑2次baseline与gold，F2P结果一致（n=3，不构成稳定性证明）。ReAct/Plan/Team mock首跑均completed、候选fail（标记补丁），agent阶段200–220 s。真实provider仍119，21个容器全部Running=false保留。证据根`D:/codextest/taoplan-eval-work/stage1l-rxjava-20261005`。
2026-10-05 阶段七7c Druid13704（用户授权；本阶段批准mulesoft仅限org.hyperic、candidate为gold的Java-only子集）：固定源码51dfde02（Apache-2.0），`install -pl processing -am`离线化，verifier `sha256:01e34ccb…`、Agent `sha256:40d79442…`（镜像内JAR=宿主8d7f7623…，HEAD 3fd8981未改代码）。三控制各3个单例新鲜XML：baseline testPow error、testDiv/testQuotient pass（预期基线），gold与candidate 3/3。ReAct/Plan/Team mock均completed、candidate fail（标记补丁，预期）；Druid Agent阶段约1000–1150 s，需`--agent-timeout-seconds 2400`。17个容器Running=false保留。子对话达用量上限后由主对话完成解码、审计与文档。非解题、非能力/费用结论；真实provider仍为119。

2026-10-05 报告 R1：`evaluation/runner/run_trials.py` 保留既有 `summary` / `trials` 字段，报告升级为 schema 3.0，记录案例/fixture/grader/runner/配置/环境身份及逐 trial 单调时钟耗时。`compare_results.py` 只读比较两份兼容报告，Agent 代码版本可不同，控制变量须一致；缺失指标不当零，历史 2.1 报告不可冒充可比报告。成功率分母仍为 pass+fail，费用为 unknown/null；退出码 0 正常、1 候选失败、2 不可比较、3 阈值回归。默认成功率降幅 0、耗时/token 增幅 10%，只用于离线观察，不代表真实模型成绩。详见 `docs/evaluation-offline-quickstart.md`。

阶段 1I 离线统一入口为 `evaluation/runner/run_offline_evaluation.ps1`：必须显式选择 `-OwnCases` / `-PublicMock` / `-DockerAcceptance`，可组合；backend 仅 offline。复用现有 Python runner、公共 mock pipeline 与显式 Docker 测试；在新的 D 盘 `stage1i-*` 目录生成受限 POM，不改仓库 POM、不依赖历史 1H POM。缓存固定 `D:/codextest/taoplan-eval-work/m2`，临时目录/JVM/Surefire/Python 输出均在 D 盘，不安装、拉取或清理。报告分开列 process/run、candidate verdict、infrastructure acceptance 和未执行项；公共 marker 的 completed/fail 不得当作解题成功。详见 `docs/evaluation-offline-quickstart.md`。镜像来源信任、Git 历史、单任务与无 live 授权等边界保留；1J 已补本地镜像 ID 固定与宿主遍历预算。

- Java 17+ / Maven
- 可选：`ripgrep`（`grep_code` 会优先使用；未安装时自动回退 Java 扫描）
- 至少一个 API Key：`GLM_API_KEY` / `DEEPSEEK_API_KEY` / `STEP_API_KEY` / `KIMI_API_KEY` / `FREELLMAPI_API_KEY` / `XFYUN_MAAS_API_KEY` / `AGNES_API_KEY`

## 常用命令

```bash
cp .env.example .env
mvn clean package        # 默认跳过测试，优先产出可手工验收 jar
.\run-taoplan.ps1       # Windows 推荐：自动选择 Java 17+ / UTF-8 / inline 彩色渲染 / 项目专属运行状态
.\run-taoplan.ps1 -Renderer plain -NoColor   # Windows 纯文本兼容性兜底
.\run-taoplan.ps1 wechat setup   # 主动绑定微信 iLink 通道，默认不开启
.\run-taoplan.ps1 wechat start   # 前台启动微信通道
/wechat                   # 交互式 CLI 内扫码绑定并后台启动微信通道
mvn test -Pquick          # 常规回归
mvn test -Pphase16-smoke  # TUI 相关
mvn test -Dtest=XxxTest -DskipTests=false   # 针对性
mvn test -DskipTests=false                  # 全量回归
java -cp target/tao-plan-agent-1.0-SNAPSHOT.jar com.paicli.eval.PublicBenchmarkMain --task-dir <D盘任务目录> --work-dir <D盘工作目录> --mode gold  # 单任务无模型公共 verifier pilot
/init                    # 生成精简项目级记忆 PAI.md；已有文件不覆盖，/init --force 可重写
/review [--staged|--base <ref>|<base>...<head>|--patch <path>] [focus]  # 本地只读 PR/代码审查（PR_REVIEWER 仅本地只读工具）
/export                  # 导出当前 ReAct 会话为 Markdown，包含完整 system prompt
/trace                   # 导出最近一次运行的轻量 Run Trace Debug Report 到项目 tmp/
```

## 架构概览

三条主执行路径，共享 ToolRegistry / MemoryManager / SnapshotService / 轻量 Run Trace：

| 路径 | 入口 | 触发 |
|------|------|------|
| ReAct | `Agent.java` | 默认模式 |
| Plan-and-Execute | `PlanExecuteAgent.java` | `/plan` |
| Multi-Agent | `AgentOrchestrator.java` | `/team` |

Run Trace 当前是轻量调试报告，不是完整 Better Harness 或评测平台。它记录最近一次 ReAct / Plan / Team 运行的成功状态、工具调用、LLM token、计划指标、HITL/Policy 结果和错误摘要；工具 outcome 覆盖 allow / deny / error / cancelled / timeout / skip；`/trace` 会把 Markdown 报告写入项目内 `tmp/trace-report-*.md`。

`com.paicli.eval` 是与 Run Trace 分离的确定性评测契约和 fixture grader。评测通过率只使用 `pass + fail` 作分母；`infra_error`、人工取消/未归类、未启动和不适用 trial 必须单列。当前冻结编码案例位于 `evaluation/suites/coding/cases`，fixture/grader 分别位于 `evaluation/suites/coding/fixtures/{tiny-java,mvp-java}` 和 `evaluation/suites/coding/graders/{tiny-java,mvp-java}`；PR 审查离线套件位于 `evaluation/suites/pr-review/{manifest.json,cases,fixtures,graders}`（8 个案例、`review` 模式、独立编译型 `PrReviewSuiteGrader.java`），与编码套件相互独立，Gate A live 仍仅允许 `read-only-locate`。

Windows 下统一通过 `run-taoplan.ps1` 启动。它优先使用有效的 `JAVA_HOME`，其次查找 PATH 中的 Java，并要求 Java 17+；当前本机 JDK 路径只作为兼容回退。脚本保持 UTF-8，默认设置 `PAICLI_RENDERER=inline` 并清除父 PowerShell 遗留的 `NO_COLOR`；需要纯文本时显式使用 `-Renderer plain -NoColor`。经典 Windows Console Host 无法显示 Emoji 时，inline renderer 自动把图标降级为 `[PLAN]` / `[THINK]` / `[OK]` 等文本标签；现代终端保留 Emoji，`-Dpaicli.render.emoji=true|false` 可覆盖探测结果。脚本传入 `-Duser.home=<project>/.home`，因此 `/model`、用户级 Skill、历史、MCP、审计、任务和快照状态都只写入 TaoPlanAgent 的 `.home/.paicli/`，不会改动原版 PaiCLI 使用的用户级 `~/.paicli/`。Side-Git 发现快照根位于项目内时会自动排除该目录，并忽略 `.home`、`.m2`、`tmp` 等运行/构建缓存；同一项目的快照写入跨进程串行。不要用裸 `java -jar` 做 TaoPlanAgent 日常验收。

核心内置工具 11 个：`read_file` / `write_file` / `list_dir` / `glob_files` / `grep_code` / `execute_command` / `create_project` / `search_code` / `web_search` / `web_fetch` / `revert_turn`

代码库理解默认走实时探索：`glob_files` 找候选文件、`grep_code` 精确定位符号或字符串、`read_file` 按需读取具体行段。`grep_code` 优先使用本机 `ripgrep`，不可用时回退到 Java 扫描；结果受 `max_results` / `head_limit` / `max_chars` 预算约束，返回 `partial: true` 或 `suggested_reads` 时应继续缩小搜索范围或按建议读取行段。`search_code` 是 RAG 语义辅助，适合模糊自然语言、关键词不明确、常规搜索无果、巨型/跨知识检索场景，不作为精确代码定位的首选。

MCP 动态工具：`mcp__{server}__{tool}`（+ resources 虚拟工具）。注册时会按 server 名、工具名、description 启发式标记权限等级：`read-only`、`write`、`browser-sensitive`、`external-side-effect`；Planner / Reviewer 只允许 `read-only` MCP，Worker 可调用但仍走 HITL/策略/审计。

MCP 配置会合并用户级 `~/.paicli/mcp.json` 与项目级 `.paicli/mcp.json`；`${VAR}` 支持系统环境变量、系统属性、项目 `.env`、用户 `~/.env`。检测到 `STEP_API_KEY` 时会自动内置 `step_search` 远程 MCP（显式同名配置优先）。

DeepSeek V4 / Kimi thinking 模式下，assistant tool-call 消息的 `reasoning_content` 必须随下一轮请求历史带回；其他 provider 默认只把 reasoning 写日志 / 展示。
DeepSeek SSE 调用默认强制 HTTP/1.1，避免部分网络/网关下 HTTP/2 长流被远端重置成 `stream was reset: INTERNAL_ERROR`。
DeepSeek 当前按文本 provider 处理：`supportsImageInput()` 返回 false，历史或工具回灌里的图片 `ContentPart` 会在请求序列化时替换为文本提示，不能把 `image_url` block 发给 DeepSeek API。

讯飞星辰 MaaS provider 名为 `xfyun`，默认 Base URL 为 `https://maas-api.cn-huabei-1.xf-yun.com/v2`。`model` 必须使用服务管控页展示的 `modelId`；公开模型名 / Hugging Face 仓库名不一定可直接调用。微调模型用 `/config provider xfyun --lora-id <resourceId>` 配置服务卡片上的 resourceId，TaoPlanAgent 会作为 HTTP header `lora_id` 发出。`xfyun` 当前按 MaaS 文档走纯对话请求，不向上游发送内置工具列表。
Agnes provider 名为 `agnes`，默认 Base URL 为 `https://apihub.agnes-ai.com/v1`，默认模型 `agnes-2.0-flash`，走 OpenAI-compatible Chat Completions，默认 1M context window，支持流式输出和 tools。

## 仓库结构

```
src/main/java/com/paicli/
├── agent/       Agent.java, PlanExecuteAgent.java, SubAgent.java, AgentOrchestrator.java
├── cli/         Main.java, CliCommandParser.java, PlanReviewInputParser.java
├── browser/     BrowserSession, BrowserGuard, SensitivePagePolicy
├── llm/         GLMClient, DeepSeekClient, StepClient, KimiClient, FreeLlmApiClient, AgnesClient
├── context/     ContextProfile, ContextMode, TokenUsageFormatter
├── memory/      MemoryManager, ConversationHistoryCompactor, LongTermMemory
├── plan/        Planner, ExecutionPlan, Task
├── rag/         CodeIndex, CodeRetriever, VectorStore, CodeChunker
├── lsp/         LspManager, LspDiagnosticFormatter
├── prompt/      PromptAssembler, PromptContext, PromptRepository
├── image/       ImageReferenceParser
├── runtime/     api/ (RuntimeApiServer) + task/ (DurableTaskManager)
├── snapshot/    SideGitManager, SnapshotService
├── tool/        ToolRegistry
├── wechat/      iLink client, account store, message loop, non-interactive policy
├── mcp/         McpClient, McpServerManager, transport/, resources/, mention/
├── hitl/        HitlToolRegistry, ApprovalPolicy, TerminalHitlHandler
├── web/         SearchProvider, WebFetcher, HtmlExtractor, NetworkPolicy
├── policy/      PathGuard, CommandGuard, AuditLog
├── skill/       SkillRegistry, SkillContextBuffer, SkillIndexFormatter
└── render/      Renderer, InlineRenderer, PlainRenderer, RendererFactory
```

启动与 inline 渲染当前约定：

- 开屏 Banner 使用无右边框的简洁布局，避免 CJK/ANSI 字宽导致右侧竖线错位；Phase 22 后默认是 TaoPlan 主题彩色 logo + Qoder 风格首屏，只展示模型、MCP、Skill、ReAct 状态和三条 getting-started tips，不再把 MCP server 明细刷成启动日志。
- inline 模式使用 JLine 4 的 LineReader 编辑能力，默认提示符是高亮 `>> `，右提示显示 `task · / commands · @path`。
- 默认 CLI 启动路径应先 `Renderer.start()` 并初始化底部 dock；inline 首屏不要在 `readLine` 前裸写 stdout，而是通过 `InlineRenderer.installStartupScreen(...)` 挂到 `LineReader.CALLBACK_INIT`，首次进入输入时用 `printAbove` 一次性显示完整 Banner + tips，避免 logo 被 LineReader 首次重绘滚出可视区域。
- `BottomStatusBar` 现在是 JLine `Status` 托管的底部 dock：由 JLine 维护滚动区域和状态行位置，不再手写 `\n` / `moveUp` / `CLEAR_TO_EOS` 清屏。输入期会把 LineReader 光标定位到 dock 上方一行，让高亮 `>>` 输入行和 Status 同处底部区域；dock 保留两类信息：上层模式 + MCP/Skill 摘要，下层 TaoPlan / model / phase / ctx 百分比与 token / cost / elapsed / cwd。关键字段使用 TaoHybridRAG 风格配色（primary #28d7d3，info #36aeea，success #5dbd8b，warning #e7b44b，error #e76383），但纯文本格式和宽度裁剪逻辑要保持稳定。`ctx` 表示当前仍会带入下一轮请求的上下文估算；`in/out/cache` 表示最近任务的 LLM 调用统计，二者不要混用。
- 普通任务和斜杠命令提交后，`Main` 会把本轮原始输入以暗色整行块写回 transcript：输入态左提示是高亮 `>> `，提交回显左提示改为 `>`；单行输入只占一行，不额外追加空白行。普通任务随后再展开 MCP resource / 本地 `@path` 并进入 Agent；不要只依赖 JLine 提交行残留，否则 activity 重绘或 dock 刷新可能让用户输入从可见历史里消失。`/clear` 清空 conversationHistory、shortTermMemory、待注入 Skill buffer，并重建不含上一轮检索记忆的 system prompt；长期记忆保留。`/compact` 会手动压缩当前 ReAct conversationHistory，不等待上下文阈值触发，保留最近 1 个 user 轮次和 tool_call/tool_result 边界。
- ReAct LLM 调用期间，inline renderer 使用固定高度 live thinking 区动态显示 `Thinking...` 和灰色竖线 reasoning 预览；该区域只能清理自己刚打印的几行，不能用独立 JLine `Display.update()` / `CLEAR_TO_EOS` 向上覆盖 transcript。content 或 tool call 开始前先清掉 live 区，再把完整 reasoning 引用块落到正文区，正文回答用低调标记起始，不再刷强标题。
- 交互期输出应优先走 `Renderer.stream()`；`Main`、`PlanExecuteAgent`、`Planner`、`AgentOrchestrator` 都支持把输出流接到 inline renderer，避免直接争抢 stdout。`CodeIndex` 的索引进度通过 `ProgressListener` 注入，`/index` 应绑定到当前 renderer 输出流。
- Phase 22 开始，`InlineRenderer` 可绑定当前 `LineReader`；当 `LineReader.isReading()` 为 true 时，`Renderer.stream()` 的完整行输出优先通过 `LineReader#printAbove` 显示在输入行上方，未绑定 / 非读取态 / 测试路径回退到原 `PrintStream`。
- Markdown 表格渲染要按当前终端列宽分配列宽；长内容在单元格内部换行，不能依赖终端自动折行把整行表格打散。
- ReAct 正常结束后不再把 `📊 Token: ...` 打进正文区；token/cost/elapsed 会保留在底部强状态行，phase 回到 `idle`。
- 默认 CLI 启动路径应尽早建立 `Terminal -> LineReader -> Renderer`，启动 Banner、模型加载、MCP 启动、Skill summary、ReAct 提示和退出提示都应走 `Renderer.stream()`；除 fatal bootstrap / runtime API / legacy TUI 降级外，不要在交互主路径新增裸 `System.out.println`。
- 启动期 MCP 不得阻塞首屏：CLI 默认最多等待 8 秒（`PAICLI_MCP_STARTUP_WAIT_SECONDS` / `-Dpaicli.mcp.startup.wait.seconds` 可调），超时后保留未完成 server 为 `STARTING` 并后台继续初始化；`/mcp` 查看最新状态。
- `LineReader` 使用 `PaiCliHighlighter` 做输入实时高亮：slash 命令、`@` 引用、`@image:`、`@clipboard`、敏感词和明显危险 shell 片段会在编辑阶段被标记；不要把这类视觉提示混入最终提交文本。
- `LineReader` 使用 `PaiCliCompleter` 做上下文补全：`/model` provider、`/mcp` 子命令与 server、`/skill` 子命令与 skill name、`/task` / `/browser` / `/snapshot` 子命令、`@image:` 本地路径、本地 `@path` 和 MCP resource `@server:uri` 引用都应从同一个 completer 出口维护。
- 普通用户输入进入 Agent 前会先展开 MCP resource mention，再由 `LocalPathMentionExpander` 展开本地 `@path`：文件会内联为 `<file>` 块，目录会内联为 `<directory>` 列表；绝对路径或符号链接逃逸项目根时保持原文不展开。
- `LineReader` 使用 `PaiCliHistory` 持久化输入历史到 `~/.paicli/history/input.history`；如果 `paicli.history.file` / `PAICLI_HISTORY_FILE` 指向目录，也会自动使用该目录下的 `input.history`，避免把目录当文件读；默认忽略空白、重复、明显密钥/Bearer、base64 图片和超长输入，用户可用 `/history clear` 清空本机输入历史。
- 启动期会加载 `~/.paicli/PAI.md`、项目根 `PAI.md`、项目根 `.paicli/PAI.md`、`PAI.local.md`、`.paicli/PAI.local.md`，按此顺序注入 Project Context；`@relative/path.md` 可导入项目根内文件，总注入内容有字符预算，避免项目记忆变成 token 噪音。
- `/init` 会根据当前项目生成短 `PAI.md`，只放 commands / project positioning / architecture / pitfalls / don'ts；默认不覆盖已有文件。
- `/export` 导出当前 ReAct `conversationHistory` 为 Markdown 到 `~/.paicli/exports/session-*.md`；只支持无参数命令，包含完整 system prompt，便于检查 LLM 实际接收前的指令。
- `/trace` 导出最近一次运行的轻量 Run Trace Debug Report 到当前项目 `tmp/trace-report-*.md`；只支持无参数命令，报告包含运行概要、LLM/工具/计划统计、HITL/Policy 拦截摘要、错误列表和建议复盘问题。
- JLine 交互升级计划记录在 `docs/phase-22-jline-interaction-upgrade.md`。

## 关键行为约束（Agent 必读）

### Memory

- 长期记忆只通过 `/save` 或用户明确要求保存；不要自动提取事实
- `PAI.md` 管团队共享的项目规则，长期记忆管个人或项目作用域的稳定事实；不要把一次性协作经验写进 `PAI.md`
- 长期记忆只保存跨会话稳定事实，不保存临时指令；默认项目级作用域，跨项目通用偏好才用 global
- 长期记忆必须可审计和可删除：`/memory list` / `/memory search <关键词>` / `/memory delete <id>` / `/memory clear`
- 两道压缩不要混淆：shortTermMemory 压缩 vs conversationHistory 压缩（后者是防 window 超限的关键）
- 自动压缩阈值按大窗口 Agent CLI 的实践预留摘要输出和安全缓冲：大窗口使用 `window - 20k - 13k`，例如 200k 窗口约 167k 触发、1M 窗口约 967k 触发；小窗口按比例缩小预留。

### HITL + 策略层

- 拦截顺序：HitlToolRegistry → ToolRegistry → PathGuard/CommandGuard
- ToolRegistry / HitlToolRegistry 会把工具结果、批量工具取消/超时、角色权限拒绝、策略拒绝和 HITL 审批结果写入轻量 Run Trace；AuditLog 仍是危险工具审计事实源。
- Team 模式会先做角色权限拦截，避免 Planner / Reviewer 的越权写入或副作用调用进入人工审批；Worker 仍按原 HITL → ToolRegistry → PathGuard/CommandGuard 路径执行。
- 用户无法批准策略拒绝的请求
- PathGuard 强制路径限定在项目根内
- CommandGuard 是辅助黑名单，不是主防线
- Reviewer 只允许只读工具、`browser_status`、`load_skill` 和白名单测试命令；Planner 只允许规划辅助、搜索、只读上下文和 `load_skill`。角色过滤不是容器/VM 沙箱。
- 微信 iLink 通道没有人工审批面板，必须走非交互式默认拒绝策略：只读工具默认允许，`execute_command` 必须精确命中命令白名单，`mcp__*` 必须命中 MCP 白名单，`revert_turn` 和浏览器会话切换默认拒绝，文件写入仍由 PathGuard 限定在绑定 workspace 内。

### Plan 审阅交互

- `Enter` 执行 / `Ctrl+O` 展开 / `ESC` 取消 / `I` 补充重规划
- 折叠计划展示应包含 `summarize()`、规划校验报告和 Mermaid DAG 导出文本；`Ctrl+O` 仍展示 `visualize()` 完整计划
- `visualize()` 的计划框按终端最终显示文本计算列宽；中文、emoji 以及旧 Windows 控制台的 `[WAIT]` 等降级标签都必须先完成兼容转换，再换行和补齐右边框
- 执行前必须通过 `ExecutionPlan.validate()`；error 会停止执行，warning 只提示，不阻断合理计划
- 规划校验至少覆盖空任务、重复 task id、非法依赖、循环依赖、自依赖、任务数过多、无起点任务；任务粒度检查先做 warning
- 方向键不应被误判为 ESC
- 涉及改动要连 raw mode 和回退路径一起看

### 并行工具

- 三条路径都走 `executeTools()`，不手写 for-loop
- 默认最多 4 个并发，结果保持原始顺序

### Web + Browser

- 每轮 system prompt 会注入当前日期/时区，用于相对日期理解；联网搜索不再由 prompt 的 Freshness Policy 强制，是否调用 `web_search` 交给模型基于工具 schema 和用户目标自主决定。
- “当前项目/当前 README/当前文件/当前代码”等表达属于本地上下文任务，通常应由模型选择 `glob_files` / `grep_code` / `read_file`，而不是联网工具。
- 当前模型为 `step-3.7-flash*` 且自动/显式 `step_search` MCP 的 `web_search` / `web_fetch` 已就绪时，内置 `web_search` / `web_fetch` 会优先转调 StepSearch MCP；未就绪或调用失败时回退到原 SearchProvider / WebFetcher。
- 已知 URL 先 `web_fetch`，SPA/防爬墙 fallback 到 Chrome DevTools MCP
- 浏览器读取优先 `take_snapshot`，不默认 `take_screenshot`
- 公开页面不要提前切 shared 模式

### Skill

- system prompt 索引段注入三处提示词，上限 20 个 / 4KB
- `load_skill` → SkillContextBuffer → 下一轮 user message 前置注入
- Skill 三层加载已存在：jar 内置 < 用户级 `~/.paicli/skills/<name>/` < 项目级 `.paicli/skills/<name>/`，项目级同名覆盖前两层。
- 当前项目新增 4 个 project-level 场景手册：`task-planning`、`java-code-review`、`agent-debug`、`repo-edit`。它们是按需加载的任务操作手册，不改变工具权限模型。
- ReAct、Plan task executor、Team SubAgent 都注入同一份 Skill 索引；`load_skill` 通过共享 `ToolRegistry` 写入 `SkillContextBuffer`。Team 模式当前共享 buffer；阶段 4 只在角色 prompt 和工具过滤中推荐 `task-planning` / `repo-edit` / `java-code-review`，未做破坏性 buffer 重构。

## 修改时的硬规则

### 1. 改行为 → 同步文档

`AGENTS.md` / `README.md` / `ROADMAP.md`（仅状态变化时）

### 2. 改命令入口 → 联动

`Main.java` + `CliCommandParser.java` + 测试 + `README.md` + `AGENTS.md`

未识别的 `/xxx` 在 CLI 层直接报"未知命令"，不回退给 Agent。

### 3. 改 Plan 审阅交互 → 联动

`Main.java` + `PlanReviewInputParser.java` + 测试 + 手工验证

### 4. 改工具集 → 联动

`ToolRegistry.java` + Agent/PlanExecuteAgent/SubAgent 提示词 + 可能 Planner 提示词 + 文档

### 5. 改模型/接口 → 联动

对应 Client + `LlmClientFactory.java` + `.env.example` + 文档

### 5.1 改 Embedding → `EmbeddingClient` + `VectorStore` + `.env.example` + 文档

### 5.2 改 Web/搜索 → `web/` 相关 + ToolRegistry + `.env.example` + 文档 + 测试

### 5.3 改 Memory → `MemoryManager` + `LongTermMemory` + `TokenBudget` + 测试 + 文档

### 5.4 改 HITL/策略 → `policy/` + ToolRegistry + HitlToolRegistry + 提示词 + `.env.example` + 文档 + 测试

### 5.5 改 MCP → `mcp/` + ToolRegistry + HITL + AuditLog + 提示词 + 文档 + 测试

### 6. 不提交 `.env` / 真实 API Key / `target/` 产物

### 7. 保持代码可读性，不过度抽象

## 验证路径

| 场景 | 命令 |
|------|------|
| 代码搜索工具 | `mvn test -Dtest=ToolRegistryTest,CodeSearchGoldenSetTest,ApprovalPolicyTest` |
| 命令解析 | `mvn test -Dtest=CliCommandParserTest,PlanReviewInputParserTest,MainInputNormalizationTest` |
| DAG/Plan | `mvn test -Dtest=ExecutionPlanTest,PlanExecuteAgentTest -DskipTests=false` |
| Multi-Agent | `mvn test -Dtest=AgentRoleTest,AgentMessageTest,AgentOrchestratorTest` |
| TUI/终端 | `mvn test -Pphase16-smoke` |
| RAG | `mvn test -Dtest=CodeChunkerTest,CodeAnalyzerTest,VectorStoreTest,CodeIndexTest` |
| 常规回归 | `mvn test -Pquick` |

## 给新线程的导航

1. 先看本文件 → 2. `README.md` → 3. `Main.java` → 4. 按任务进入对应模块

| 任务类型 | 先看 |
|----------|------|
| CLI 命令 | Main.java + CliCommandParser.java |
| 规划/DAG | PlanExecuteAgent.java + Planner.java + ExecutionPlan.java |
| 工具调用 | ToolRegistry.java + Agent.java |
| 代码搜索 | ToolRegistry.java (`glob_files` / `grep_code` / `read_file`) |
| 模型/API | llm/*Client.java + LlmClientFactory.java |
| RAG 语义辅助 | CodeRetriever.java + CodeIndex.java + VectorStore.java |
| Multi-Agent | AgentOrchestrator.java + SubAgent.java |
| MCP | McpServerManager.java + McpClient.java |
| TUI/渲染 | render/Renderer.java + RendererFactory.java |

## 当前已知边界

以下在路线图但未交付：容器/VM 沙箱 / MCP OAuth + sampling + server 自动重启 / 第三方细粒度 ACL

不要把 `ROADMAP.md` 中"将来要做"误读成"现在已有"。

## 持续维护约定

形成稳定协作规则时直接补进本文件，不要只留在聊天记录里。详细实现细节补到 `docs/agents-reference.md`。
