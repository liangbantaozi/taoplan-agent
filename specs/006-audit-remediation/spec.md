# 006 审查边界、引用核验与证据归档

状态 **已于 2026-12-01 获用户批准，实施中**。2026-12-01 接手基准为 codex/evaluation-system 的 d7d9ef9 及本地 004/005 未提交改动。范围限本规格。执行计划与任务分工见 plan.md、STATUS.md 和 tasks/。

## P1 审查工具与数据边界

- PR_REVIEWER 的工具定义和实际分派均拒绝所有 mcp__*，覆盖标为只读的本地服务、资源工具及模型直接构造的调用。实际 CLI 的审查提示也排除 MCP 资源索引。其他角色沿用原策略。
- 从 ReviewDiffCollector 提取一份角色专用的路径判定，覆盖现有敏感文件和忽略目录，包括任意层级的 .env*、backups/。五个本地工具在读内容、遍历、构造结果前执行策略。检查规范化的相对路径与实际目标，阻断通过别名、符号链接或路径穿越访问。目录列表、glob、grep 的宽查询、搜索片段、错误和审查提示都不得泄露受限条目的内容或名称。以允许文件为正对照。
- search_code 须提供受限的本地只读查询，复用本地检索实现，避免触发远程 embedding 或创建索引。覆盖实际 CLI 注册器及单次、批量执行入口。grep 的执行路径均须满足同一策略。
- 按区块解析 diff 头中的源和目标，核对 ---/+++、rename、copy 与 diff --git 声明的一致性。任一侧敏感、路径不明或声明冲突时整块丢弃。新建/删除仅在对应侧接受 /dev/null。覆盖中文、空格、八进制引号、真实 a/ 或 b/ 子目录、hunk 中貌似路径的文本、纯 rename/copy 和异常块后的正常块。

## P1 报告引用与独立判分

- grader 独立从固定夹具定义缺陷锚点。SQL 拼接在 OrderRepository 第 13 行，空引用在 UserDiscountService 第 8 行，竞争涉及 TokenCache 第 11–16 行的读写，资源泄漏涉及 ReportExporter 第 23–29 行。按案例冻结必要锚点，分别测试。引用只接受正整数或正序闭区间，须落在文件内且覆盖缺陷锚点。更新脚本模型的错误坐标，保留原始结果和旧 grader 身份。
- 负对照仅把正确 SQL 意见的引用换成同文件第 20 行，其余字段完全相同，grader 必须 FAIL。另测空值、非数字、零、逆序、溢出及越过末行。8 个 mock 案例逐项验证。
- /review 输出逐条标示引用已核验、无效或缺少可核验材料。检查项目边界、敏感路径、文件存在及坐标范围。工作树核对实际侧，staged 核对 index，BASE_REF 核对指定 head，patch 按可证实的目标侧行号核对，材料不足明确标示。覆盖目标版本与磁盘副本不一致的情形。无效引用须在报告可见，保留原意见及 HIGH/CRITICAL 的 verdict 下限。

## P2 收集器及复算入口

- patch、Git 输出和未跟踪文件的读取及累积均有上界，包括无换行的超长行和 stderr。保留 64 KiB UTF-8 预览及完整 Unicode 码点，截断标记与统计反映实际读取范围。stdout/stderr 并发消费，启动后的读取、等待及收尾共享 30 秒截止时间，超时时终止该次子进程并释放流。用可控子进程测试持续输出、管道阻塞及超时，补充多字节字符跨缓冲区、超长单行和小输入兼容用例。
- 在当前真实仓库，以既有提交作为 BASE_REF 两端，独立从 Git 核对已知变更路径及预览。例如 026eb3c…d7d9ef9 包含新增 docs/evaluation-delivery-status.md。另以 1abc686…d7d9ef9 覆盖迁移历史。只读取现有引用，保留已有临时仓库测试。
- 据 005 原始 Surefire XML 更正三处记录为 16 类、196 项、188 通过、8 跳过、0 失败/错误。跳过含 6 个默认 Docker 用例及 2 个 Windows 符号链接权限用例。历史 XML 原样保留。新增 evaluation/README.md，链接 coding/review manifest、fixture、grader、runner、公共基准与离线指南，标明 review 使用 Python runner，给出逐 trial 与 XML 复算入口。

## 预计涉及文件

| 范围 | 预计文件（相对仓库） |
| --- | --- |
| 角色及搜索 | src/main/java/com/paicli/tool/ 下 ToolPermissionPolicy.java、ToolRegistry.java、JavaCodeSearchEngine.java；按实现复用 CodeSearchEngine.java、RipgrepCodeSearchEngine.java、policy/PathGuard.java；核对 hitl/HitlToolRegistry.java 实际分派 |
| 审查 | src/main/java/com/paicli/cli/Main.java、review 包下 PrReviewRunner.java、ReviewDiffCollector.java、ReviewDiffBundle.java、ReviewReport.java、ReviewReportFormatter.java，按需新增共享路径策略及引用核验类 |
| 判分 | evaluation/suites/pr-review/graders/PrReviewSuiteGrader.java、src/main/java/com/paicli/eval/ScriptedEvalLlm.java |
| 回归 | src/test/java/com/paicli/ 下 tool/ToolRegistryTest.java、review/PrReviewRunnerTest.java、review/ReviewDiffCollectorTest.java、eval/PrReviewEvalSuiteTest.java，按需覆盖 hitl/HitlToolRegistryTest.java 与报告测试 |
| 说明 | AGENTS.md、docs/evaluation-public-benchmark-subset.md、specs/005-gson-legacy-controls/STATUS.md、evaluation/README.md、本阶段规格与批准后的任务记录 |

## 写入范围与验收

用户已批准新建外部根 D:/codextest/taoplan-eval-work/sdd-006-audit-remediation-20261201/。backup/ 保存改前实际字节、相对路径、长度、SHA-256、Git 状态及验证状态；round-1/、round-2/ 分别保存独立构建输出、Surefire XML、Python 测试日志、8 案例 mock 逐项结果、运行参数、退出码及证据哈希。失败尝试另用新目录保留。临时文件使用用户指定的 D:/codextest/taoplan-eval-work/tmp/，离线依赖复用其同级 m2/。

执行前检查写入及测试副作用。005 统计从历史 XML 只读复算。006 两轮各自运行受影响的 Java 回归、相关 Python runner 测试与 review mock 矩阵，分别复算通过、失败、错误、跳过和预期拒绝，标明环境导致的未验证项。固定用户指定的 JDK 17、Maven -o、D 盘缓存及临时目录，禁用 Python 字节码写入。涉及公共测试时使用 logback-public-solve.xml。两轮使用同一版本与输入。主控独立检查原始证据和工作树差异。

真实模型、网络下载、Docker、删除、提交、切分支、打标签和推送均无本阶段授权。部分已有测试会在临时 Git 仓库中 commit/checkout，JUnit 默认可能清理临时目录。执行计划须逐项选择无该类副作用的验证，或就不可避免的隔离测试副作用另获明确授权。本规格范围内的实现及上述外部目录写入已获批准。
