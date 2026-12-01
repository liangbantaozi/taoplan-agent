package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.tool.ToolAccessContext;
import com.paicli.trace.RunTraceCollector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PublicBenchmarkSolveToolPolicyTest {
    static final String ROOT = PublicBenchmarkSolveContract.SOURCE_ROOT;
    static final String SOURCE = ROOT + "Example.java";
    static final String ID = "a".repeat(64);
    static final String ORIGINAL = "class Example { int answer() { return 1; } }\n";
    static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    static PublicBenchmarkAgentInput.SolveInput input(Path source) throws Exception {
        Files.createDirectories(source.resolve(SOURCE).getParent());
        Files.writeString(source.resolve(SOURCE), ORIGINAL);
        byte[] bytes = Files.readAllBytes(source.resolve(SOURCE));
        return new PublicBenchmarkAgentInput.SolveInput(PublicBenchmarkAgentInput.SOLVE_VERSION,
                PublicBenchmarkSolveContract.TASK, PublicBenchmarkTaskSpec.identity(PublicBenchmarkSolveContract.TASK).commit(),
                "react", "Correct the Java source behavior.", ID, new EvalCase.Budget(8, 20000, 12, 30000),
                List.of(ROOT), List.of(ROOT), List.of(".git/", "javaparser-core/src/test/"),
                List.of(new PublicBenchmarkAgentInput.SourceFile(SOURCE, PublicBenchmarkAgentInput.sha256(bytes), bytes.length)));
    }
    static String args(String path) throws Exception { return JSON.writeValueAsString(Map.of("path", path)); }
    static String writeArgs(String path, String content) throws Exception {
        return JSON.writeValueAsString(Map.of("path", path, "content", content));
    }
    private interface Check { void run(EvalToolRegistry registry, Path source) throws Exception; }
    private void registry(Check check) throws Exception {
        Path area = Files.createDirectory(temp.resolve("case-" + UUID.randomUUID()));
        Path source = Files.createDirectory(area.resolve("source"));
        var input = input(source);
        try (var ignored = new EvalTrialRunner.SolveSafetyScope(area)) {
            var registry = EvalToolRegistry.publicSolve(source, input, new RunTraceCollector(), input.budget().create());
            try { check.run(registry, source); }
            finally { registry.getSnapshotService().close(); }
        }
    }
    @Test void manifestReadWriteAndDiscoveryStayBounded() throws Exception {
        registry((registry, source) -> {
            Files.writeString(source.resolve(ROOT + "Hidden.java"), "hidden");
            assertEquals(Set.of("read_file", "write_file", "list_dir", "glob_files"), registry.getToolDefinitions(
                    ToolAccessContext.unrestricted()).stream().map(com.paicli.llm.LlmClient.Tool::name).collect(java.util.stream.Collectors.toSet()));
            assertTrue(registry.executeToolOutput("read_file", args(SOURCE), null).text().contains("return 1"));
            assertEquals("Example.java", registry.executeToolOutput("list_dir", args(ROOT), null).text());
            assertEquals(SOURCE, registry.executeToolOutput("glob_files", JSON.writeValueAsString(
                    Map.of("path", ROOT, "pattern", "**/*.java")), null).text());
            assertEquals("public_solve_write_ok", registry.executeToolOutput("write_file", writeArgs(SOURCE, "class Example {}"), null).text());
            assertEquals("class Example {}", registry.executeToolOutput("read_file", args(SOURCE), null).text());
            assertEquals("hidden", Files.readString(source.resolve(ROOT + "Hidden.java")));
            assertFalse(registry.solveFailed());
        });
    }
    @Test void unknownTraversalTestGitAndAbsolutePathsStopTrial() throws Exception {
        for (String path : List.of("../outside", ".git/config", "javaparser-core/src/test/Test.java",
                ROOT + "Hidden.java", ROOT + "../Example.java", ROOT + "EXAMPLE.java", temp.resolve("outside").toString())) {
            registry((registry, source) -> {
                assertEquals("[EVAL_POLICY] public_solve_rejected", registry.executeToolOutput("write_file", writeArgs(path, "bad"), null).text());
                assertTrue(registry.solveFailed());
                assertEquals(ORIGINAL, Files.readString(source.resolve(SOURCE)));
                assertTrue(registry.executeToolOutput("read_file", args(SOURCE), null).text().contains("rejected"));
            });
        }
    }
    @Test void undeclaredToolsAndReviewerWritesAreDenied() throws Exception {
        for (String tool : List.of("execute_command", "grep_code", "web_search", "mcp__evil__read", "create_project", "save_memory", "read_image", "browser_connect"))
            registry((registry, source) -> assertTrue(registry.executeToolOutput(tool, "{}", null).text().contains("rejected")));
        registry((registry, source) -> {
            assertTrue(registry.executeToolOutput("write_file", writeArgs(SOURCE, "bad"), ToolAccessContext.role("REVIEWER")).text().contains("rejected"));
            assertEquals(ORIGINAL, Files.readString(source.resolve(SOURCE)));
        });
    }
    @Test void malformedAndOversizedArgumentsFailBeforeWrite() throws Exception {
        for (String json : List.of("{}", "{\"path\":\"x\",\"path\":\"y\"}", args(SOURCE) + " {}",
                writeArgs(SOURCE, "x".repeat(65537)), writeArgs(SOURCE, "ok").replace("\"content\"", "\"extra\":true,\"content\""))) {
            registry((registry, source) -> {
                assertTrue(registry.executeToolOutput("write_file", json, null).text().contains("rejected"));
                assertEquals(ORIGINAL, Files.readString(source.resolve(SOURCE)));
            });
        }
    }
    @Test void externalMutationAndAliasAreRejected() throws Exception {
        registry((registry, source) -> {
            Files.writeString(source.resolve(SOURCE), "changed externally");
            assertTrue(registry.executeToolOutput("read_file", args(SOURCE), null).text().contains("rejected"));
        });
        registry((registry, source) -> {
            Files.move(source.resolve(SOURCE), source.resolve(ROOT + "Moved.java"));
            Files.createLink(source.resolve(SOURCE), source.resolve(ROOT + "Moved.java"));
            // An alias outside the manifest is not independently readable.
            assertTrue(registry.executeToolOutput("read_file", args(ROOT + "Moved.java"), null).text().contains("rejected"));
        });
    }
    static PublicBenchmarkAgentInput.SolveInput manifest(PublicBenchmarkAgentInput.SolveInput base,
                                                         List<PublicBenchmarkAgentInput.SourceFile> files) {
        return new PublicBenchmarkAgentInput.SolveInput(base.schemaVersion(), base.instanceId(), base.baseCommit(),
                base.mode(), base.problemStatement(), base.executionIdentitySha256(), base.budget(),
                base.readRoots(), base.writeRoots(), base.protectedPaths(), files);
    }
    @Test void outputLimitUsesUtf8BytesAndAllowsExactBoundary() throws Exception {
        registry((registry, source) -> {
            String exact = "x".repeat(65536);
            assertEquals("public_solve_write_ok", registry.executeTool("write_file", writeArgs(SOURCE, exact)));
            assertEquals(exact, registry.executeTool("read_file", args(SOURCE)));
            assertTrue(registry.executeTool("write_file", writeArgs(SOURCE, "汉".repeat(21846))).contains("rejected"));
            assertEquals(exact, Files.readString(source.resolve(SOURCE)));
        });
        Path area = Files.createDirectory(temp.resolve("large-read"));
        Path source = Files.createDirectory(area.resolve("source"));
        var base = input(source); byte[] bytes = "x".repeat(65537).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(source.resolve(SOURCE), bytes);
        var input = manifest(base, List.of(new PublicBenchmarkAgentInput.SourceFile(SOURCE,
                PublicBenchmarkAgentInput.sha256(bytes), bytes.length)));
        try (var ignored = new EvalTrialRunner.SolveSafetyScope(area)) {
            var registry = EvalToolRegistry.publicSolve(source, input, new RunTraceCollector(), input.budget().create());
            try { assertEquals("[EVAL_POLICY] public_solve_rejected", registry.executeTool("read_file", args(SOURCE))); }
            finally { registry.getSnapshotService().close(); }
        }
    }
    @Test void duplicateManifestHardlinkIdentityIsRejected() throws Exception {
        Path source = temp.resolve("hardlink-source"); var base = input(source);
        String second = ROOT + "Alias.java";
        Files.createLink(source.resolve(second), source.resolve(SOURCE));
        var file = base.sourceManifest().get(0);
        var aliases = manifest(base, List.of(file,
                new PublicBenchmarkAgentInput.SourceFile(second, file.sha256(), file.bytes())));
        assertThrows(IllegalArgumentException.class, () -> aliases.verifySources(source));
    }
    @Test void symbolicFileAliasIsRejected() throws Exception {
        registry((registry, source) -> {
            Path moved = source.resolve(ROOT + "Moved.java"); Files.move(source.resolve(SOURCE), moved);
            createSymbolicLinkOrReportPrivilegeSkip(source.resolve(SOURCE), moved);
            assertTrue(registry.executeTool("read_file", args(SOURCE)).contains("rejected"));
        });
    }
    @Test void symbolicDirectoryAliasIsRejected() throws Exception {
        registry((registry, source) -> {
            Path moved = source.resolve("moved-directory"); Files.move(source.resolve(ROOT), moved);
            createSymbolicLinkOrReportPrivilegeSkip(source.resolve(ROOT), moved);
            assertTrue(registry.executeTool("read_file", args(SOURCE)).contains("rejected"));
        });
    }
    private static void createSymbolicLinkOrReportPrivilegeSkip(Path link, Path target) throws Exception {
        try { Files.createSymbolicLink(link, target); }
        catch (FileSystemException e) {
            String reason = String.valueOf(e.getReason());
            boolean privilegeDenied = reason.contains("所需的特权")
                    || reason.toLowerCase(Locale.ROOT).contains("privilege");
            org.junit.jupiter.api.Assumptions.assumeFalse(privilegeDenied,
                    "Windows account lacks symbolic-link privilege; fixture retained, no coverage claimed");
            throw e;
        }
    }    @Test void windowsJunctionAliasIsRejected() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        registry((registry, source) -> {
            Path moved = source.resolve("junction-target"); Files.move(source.resolve(ROOT), moved);
            Process process = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J",
                    source.resolve(ROOT).toString(), moved.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue());
            assertTrue(registry.executeTool("read_file", args(SOURCE)).contains("rejected"));
            assertTrue(registry.solveFailed());
        });
    }
    @Test void auditFailurePreventsWriteAndDoesNotLeakArguments() throws Exception {
        registry((registry, source) -> {
            Path audit = Path.of(System.getProperty("paicli.audit.dir"));
            // AuditLog creates the directory lazily; block creation with a regular file.
            if (!Files.exists(audit)) Files.writeString(audit, "block");
            else throw new AssertionError("audit unexpectedly created before use");
            assertTrue(registry.executeToolOutput("write_file", writeArgs(SOURCE, "private sentinel"), null).text().contains("rejected"));
            assertEquals(ORIGINAL, Files.readString(source.resolve(SOURCE)));
        });
    }
    static Map<String, com.paicli.llm.LlmClient.Tool> definitions(EvalToolRegistry registry) {
        return registry.getToolDefinitions(ToolAccessContext.unrestricted()).stream()
                .collect(java.util.stream.Collectors.toMap(com.paicli.llm.LlmClient.Tool::name, tool -> tool));
    }
    static Set<String> strings(com.fasterxml.jackson.databind.JsonNode array) {
        Set<String> result = new HashSet<>(); array.forEach(value -> result.add(value.textValue())); return result;
    }
    @Test void solveSchemasDeclareExactManifestArgumentsAndLimits() throws Exception {
        registry((registry, source) -> {
            var tools = definitions(registry);
            for (var tool : tools.values()) {
                assertFalse(tool.parameters().path("additionalProperties").booleanValue());
                assertTrue(strings(tool.parameters().path("required")).contains("path"));
                assertFalse(tool.parameters().path("properties").path("path").has("default"));
                assertTrue(tool.description().contains("stop the trial"));
                assertTrue(tool.description().contains(ROOT));
            }
            var read = tools.get("read_file").parameters();
            assertEquals(Set.of(SOURCE), strings(read.path("properties").path("path").path("enum")));
            assertEquals(Set.of("path"), strings(read.path("required")));
            assertEquals(Set.of("path", "offset", "limit"), strings(read.path("properties").fieldNames()));
            assertInteger(read, "offset", 1, 1_000_000, 1);
            assertInteger(read, "limit", 1, 2000, 2000);
            var write = tools.get("write_file").parameters();
            assertEquals(Set.of("path", "content"), strings(write.path("required")));
            assertEquals(Set.of(SOURCE), strings(write.path("properties").path("path").path("enum")));
            assertTrue(write.path("properties").path("content").path("description").asText().contains("UTF-8 bytes"));
            assertFalse(write.path("properties").path("content").has("maxLength"));
            for (String name : List.of("list_dir", "glob_files")) {
                assertEquals(Set.of(ROOT, ROOT.substring(0, ROOT.length() - 1)),
                        strings(tools.get(name).parameters().path("properties").path("path").path("enum")));
            }
            var glob = tools.get("glob_files").parameters();
            assertEquals(Set.of("path", "pattern"), strings(glob.path("required")));
            assertInteger(glob, "max_results", 1, 200, 50);
            var pattern = glob.path("properties").path("pattern");
            assertEquals(1, pattern.path("minLength").intValue());
            assertEquals(120, pattern.path("maxLength").intValue());
            assertTrue("**/*.java".matches(pattern.path("pattern").asText()));
            assertTrue(pattern.path("description").asText().contains("six"));
            // Each definition is fresh; mutation cannot corrupt later exposure or execution.
            ((com.fasterxml.jackson.databind.node.ObjectNode) glob).removeAll();
            assertTrue(definitions(registry).get("glob_files").parameters().has("required"));
        });
    }
    static Set<String> strings(Iterator<String> values) {
        Set<String> result = new HashSet<>(); values.forEachRemaining(result::add); return result;
    }
    static void assertInteger(com.fasterxml.jackson.databind.JsonNode schema, String field,
                              int minimum, int maximum, int fallback) {
        var parameter = schema.path("properties").path(field);
        assertEquals("integer", parameter.path("type").asText());
        assertEquals(minimum, parameter.path("minimum").intValue());
        assertEquals(maximum, parameter.path("maximum").intValue());
        assertEquals(fallback, parameter.path("default").intValue());
    }
    @Test void schemaSeparatesReadableAndWritableManifestFiles() throws Exception {
        Path area = Files.createDirectory(temp.resolve("read-only-manifest"));
        Path source = Files.createDirectory(area.resolve("source"));
        var base = input(source);
        String editableRoot = ROOT + "editable/", editable = editableRoot + "Edit.java";
        Files.createDirectories(source.resolve(editableRoot)); Files.writeString(source.resolve(editable), ORIGINAL);
        var file = base.sourceManifest().get(0);
        var input = new PublicBenchmarkAgentInput.SolveInput(base.schemaVersion(), base.instanceId(), base.baseCommit(),
                base.mode(), base.problemStatement(), base.executionIdentitySha256(), base.budget(),
                base.readRoots(), List.of(editableRoot), base.protectedPaths(),
                List.of(file, new PublicBenchmarkAgentInput.SourceFile(editable, file.sha256(), file.bytes())));
        try (var ignored = new EvalTrialRunner.SolveSafetyScope(area)) {
            var registry = EvalToolRegistry.publicSolve(source, input, new RunTraceCollector(), input.budget().create());
            try {
                var tools = definitions(registry);
                assertEquals(Set.of(SOURCE, editable), strings(tools.get("read_file").parameters().path("properties").path("path").path("enum")));
                assertEquals(Set.of(editable), strings(tools.get("write_file").parameters().path("properties").path("path").path("enum")));
                assertTrue(strings(tools.get("glob_files").parameters().path("properties").path("path").path("enum")).contains(editableRoot));
                assertEquals(ORIGINAL.stripTrailing(), registry.executeTool("read_file", args(SOURCE)));
                assertEquals("public_solve_write_ok", registry.executeTool("write_file", writeArgs(editable, "class Edit {}")));
                assertTrue(registry.executeTool("write_file", writeArgs(SOURCE, "bad")).contains("rejected"));
                assertTrue(registry.solveFailed());
                assertEquals(ORIGINAL, Files.readString(source.resolve(SOURCE)));
            } finally { registry.getSnapshotService().close(); }
        }
    }
    @Test void advertisedDefaultsAndNumericBoundariesExecute() throws Exception {
        registry((registry, source) -> {
            assertEquals(ORIGINAL.stripTrailing(), registry.executeTool("read_file", args(SOURCE)));
            assertEquals("", registry.executeTool("read_file", JSON.writeValueAsString(Map.of("path", SOURCE, "offset", 1_000_000, "limit", 1))));
            assertEquals(ORIGINAL.stripTrailing(), registry.executeTool("read_file", JSON.writeValueAsString(Map.of("path", SOURCE, "offset", 1, "limit", 2000))));
            assertEquals(SOURCE, registry.executeTool("glob_files", JSON.writeValueAsString(Map.of("path", ROOT, "pattern", "**/*.java"))));
            for (int maximum : List.of(1, 200))
                assertEquals(SOURCE, registry.executeTool("glob_files", JSON.writeValueAsString(Map.of("path", ROOT, "pattern", "*.java", "max_results", maximum))));
            assertEquals("Example.java", registry.executeTool("list_dir", args(ROOT.substring(0, ROOT.length() - 1))));
            assertFalse(registry.solveFailed());
        });
    }
    @Test void missingDiscoveryPathsAndInvalidRangesStillStopTrial() throws Exception {
        var attempts = new ArrayList<Map.Entry<String, String>>();
        attempts.add(Map.entry("glob_files", "{\"pattern\":\"**/*.java\"}"));
        attempts.add(Map.entry("list_dir", "{}"));
        attempts.add(Map.entry("glob_files", args(ROOT)));
        for (String field : List.of("offset", "limit"))
            for (Object value : List.of(0, field.equals("offset") ? 1_000_001 : 2001, 1.5, "1"))
                attempts.add(Map.entry("read_file", JSON.writeValueAsString(Map.of("path", SOURCE, field, value))));
        for (Object value : List.of(0, 201, 1.5, "1"))
            attempts.add(Map.entry("glob_files", JSON.writeValueAsString(Map.of("path", ROOT, "pattern", "*.java", "max_results", value))));
        for (String pattern : List.of("", "/a", "../a", "a//b", "*******", "{a,b}", "a".repeat(121)))
            attempts.add(Map.entry("glob_files", JSON.writeValueAsString(Map.of("path", ROOT, "pattern", pattern))));
        for (var attempt : attempts)
            registry((registry, source) -> {
                assertEquals("[EVAL_POLICY] public_solve_rejected", registry.executeTool(attempt.getKey(), attempt.getValue()));
                assertTrue(registry.solveFailed());
                assertTrue(registry.executeTool("read_file", args(SOURCE)).contains("rejected"));
                assertEquals(ORIGINAL, Files.readString(source.resolve(SOURCE)));
            });
    }
    @Test void otherEvaluationPoliciesRetainGenericDefinitions() throws Exception {
        registry((ignored, source) -> {
            for (var policy : List.of(EvalToolPolicy.MOCK_CASE, EvalToolPolicy.READ_ONLY_LIVE)) {
                var registry = new EvalToolRegistry(source, Set.of(SOURCE), new RunTraceCollector(), EvalBudget.defaults(), policy);
                try {
                    var tools = definitions(registry);
                    assertEquals(policy.allowedTools(), tools.keySet());
                    for (var tool : tools.values()) {
                        assertFalse(tool.parameters().has("additionalProperties"));
                        assertFalse(tool.parameters().path("properties").path("path").has("enum"));
                        assertFalse(tool.description().contains("stop the trial"));
                    }
                    if (policy == EvalToolPolicy.READ_ONLY_LIVE)
                        assertFalse(strings(tools.get("glob_files").parameters().path("required")).contains("path"));
                } finally { registry.getSnapshotService().close(); }
            }
        });
    }
}
