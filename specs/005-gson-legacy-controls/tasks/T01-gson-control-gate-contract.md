# T01: Gson `public-task-preparation.json` 控制门禁收紧与离线构建

## 步骤
1. 备份 `PublicBenchmarkTaskSpec.java` 与 `PublicBenchmarkTaskSpecTest.java` 原始字节至 `sdd-backups-20261130\005-gson-legacy-controls\`。
2. 将 `PublicBenchmarkTaskSpec.requireAgentControls` 的 legacy 豁免条件从 `identity.equals(CATALOG.get(0)) && baselineResult == null ...` 收紧为 `"legacy-pilot-selectors".equals(testsSha256)`，使任何携带 `public-task-preparation.json` 的 Gson 任务副本在未绑定三控制时严格 fail-closed。
3. 在 `PublicBenchmarkTaskSpecTest` 补充正反对照单测，运行公共基准离线单测，并在 D 盘离线模式下执行 `mvn -o -B -DskipTests package` 生成最新宿主 JAR 记录 SHA-256。
