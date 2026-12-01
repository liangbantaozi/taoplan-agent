# 评测系统首版交付状态（2026-10-10）

公开材料说明：原始证据本地保留、未附发布。`<local-evidence-root>` 为历史证据位置占位符，不是可运行命令；历史批次未在本次重新执行。见[发布范围](evaluation-publication.md)。

可对外陈述：**离线评测平台首版已建立，工程交付完成；公共任务真实模型闭环超时待验收。** 这不表示全部验收通过，也没有公共真实解题率或费用结论。

本页为脱敏交付摘要。原始授权、报告和运行证据本地保留、未附发布；历史失败和 unknown 保留。当前整理不新增付费调用或运行计划。以下为公开阅读入口。

## 已交付能力与独立验收批次

已有 ReAct / Plan / Team 自有 mock 评测、独立 grader、预算停止与用量账本、schema 3.0 报告/只读比较、显式离线统一入口，以及公共任务控制/mock、宿主 Broker/Proxy 和清理取证流程。自有冻结矩阵为 **30 case、90 记录：71 grader PASS、19 N/A**；不是90个成功案例，成功率分母只用 pass+fail。

| 范围 | 已有独立批次结果 | 解释与限制 |
| --- | --- | --- |
| 自有离线矩阵 | 90记录：71 PASS、19 N/A | 确定性工程验收，不是模型能力成绩；见[quickstart](evaluation-offline-quickstart.md) |
| 公共控制/mock | JavaParser、Lombok、RxJava、Druid 各有三控制与三模式 mock；JavaParser 阶段九另补新契约三控制 | baseline control PASS 表示 F2P 按预期失败、P2P通过；gold/独立gold等价candidate是阳性控制。marker mock completed/candidate FAIL 是流程验收，不是解题成功；Gson legacy 缺口单列 |
| S1/B1 | 39唯一：37通过、2 Windows symlink权限跳过 | 限定源码/四工具及用量、原入口兼容；保留OS阻塞/TOCTOU残余 |
| S2/B2 | 139唯一：134通过、5默认Docker跳过 | Broker/Proxy/协议/账本/清理；原CLI当时仅preflight，S4-a随后补入口 |
| S3/C | 单个串行JUnit：6通信探针+1 JavaParser/ReAct fake E2E；25唯一方法=24通过+1预期error | completed/marker fail、scoreEligible=false、真实provider0；当时13对象停止保留 |
| S4-a离线补强 | 入口历史90通过；HTTP诊断历史61通过；后续组合单批11通过=4新增参数化调用+7既有 | 三批分列，不能相加；手动回调/替代生命周期不证明GLM真实网络或停止。监督修复另有历史18项验证，本次未重跑 |
| S5文档首版 | 首版交付包与后续附录已形成，本次整合完成 | 仅文档/hash核查，不把S4真实闭环改为PASS |

S1–S5批次来自保留首版报告（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）；其“最新n1”是2026-10-09当时检查点。各批次数不可相加，有skip的批次不能称全pass。公共控制、新旧版本和五任务来源界限见[公共专项文档](evaluation-public-benchmark-subset.md)及quickstart阶段九/十说明。

## 当前真实闭环状态

机器可读登记见status.json（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）：`S4.closed=false`、`S4.status=timeout_pending_acceptance`；S5文档首版为completed。该登记保留底层pipeline的 `error/public_solve_infrastructure_stop`，候选仍为 `not_evaluated`、`scoreEligible=false`、`infrastructureAcceptance=false`；登记不把候选改成FAIL或把阶段改成取消。

最新授权单次尝试为 JavaParser4538 / ReAct / GLM-4.5-air 非流式 n1，无重试：4 dispatch意图，3 known、1 unknown；已知input 27,561 + output 1,117 = 28,678 token，cached 15,714属于input子集。call4有效限119,999ms、观测120,002ms；本地REQUEST_BODY_END=4ms，未观察响应头，随后INTERRUPTED_IO。collector/verifier未启动，无candidate.patch/本次JUnit XML。根因unknown，不能推断上游没有生成、已经停止或不计费。

