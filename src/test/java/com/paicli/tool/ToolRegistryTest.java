package com.paicli.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.browser.BrowserConnector;
import com.paicli.hitl.HitlToolRegistry;
import com.paicli.hitl.TerminalHitlHandler;
import com.paicli.mcp.protocol.McpToolDescriptor;
import com.paicli.policy.AuditLog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ToolRegistryTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void shouldRunCommandInProjectDirectory(@TempDir Path tempDir) {
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("execute_command", "{\"command\":\"pwd\"}");

        assertTrue(result.contains(tempDir.toString()));
    }

    @Test
    void shouldRejectBroadFilesystemScan() {
        ToolRegistry registry = new ToolRegistry();

        String result = registry.executeTool("execute_command", "{\"command\":\"find / -name \\\"pom.xml\\\" -type f | head -20\"}");

        assertTrue(result.contains("策略拒绝"));
    }

    @Test
    void shouldReadRequestedLineRange(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("Sample.java");
        Files.writeString(file, String.join("\n",
                "class Sample {",
                "  void first() {}",
                "  void second() {}",
                "}"));
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("read_file", "{\"path\":\"Sample.java\",\"offset\":2,\"limit\":2}");

        assertTrue(result.contains("lines 2-3 of 4"));
        assertTrue(result.contains("2 |   void first() {}"));
        assertTrue(result.contains("3 |   void second() {}"));
        assertTrue(!result.contains("class Sample {"));
    }

    @Test
    void shouldGlobFilesInsideProject(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("src/main/java/com/example"));
        Files.writeString(tempDir.resolve("src/main/java/com/example/UserService.java"), "class UserService {}\n");
        Files.writeString(tempDir.resolve("README.md"), "# demo\n");
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("glob_files", "{\"pattern\":\"**/*Service.java\"}");

        assertTrue(result.contains("src/main/java/com/example/UserService.java"));
        assertTrue(!result.contains("README.md"));
    }

    @Test
    void shouldGlobRootFileByName(@TempDir Path tempDir) throws Exception {
        Files.writeString(tempDir.resolve("README.md"), "# demo\n");
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("glob_files", "{\"pattern\":\"README.md\"}");

        assertTrue(result.contains("README.md"));
    }

    @Test
    void shouldGrepCodeWithLineNumbersAndContext(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("src/main/java/com/example"));
        Files.writeString(tempDir.resolve("src/main/java/com/example/UserService.java"), String.join("\n",
                "class UserService {",
                "  User getUserById(String id) {",
                "    return repository.findById(id);",
                "  }",
                "}"));
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("grep_code",
                "{\"pattern\":\"getUserById\",\"glob\":\"**/*.java\",\"context_lines\":1}");

        assertTrue(result.contains("src/main/java/com/example/UserService.java:2"));
        assertTrue(result.contains(">    2 |   User getUserById(String id) {"));
        assertTrue(result.contains("     3 |     return repository.findById(id);"));
    }

    @Test
    void shouldSkipCommonDependencyDirectoriesWhenGrepping(@TempDir Path tempDir) throws Exception {
        Files.createDirectories(tempDir.resolve("src"));
        Files.createDirectories(tempDir.resolve("node_modules/pkg"));
        Files.writeString(tempDir.resolve("src/App.java"), "class App { String marker = \"targetSymbol\"; }\n");
        Files.writeString(tempDir.resolve("node_modules/pkg/Generated.java"), "class Generated { String marker = \"targetSymbol\"; }\n");
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("grep_code", "{\"pattern\":\"targetSymbol\",\"max_results\":10}");

        assertTrue(result.contains("src/App.java:1"));
        assertTrue(!result.contains("node_modules"));
    }

    @Test
    void shouldExposePartialWhenGrepReachesHeadLimit(@TempDir Path tempDir) throws Exception {
        String previous = System.getProperty("paicli.search.disable.rg");
        System.setProperty("paicli.search.disable.rg", "true");
        try {
            Files.writeString(tempDir.resolve("Many.java"), String.join("\n",
                    "class Many {",
                    "  String first = \"needle\";",
                    "  String second = \"needle\";",
                    "}"));
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());

            String result = registry.executeTool("grep_code",
                    "{\"pattern\":\"needle\",\"head_limit\":1,\"max_results\":10}");

            assertTrue(result.contains("Many.java:2"));
            assertTrue(!result.contains("Many.java:3"));
            assertTrue(result.contains("partial: true"));
            assertTrue(result.contains("head_limit=1"));
            assertTrue(result.contains("suggested_reads"));
            assertTrue(result.contains("read_file {\"path\":\"Many.java\""));
        } finally {
            restoreSystemProperty("paicli.search.disable.rg", previous);
        }
    }

    @Test
    void shouldExposePartialWhenGrepResultReachesCharacterBudget(@TempDir Path tempDir) throws Exception {
        String previous = System.getProperty("paicli.search.disable.rg");
        System.setProperty("paicli.search.disable.rg", "true");
        try {
            String longNeedleLine = "needle " + "x".repeat(1200);
            Files.writeString(tempDir.resolve("Budget.java"), String.join("\n",
                    "class Budget {",
                    "  String first = \"" + longNeedleLine + "\";",
                    "  String second = \"" + longNeedleLine + "\";",
                    "}"));
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());

            String result = registry.executeTool("grep_code",
                    "{\"pattern\":\"needle\",\"max_results\":10,\"max_chars\":1000}");

            assertTrue(result.contains("Budget.java:2"));
            assertTrue(result.contains("partial: true"));
            assertTrue(result.contains("max_chars=1000"));
        } finally {
            restoreSystemProperty("paicli.search.disable.rg", previous);
        }
    }

    @Test
    void shouldTimeoutLongRunningCommandWithoutHanging(@TempDir Path tempDir) {
        ToolRegistry registry = new ToolRegistry(1);
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("execute_command", "{\"command\":\"sleep 2\"}");

        assertTrue(result.contains("命令执行超时"));
    }

    @Test
    void shouldRouteWebSearchThroughStepSearchMcpForStep37Flash() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.setCurrentModel("step", "step-3.7-flash");
        registry.registerMcpTool(stepSearchDescriptor("web_search", """
                {
                  "type": "object",
                  "properties": {
                    "query": {"type": "string"},
                    "top_k": {"type": "integer"}
                  }
                }
                """), args -> "step-result:" + args);

        String result = registry.executeTool("web_search", "{\"query\":\"Step 3.7 Flash\",\"top_k\":3}");

        assertTrue(result.contains("[StepSearch]"));
        assertTrue(result.contains("step-result"));
        assertTrue(result.contains("\"query\":\"Step 3.7 Flash\""));
        assertTrue(result.contains("\"top_k\":3"));
    }

    @Test
    void shouldRouteWebFetchThroughStepSearchMcpForStep37Flash() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.setCurrentModel("step", "step-3.7-flash");
        registry.registerMcpTool(stepSearchDescriptor("web_fetch", """
                {
                  "type": "object",
                  "properties": {
                    "url": {"type": "string"},
                    "max_chars": {"type": "integer"}
                  }
                }
                """), args -> "step-fetch:" + args);

        String result = registry.executeTool("web_fetch",
                "{\"url\":\"https://platform.stepfun.com/docs/zh/step-plan/integrations/search-mcp\",\"max_chars\":1200}");

        assertTrue(result.contains("[StepSearch]"));
        assertTrue(result.contains("step-fetch"));
        assertTrue(result.contains("\"url\":\"https://platform.stepfun.com/docs/zh/step-plan/integrations/search-mcp\""));
        assertTrue(result.contains("\"max_chars\":1200"));
    }

    @Test
    void shouldNotRouteStepSearchForOlderStepModel() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.setCurrentModel("step", "step-3.5-flash");
        registry.registerMcpTool(stepSearchDescriptor("web_search", """
                {"type": "object", "properties": {"query": {"type": "string"}}}
                """), args -> "step-result:" + args);

        String result = registry.executeTool("web_search", "{\"query\":\"Step 3.7 Flash\"}");

        assertFalse(result.contains("step-result"));
    }

    @Test
    void shouldExecuteMultipleToolInvocationsInParallelAndKeepResultOrder() {
        CountDownLatch bothStarted = new CountDownLatch(2);
        AtomicInteger current = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry() {
            @Override
            public String executeTool(String name, String argumentsJson) {
                int now = current.incrementAndGet();
                peak.updateAndGet(prev -> Math.max(prev, now));
                bothStarted.countDown();
                try {
                    assertTrue(bothStarted.await(5, TimeUnit.SECONDS), "两个工具调用应同时进入执行区");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    current.decrementAndGet();
                }
                return "result-" + name;
            }
        };

        List<ToolRegistry.ToolExecutionResult> results = registry.executeTools(List.of(
                new ToolRegistry.ToolInvocation("call_1", "first", "{}"),
                new ToolRegistry.ToolInvocation("call_2", "second", "{}")
        ));

        assertEquals(2, peak.get(), "两个工具调用应并行执行");
        assertEquals("call_1", results.get(0).id());
        assertEquals("result-first", results.get(0).result());
        assertEquals("call_2", results.get(1).id());
        assertEquals("result-second", results.get(1).result());
    }

    private static McpToolDescriptor stepSearchDescriptor(String name, String schema) throws Exception {
        JsonNode inputSchema = MAPPER.readTree(schema);
        return new McpToolDescriptor(
                "step_search",
                name,
                "mcp__step_search__" + name,
                "StepSearch " + name,
                inputSchema);
    }

    @Test
    void shouldCancelToolInvocationWhenBatchTimeoutIsReached() {
        ToolRegistry registry = new ToolRegistry(1, 1) {
            @Override
            public String executeTool(String name, String argumentsJson) {
                if ("slow".equals(name)) {
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return "result-" + name;
            }
        };

        List<ToolRegistry.ToolExecutionResult> results = registry.executeTools(List.of(
                new ToolRegistry.ToolInvocation("call_1", "slow", "{}"),
                new ToolRegistry.ToolInvocation("call_2", "fast", "{}")
        ));

        assertTrue(results.get(0).timedOut());
        assertTrue(results.get(0).result().contains("工具执行超时"));
        assertEquals("result-fast", results.get(1).result());
    }

    @Test
    void browserConnectToolUsesInjectedConnector() {
        ToolRegistry registry = new ToolRegistry();
        registry.setBrowserConnector(new BrowserConnector() {
            @Override
            public String status() {
                return "status-ok";
            }

            @Override
            public String connectDefault() {
                return "connected";
            }

            @Override
            public String disconnect() {
                return "disconnected";
            }
        });

        assertEquals("connected", registry.executeTool("browser_connect", "{}"));
        assertEquals("status-ok", registry.executeTool("browser_status", "{}"));
        assertEquals("disconnected", registry.executeTool("browser_disconnect", "{}"));
    }

    @Test
    void reviewerWriteFileIsRejectedAndAudited(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());

            String result = registry.executeToolOutput("write_file",
                    "{\"path\":\"reviewer.txt\",\"content\":\"x\"}",
                    ToolAccessContext.role("REVIEWER")).text();

            assertTrue(result.contains("角色权限拒绝"));
            assertFalse(Files.exists(tempDir.resolve("reviewer.txt")));
            AuditLog.AuditEntry entry = registry.getAuditLog().readRecent(1).get(0);
            assertEquals("deny", entry.outcome());
            assertEquals("REVIEWER", entry.role());
            assertEquals("write", entry.permissionLevel());
        });
    }

    @Test
    void plannerWriteOperationIsRejected(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());

            String result = registry.executeToolOutput("create_project",
                    "{\"name\":\"planner-demo\",\"type\":\"java\"}",
                    ToolAccessContext.role("PLANNER")).text();

            assertTrue(result.contains("角色权限拒绝"));
            assertFalse(Files.exists(tempDir.resolve("planner-demo")));
        });
    }

    @Test
    void workerWriteOperationStillUsesNormalToolPath(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());

            String result = registry.executeToolOutput("write_file",
                    "{\"path\":\"worker.txt\",\"content\":\"ok\"}",
                    ToolAccessContext.role("WORKER")).text();

            assertTrue(result.contains("文件已写入"));
            assertEquals("ok", Files.readString(tempDir.resolve("worker.txt")));
            AuditLog.AuditEntry entry = registry.getAuditLog().readRecent(1).get(0);
            assertEquals("allow", entry.outcome());
            assertEquals("WORKER", entry.role());
            assertEquals("write", entry.permissionLevel());
        });
    }

    @Test
    void reviewerExecuteCommandRequiresTestWhitelist(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());

            String denied = registry.executeToolOutput("execute_command",
                    "{\"command\":\"echo inspect\"}",
                    ToolAccessContext.role("REVIEWER")).text();

            assertTrue(denied.contains("角色权限拒绝"));
            assertTrue(ToolPermissionPolicy.isReviewerTestCommand("{\"command\":\"mvn test -Pquick\"}"));
            assertTrue(ToolPermissionPolicy.isReviewerTestCommand("{\"command\":\"javac -version\"}"));
        });
    }

    @Test
    void mcpPermissionLevelsDriveReviewerExposureAndExecution(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            ToolRegistry registry = new ToolRegistry();
            McpToolDescriptor read = sampleDescriptor("filesystem", "read_file");
            McpToolDescriptor write = sampleDescriptor("filesystem", "write_file");
            McpToolDescriptor browser = sampleDescriptor("chrome-devtools", "click");
            McpToolDescriptor external = sampleDescriptor("github", "create_issue");

            assertEquals(ToolPermissionLevel.READ_ONLY, ToolPermissionPolicy.classifyMcp(read));
            assertEquals(ToolPermissionLevel.WRITE, ToolPermissionPolicy.classifyMcp(write));
            assertEquals(ToolPermissionLevel.BROWSER_SENSITIVE, ToolPermissionPolicy.classifyMcp(browser));
            assertEquals(ToolPermissionLevel.EXTERNAL_SIDE_EFFECT, ToolPermissionPolicy.classifyMcp(external));

            registry.registerMcpTool(read, args -> "read");
            registry.registerMcpTool(write, args -> "write");

            List<String> reviewerTools = registry.getToolDefinitions(ToolAccessContext.role("REVIEWER"))
                    .stream()
                    .map(com.paicli.llm.LlmClient.Tool::name)
                    .toList();

            assertTrue(reviewerTools.contains("mcp__filesystem__read_file"));
            assertFalse(reviewerTools.contains("mcp__filesystem__write_file"));
            String result = registry.executeToolOutput("mcp__filesystem__write_file", "{}",
                    ToolAccessContext.role("REVIEWER")).text();
            assertTrue(result.contains("角色权限拒绝"));
        });
    }

    @Test
    void prReviewerOnlyAllowsLocalReadOnlyToolsAndBlocksWriteCommandWebAndBrowser(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(tempDir.toString());
            Files.writeString(tempDir.resolve("Sample.java"), "class Sample {}\n");

            McpToolDescriptor localRead = sampleDescriptor("filesystem", "read_file");
            McpToolDescriptor resource = sampleDescriptor("reports", "read_resource");
            McpToolDescriptor resourceList = sampleDescriptor("reports", "list_resources");
            McpToolDescriptor webMcp = sampleDescriptor("step_search", "web_search");
            McpToolDescriptor writeMcp = sampleDescriptor("filesystem", "write_file");
            AtomicInteger readCalls = new AtomicInteger();
            for (McpToolDescriptor descriptor : List.of(localRead, resource, resourceList)) {
                registry.registerMcpTool(descriptor, args -> {
                    readCalls.incrementAndGet();
                    return "mcp-read-ok";
                });
            }
            registry.registerMcpTool(webMcp, args -> "mcp-web-ok");
            registry.registerMcpTool(writeMcp, args -> "mcp-write-ok");

            ToolAccessContext prReviewer = ToolAccessContext.role("PR_REVIEWER");
            List<String> exposed = registry.getToolDefinitions(prReviewer).stream()
                    .map(com.paicli.llm.LlmClient.Tool::name)
                    .toList();

            assertTrue(exposed.contains("read_file"));
            assertTrue(exposed.contains("list_dir"));
            assertTrue(exposed.contains("glob_files"));
            assertTrue(exposed.contains("grep_code"));
            assertTrue(exposed.contains("search_code"));
            assertTrue(exposed.contains("load_skill"));
            assertFalse(exposed.stream().anyMatch(name -> name.startsWith("mcp__")));

            assertFalse(exposed.contains("write_file"));
            assertFalse(exposed.contains("create_project"));
            assertFalse(exposed.contains("revert_turn"));
            assertFalse(exposed.contains("save_memory"));
            assertFalse(exposed.contains("execute_command"));
            assertFalse(exposed.contains("web_search"));
            assertFalse(exposed.contains("web_fetch"));
            assertFalse(exposed.contains("browser_status"));
            assertFalse(exposed.contains("browser_connect"));
            assertFalse(exposed.contains("mcp__step_search__web_search"));
            assertFalse(exposed.contains("mcp__filesystem__write_file"));

            assertTrue(registry.executeToolOutput("read_file", "{\"path\":\"Sample.java\"}", prReviewer)
                    .text().contains("class Sample"));
            assertTrue(registry.executeToolOutput("write_file", "{\"path\":\"x.txt\",\"content\":\"1\"}", prReviewer)
                    .text().contains("角色权限拒绝"));
            assertTrue(registry.executeToolOutput("execute_command", "{\"command\":\"mvn test\"}", prReviewer)
                    .text().contains("角色权限拒绝"));
            assertTrue(registry.executeToolOutput("web_search", "{\"query\":\"java\"}", prReviewer)
                    .text().contains("角色权限拒绝"));
            assertTrue(registry.executeToolOutput("mcp__step_search__web_search", "{}", prReviewer)
                    .text().contains("角色权限拒绝"));
            for (String name : List.of("mcp__filesystem__read_file", "mcp__reports__read_resource",
                    "mcp__reports__list_resources", "mcp__unregistered__read_file")) {
                assertTrue(registry.executeToolOutput(name, "{}", prReviewer).text().contains("角色权限拒绝"));
            }
            assertEquals(0, readCalls.get());
            assertEquals("mcp-read-ok", registry.executeToolOutput("mcp__filesystem__read_file", "{}",
                    ToolAccessContext.role("REVIEWER")).text());
            assertEquals(1, readCalls.get());
            assertFalse(Files.exists(tempDir.resolve("x.txt")));
        });
    }

    @Test
    void prReviewerUsesScopedLocalToolsThroughCliRegistryAndBatch(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            Path project = Files.createDirectory(tempDir.resolve("project"));
            Path nested = Files.createDirectory(project.resolve("src"));
            Path backup = Files.createDirectory(nested.resolve("BackUps"));
            Path indexDir = tempDir.resolve("no-rag-index");
            Files.writeString(nested.resolve("Sample.java"), "class Sample { String marker = \"matchToken allowed\"; }");
            Files.writeString(nested.resolve(".ENVsecret"), "matchToken synthetic-hidden");
            Files.writeString(backup.resolve("Saved.java"), "matchToken synthetic-hidden");
            Files.writeString(tempDir.resolve("Outside.java"), "matchToken synthetic-hidden");
            ToolRegistry registry = new HitlToolRegistry(new TerminalHitlHandler(false));
            registry.setProjectPath(project.toString());
            AtomicInteger mcpCalls = new AtomicInteger();
            registry.registerMcpTool(sampleDescriptor("reports", "read_resource"), args -> {
                mcpCalls.incrementAndGet();
                return "synthetic-hidden";
            });
            ToolAccessContext reviewer = ToolAccessContext.role("PR_REVIEWER");
            assertFalse(registry.getToolDefinitions(reviewer).stream().anyMatch(tool -> tool.name().startsWith("mcp__")));
            String previous = System.getProperty("paicli.rag.dir");
            System.setProperty("paicli.rag.dir", indexDir.toString());
            try {
                var results = registry.executeTools(List.of(
                        new ToolRegistry.ToolInvocation("read", "read_file", "{\"path\":\"src/Sample.java\"}"),
                        new ToolRegistry.ToolInvocation("list", "list_dir", "{\"path\":\"src\"}"),
                        new ToolRegistry.ToolInvocation("glob", "glob_files", "{\"pattern\":\"**/*\"}"),
                        new ToolRegistry.ToolInvocation("grep", "grep_code", "{\"pattern\":\"matchToken\",\"glob\":\"**/*\"}"),
                        new ToolRegistry.ToolInvocation("search", "search_code", "{\"query\":\"locate matchToken\"}"),
                        new ToolRegistry.ToolInvocation("remote", "mcp__reports__read_resource", "{}")
                ), reviewer);
                assertEquals(6, results.size());
                assertTrue(results.get(0).result().contains("matchToken allowed"));
                for (int i = 1; i <= 4; i++) {
                    assertTrue(results.get(i).result().contains("Sample.java"));
                }
                for (var result : results) {
                    assertFalse(result.result().contains("synthetic-hidden"));
                    assertFalse(result.result().contains(".ENVsecret"));
                    assertFalse(result.result().contains("BackUps"));
                    assertFalse(result.result().contains("Saved.java"));
                    assertFalse(result.result().contains("Outside.java"));
                }
                assertTrue(results.get(5).result().contains("角色权限拒绝"));
                assertEquals(0, mcpCalls.get());
                assertFalse(Files.exists(indexDir));
            } finally {
                restoreSystemProperty("paicli.rag.dir", previous);
            }

            for (String tool : List.of("read_file", "list_dir", "glob_files", "grep_code")) {
                String denied = registry.executeToolOutput(tool,
                        "{\"path\":\"src/.ENVsecret\",\"pattern\":\"matchToken\"}", reviewer).text();
                assertTrue(denied.contains("策略拒绝"));
                assertFalse(denied.contains(".ENVsecret"));
            }
            String traversal = registry.executeToolOutput("read_file", "{\"path\":\"../Outside.java\"}", reviewer).text();
            assertTrue(traversal.contains("策略拒绝"));
            assertFalse(traversal.contains("Outside.java"));
            String invalid = registry.executeToolOutput("grep_code",
                    "{\"pattern\":\"[.ENVsecret\",\"regex\":true}", reviewer).text();
            assertFalse(invalid.contains(".ENVsecret"));
            assertTrue(registry.executeTool("read_file", "{\"path\":\"src/.ENVsecret\"}").contains("synthetic-hidden"));
        });
    }

    @Test
    void prReviewerRejectsAliasesToDeniedAndOutsideTargets(@TempDir Path tempDir) throws Exception {
        withAuditDir(tempDir, () -> {
            Path project = Files.createDirectory(tempDir.resolve("project"));
            Path backup = Files.createDirectory(project.resolve("backups"));
            Path hidden = Files.writeString(backup.resolve("Hidden.java"), "searchMarker synthetic-hidden");
            Path outside = Files.writeString(tempDir.resolve("Outside.java"), "searchMarker synthetic-hidden");
            try {
                Files.createSymbolicLink(project.resolve("SafeAlias.java"), hidden);
                Files.createSymbolicLink(project.resolve("OutsideAlias.java"), outside);
                Files.createSymbolicLink(project.resolve("SafeFolder"), backup);
            } catch (IOException | UnsupportedOperationException | SecurityException e) {
                assumeTrue(false, "当前环境无法创建测试用符号链接");
            }
            ToolRegistry registry = new ToolRegistry();
            registry.setProjectPath(project.toString());
            ToolAccessContext reviewer = ToolAccessContext.role("PR_REVIEWER");
            for (String alias : List.of("SafeAlias.java", "OutsideAlias.java", "SafeFolder/Hidden.java")) {
                String output = registry.executeToolOutput("read_file",
                        MAPPER.createObjectNode().put("path", alias).toString(), reviewer).text();
                assertTrue(output.contains("策略拒绝"));
                assertFalse(output.contains(alias));
            }
            var results = registry.executeTools(List.of(
                    new ToolRegistry.ToolInvocation("list", "list_dir", "{\"path\":\".\"}"),
                    new ToolRegistry.ToolInvocation("glob", "glob_files", "{\"pattern\":\"**/*\"}"),
                    new ToolRegistry.ToolInvocation("grep", "grep_code", "{\"pattern\":\"searchMarker\"}"),
                    new ToolRegistry.ToolInvocation("search", "search_code", "{\"query\":\"searchMarker\"}")
            ), reviewer);
            for (var result : results) {
                assertFalse(result.result().contains("Alias"));
                assertFalse(result.result().contains("SafeFolder"));
                assertFalse(result.result().contains("synthetic-hidden"));
            }
        });
    }

    @Test
    void saveMemoryToolUsesInjectedMemorySaver() {
        ToolRegistry registry = new ToolRegistry();
        List<String> saved = new ArrayList<>();
        registry.setMemorySaver(saved::add);

        String result = registry.executeTool("save_memory", "{\"fact\":\"访问 yuque.com 时复用登录态\"}");

        assertEquals(List.of("访问 yuque.com 时复用登录态"), saved);
        assertTrue(result.contains("已保存到长期记忆"));
    }

    @Test
    void saveMemoryToolPassesScopeToScopedSaver() {
        ToolRegistry registry = new ToolRegistry();
        List<String> saved = new ArrayList<>();
        registry.setScopedMemorySaver((fact, scope) -> saved.add(scope + ":" + fact));

        String result = registry.executeTool("save_memory", "{\"fact\":\"默认用中文回答\",\"scope\":\"global\"}");

        assertEquals(List.of("global:默认用中文回答"), saved);
        assertTrue(result.contains("长期记忆(global)"));
    }

    @Test
    void shouldKeepExactRawFormatForSmallFileWithoutOffsetOrLimit(@TempDir Path tempDir) throws Exception {
        String raw = "class Small {\n  String note = \"保持原样\";\n}\n";
        Files.writeString(tempDir.resolve("Small.java"), raw);
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("read_file", "{\"path\":\"Small.java\"}");

        assertEquals("文件内容:\n" + raw, result);
        assertFalse(result.contains("已按默认上限截断"));
    }

    @Test
    void shouldTruncateUnrangedFileExceeding400LinesWithContinueHint(@TempDir Path tempDir) throws Exception {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 450; i++) {
            sb.append("line-content-").append(i).append('\n');
        }
        Files.writeString(tempDir.resolve("ManyLines.txt"), sb.toString());
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("read_file", "{\"path\":\"ManyLines.txt\"}");

        assertTrue(result.contains("lines 1-400"), result);
        assertTrue(result.contains("已按默认上限截断"), result);
        assertTrue(result.contains("offset=401"), result);
        assertTrue(result.contains("line-content-400"));
        assertFalse(result.contains("line-content-401"));
    }

    @Test
    void shouldSafelyTruncateOverlongSingleLineAtSurrogateBoundary(@TempDir Path tempDir) throws Exception {
        // 32,767 个 'a' + 代理对 emoji（占索引 32767..32768，正好跨 32,768 边界）+ 600 个 'b'
        String rocket = "\uD83D\uDE80";
        String overlongLine = "a".repeat(32_767) + rocket + "b".repeat(600);
        Files.writeString(tempDir.resolve("SingleLongLine.txt"), overlongLine);
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("read_file", "{\"path\":\"SingleLongLine.txt\"}");

        assertTrue(result.contains("已按默认上限截断"));
        assertTrue(result.contains("当前行已截断"));
        assertTrue(result.contains("offset=2"));
        assertNoUnpairedSurrogates(result);
    }

    @Test
    void shouldTruncateRangedReadWhenCumulativeCharsExceed65536(@TempDir Path tempDir) throws Exception {
        StringBuilder sb = new StringBuilder();
        String payload = "x".repeat(1_000);
        for (int i = 1; i <= 100; i++) {
            sb.append("L").append(i).append(':').append(payload).append('\n');
        }
        Files.writeString(tempDir.resolve("HugeRange.txt"), sb.toString());
        ToolRegistry registry = new ToolRegistry();
        registry.setProjectPath(tempDir.toString());

        String result = registry.executeTool("read_file",
                "{\"path\":\"HugeRange.txt\",\"offset\":1,\"limit\":100}");

        assertTrue(result.contains("已按单次字符上限截断"), result);
        assertTrue(result.contains("65536"), result);
        assertTrue(result.contains("offset="), result);
        assertFalse(result.contains("L100:"), "超出 65,536 字符后的尾部行不应被包含");
        assertNoUnpairedSurrogates(result);
    }

    private static void assertNoUnpairedSurrogates(String text) {
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                assertTrue(i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1)),
                        "发现孤立高代理字符于索引 " + i);
                i++;
            } else {
                assertFalse(Character.isLowSurrogate(ch), "发现孤立低代理字符于索引 " + i);
            }
        }
    }

    private static void restoreSystemProperty(String key, String previous) {
        if (previous == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, previous);
        }
    }

    private static McpToolDescriptor sampleDescriptor(String server, String name) throws Exception {
        return new McpToolDescriptor(
                server,
                name,
                McpToolDescriptor.namespaced(server, name),
                "sample " + name,
                MAPPER.readTree("{\"type\":\"object\",\"properties\":{}}")
        );
    }

    private static void withAuditDir(Path tempDir, ThrowingRunnable body) throws Exception {
        String previous = System.getProperty("paicli.audit.dir");
        System.setProperty("paicli.audit.dir", tempDir.resolve("audit").toString());
        try {
            body.run();
        } finally {
            restoreSystemProperty("paicli.audit.dir", previous);
        }
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