阶段监督cleanupConfirmed=true、3次完整稳定扫描，本地进程/Broker最终静止；新唯一Agent容器`707ca83d…`由阶段和主分别确认Running=false并保留。主仅窄inspect已知完整ID，未全扫历史容器；未取得所有动态取消路径验收。收尾观察不覆盖冻结unknown，也不替代闭环验收。授权已消费，claims保留、noRetry。

证据：最新交接（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、阶段结果（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、主独立复核（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、主交付附录（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）。主此前核对17终态+11最终/不可变+8引用，hash/长度0漂移；本次仅核对实际引用的小集合，不重复全历史审计。

此前监督单次是5 known+1 unknown、已知44,837+1,083=45,920 token，collector/verifier同样未启动；见前次交接（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、主复核（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、附录（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）。只读分析（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、主复核（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、分析附录（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）只支持定位到本地请求体写出后未观察响应的等待阶段，没有新的明确生产缺陷；不同JAR/session不是严格A/B。旧失败、unknown和claims保留，不累计成完整费用账本。

## 独立最小连通观察

GLM最小连接测试observed success：唯一POST、.NET HTTP/1.1直连、非stream、max_tokens=64、提示“Reply exactly OK”；HTTP200/1,239ms，合法JSON/assistant，content空、reasoning非空。已知input9/output64=73，cached5是输入子集，费用unknown。它只证明本次鉴权/API最小可达，没有得到OK普通文本，不证明长会话、生产OkHttp多轮工具链或公共闭环；不据此修改参数或归因旧超时。

证据：result（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、主复核（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）、handoff（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）。该测试未执行评测或对应计划。

## 使用与身份入口

复用[离线quickstart](evaluation-offline-quickstart.md)、S5复现说明（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）和指标字典（原始证据本地保留、未附发布；见[公开说明](evaluation-publication.md)）。当前支持自有mock、公共marker mock、显式Docker基础设施验收、兼容schema3.0报告比较；各流程范围需分别决定，不能将mock或控制当真实解题成绩。

以下只为显式offline示例，本次未运行；该入口会离线构建，默认在仓库 tmp 内生成新产物，执行须另获相应scope/输出授权并满足既有依赖、缓存和磁盘条件：

```powershell
.\evaluation\runner\run_offline_evaluation.ps1 -OwnCases -Backend offline -JavaHome D:/tools/jdk-17 -MavenCache D:/eval-cache/m2
```

S5旧复现模板固定的是当时旧JAR，不能直接当最新真实尝试的工件。最新尝试引用固定身份为JAR `445bcb36b88042e6511dd925c6cbdf9e19317c35015970461567a7523dcc70bd`、Agent `sha256:9380bf86e2dbde41de0c0a7a8f02a7b903b215e64e4c195a58fea0b8f3c9c7fa`、verifier `sha256:748a775293d6a41904628c7cecc1e4a6ba62378c9dc047bc7b5b6ee585c93fa3`、spec `239770c88db58b0d10d2d868b55646bd56f605a41abad50ecaf682c7b840da6b`。仅引用已审身份，本次没有重建、inspect镜像或重验JAR；不宣称当前target/HEAD/工作树与其等价。

## 待验收与后续可选范围

1. 公共真实闭环：先形成有证据支持的有限诊断/方案，再取得具体新授权（任务/模型/模式/n、工件与控制身份、外发范围、call/token/tool/时限、D盘/容器边界、首unknown停止与noRetry）；不默认延长timeout、改stream/thinking、禁池或复用已消费attempt。
2. Gson legacy独立baseline/三控制绑定缺口；五任务官方来源认证与计分冻结，分别作为独立范围处理。
3. 真实三模式重复、解题能力与费用结论，需要冻结重复证据及供应商用量/账单依据；不自动扩大任务或样本。
4. 镜像来源信任、Git历史、有限探针、OS/运行时/侧信道及通用不可信沙箱残余，不能由已有工程验收消除。

**全项目provider调用总量、token总量、cost均unknown/null。** 历史阶段五119调用/284,616 token只属于该阶段，r3只读三模式3/3、n=1不是公共解题率；known只计已知子集，cached不能重复加，unknown不当0。当前文档授权完成后停止，不自动启动以上可选范围。自动压缩次数不可确认，记录unknown。
