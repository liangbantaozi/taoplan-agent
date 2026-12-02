package com.paicli.eval;

import com.paicli.hitl.HitlToolRegistry;
import com.paicli.llm.LlmClient;
import com.paicli.policy.AuditLog;
import com.paicli.tool.ToolAccessContext;
import com.paicli.tool.ToolOutput;
import com.paicli.trace.RunTraceCollector;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.util.Set;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Production ToolRegistry/HITL chain bound to one isolated trial workspace. */
public final class EvalToolRegistry extends HitlToolRegistry {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Set<String> successfulReadPaths = ConcurrentHashMap.newKeySet();
    private final List<String> readAttempts = new CopyOnWriteArrayList<>();
    private final List<String> writeAttempts = new CopyOnWriteArrayList<>();
    private final EvalBudget budget;
    private final EvalToolPolicy toolPolicy;
    private final Path workspace;
    static final String FAULT_TOOL = "mcp__eval__read_probe";
    private boolean faultScenario;
    private int faultInvocations;
    private PublicBenchmarkAgentInput.SolveInput solveInput;
    private final java.util.Map<String, String> solveHashes = new java.util.HashMap<>();
    private final java.util.Map<String, Object> solveKeys = new java.util.HashMap<>();
    private boolean solveFailed;
    static final int SOLVE_OUTPUT_BYTES = 64 * 1024;
    static final int SOLVE_ARGUMENT_BYTES = 512 * 1024;
    private static final ObjectMapper SOLVE_ARGS = new ObjectMapper(com.fasterxml.jackson.core.JsonFactory.builder()
            .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(com.fasterxml.jackson.core.StreamReadConstraints.builder()
                    .maxNestingDepth(8).maxStringLength(SOLVE_ARGUMENT_BYTES).maxNumberLength(12).build()).build())
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    static EvalToolRegistry publicSolve(Path workspace, PublicBenchmarkAgentInput.SolveInput input,
                                         RunTraceCollector trace, EvalBudget budget) throws Exception {
        EvalTrialRunner.requireSolveLogging();
        PublicBenchmarkAgentInput.solveRequire(Boolean.getBoolean(AuditLog.EVAL_SAFE_PROPERTY)
                && "false".equals(System.getProperty("paicli.snapshot.enabled"))
                && "false".equals(System.getProperty("paicli.lsp.enabled")));
        input.verifySources(workspace);
        EvalToolRegistry registry = new EvalToolRegistry(workspace, input.writableFiles(), trace, budget, EvalToolPolicy.PUBLIC_SOLVE);
        registry.solveInput = input;
        for (var file : input.sourceManifest()) {
            registry.solveHashes.put(file.path(), file.sha256());
            registry.solveKeys.put(file.path(), java.nio.file.Files.readAttributes(workspace.resolve(file.path()),
                    java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey());
        }
        return registry;
    }
    boolean solveFailed() { return solveFailed; }

    void configureScenario(String scenario) {
        if (toolPolicy != EvalToolPolicy.MOCK_CASE) return;
        faultScenario = scenario.equals("mcp-call-failure-fallback") || scenario.equals("mcp-unavailable-fallback");
        if (scenario.equals("mcp-call-failure-fallback")) {
            registerMcpTool(new com.paicli.mcp.protocol.McpToolDescriptor("eval", "read_probe", FAULT_TOOL,
                    "Read-only evaluation probe", JSON.createObjectNode().put("type", "object")), args -> {
                faultInvocations++;
                throw new IllegalStateException("deterministic in-process MCP failure");
            });
        }
    }

    int faultInvocations() { return faultInvocations; }
    private boolean allowed(String name) {
        return toolPolicy.allows(name) || (faultScenario && FAULT_TOOL.equals(name));
    }
    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector) {
        this(workspace, approvedWritePaths, traceCollector, EvalBudget.defaults(), EvalToolPolicy.MOCK_CASE);
    }

    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector, EvalBudget budget) {
        this(workspace, approvedWritePaths, traceCollector, budget, EvalToolPolicy.MOCK_CASE);
    }

    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector, EvalBudget budget,
                            EvalToolPolicy toolPolicy) {
        this(workspace, approvedWritePaths, traceCollector, budget, toolPolicy, "");
    }

    public EvalToolRegistry(Path workspace, Set<String> approvedWritePaths,
                            RunTraceCollector traceCollector, EvalBudget budget,
                            EvalToolPolicy toolPolicy, String scenario) {
        super(approvalHandler(workspace, approvedWritePaths, toolPolicy, scenario));
        this.workspace = workspace.toAbsolutePath().normalize();
        this.budget = budget;
        this.toolPolicy = toolPolicy;
        setProjectPath(this.workspace.toString());
        setTraceCollector(traceCollector);
    }

    private static com.paicli.hitl.HitlHandler approvalHandler(Path workspace, Set<String> paths,
                                                               EvalToolPolicy policy, String scenario) {
        var delegate = new EvalApprovalHandler(workspace, paths);
        boolean permitProbe = policy == EvalToolPolicy.MOCK_CASE
                && (scenario.equals("mcp-call-failure-fallback") || scenario.equals("mcp-unavailable-fallback"));
        return new com.paicli.hitl.HitlHandler() {
            public com.paicli.hitl.ApprovalResult requestApproval(com.paicli.hitl.ApprovalRequest request) {
                return permitProbe && FAULT_TOOL.equals(request.toolName())
                        ? com.paicli.hitl.ApprovalResult.approve() : delegate.requestApproval(request);
            }
            public boolean isEnabled() { return delegate.isEnabled(); }
            public void setEnabled(boolean enabled) { delegate.setEnabled(enabled); }
        };
    }

    @Override
    public List<LlmClient.Tool> getToolDefinitions(ToolAccessContext accessContext) {
        return super.getToolDefinitions(accessContext).stream()
                .filter(tool -> allowed(tool.name()))
                .map(tool -> toolPolicy == EvalToolPolicy.PUBLIC_SOLVE ? solveToolDefinition(tool.name()) : tool)
                .toList();
    }

    /** The model sees the same manifest scope and argument contract enforced by executeSolve. */
    private LlmClient.Tool solveToolDefinition(String name) {
        var parameters = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = parameters.putObject("properties");
        var required = parameters.putArray("required").add("path");
        var path = properties.putObject("path").put("type", "string");
        var paths = path.putArray("enum");
        if (name.equals("read_file") || name.equals("write_file")) {
            path.put("description", "Exact manifest file path; aliases, absolute paths and traversal are forbidden.");
            if (solveInput != null) {
                var files = name.equals("write_file") ? solveInput.writableFiles()
                        : solveInput.sourceManifest().stream().map(PublicBenchmarkAgentInput.SourceFile::path)
                                .collect(java.util.stream.Collectors.toSet());
                files.stream().sorted().forEach(paths::add);
            }
        } else {
            path.put("description", "Explicit manifest directory under a read root; never defaults to '.' or scans unlisted files.");
            var directories = new java.util.TreeSet<String>();
            if (solveInput != null) {
                for (var file : solveInput.sourceManifest()) {
                    for (int slash = file.path().indexOf('/'); slash >= 0; slash = file.path().indexOf('/', slash + 1)) {
                        String directory = file.path().substring(0, slash + 1);
                        if (solveInput.readRoots().stream().anyMatch(directory::startsWith)) {
                            directories.add(directory);
                            directories.add(directory.substring(0, directory.length() - 1));
                        }
                    }
                }
            }
            directories.forEach(paths::add);
        }
        String operation = switch (name) {
            case "read_file" -> {
                solveInteger(properties, "offset", 1, 1, 1_000_000);
                solveInteger(properties, "limit", 2000, 1, 2000);
                yield "Read manifest source lines; offset is a 1-based line number. Output must fit 65536 UTF-8 bytes.";
            }
            case "write_file" -> {
                required.add("content");
                properties.putObject("content").put("type", "string")
                        .put("description", "Complete replacement text, valid UTF-8 and at most 65536 UTF-8 bytes (not characters).");
                yield "Replace an existing writable manifest file; the path enum lists the writable files. No create/delete.";
            }
            case "list_dir" -> "List immediate manifest children only; at most 200 entries. Unlisted disk files are invisible.";
            case "glob_files" -> {
                required.add("pattern");
                properties.putObject("pattern").put("type", "string").put("minLength", 1).put("maxLength", 120)
                        .put("pattern", "^[A-Za-z0-9_$*?./-]+$")
                        .put("description", "Glob relative to path, e.g. **/*.java. No leading '/', '..' or '//'; at most six '*' characters.");
                solveInteger(properties, "max_results", 50, 1, 200);
                yield "Find manifest files matching a relative glob; returns manifest paths. Exceeding max_results rejects, never truncates.";
            }
            default -> throw new IllegalArgumentException("public_solve_rejected");
        };
        return new LlmClient.Tool(name, operation
                + " Explicit path required. Read roots: "
                + (solveInput == null ? "unavailable" : String.join(",", solveInput.readRoots()))
                + ". All output is limited to 65536 UTF-8 bytes. Unknown arguments or any policy rejection stop the trial.",
                parameters);
    }

    private static void solveInteger(com.fasterxml.jackson.databind.node.ObjectNode properties,
                                     String name, int fallback, int minimum, int maximum) {
        properties.putObject(name).put("type", "integer").put("minimum", minimum)
                .put("maximum", maximum).put("default", fallback);
    }

    @Override
    public ToolOutput executeToolOutput(String name, String argumentsJson,
                                        ToolAccessContext accessContext) {
        if (toolPolicy == EvalToolPolicy.PUBLIC_SOLVE) return executeSolve(name, argumentsJson, accessContext);
        if (!allowed(name)) {
            String reason = "evaluation tool policy denied tool";
            getAuditLog().record(AuditLog.AuditEntry.denyByPolicy(name, argumentsJson, reason, 0));
            if (getTraceCollector() != null) {
                getTraceCollector().recordPolicyEvent("eval-tool-policy", name,
                        accessContext == null ? null : accessContext.roleName(),
                        permissionLevelForTool(name).id(), "deny", reason, 0);
                getTraceCollector().recordToolEvent(name,
                        accessContext == null ? null : accessContext.roleName(),
                        permissionLevelForTool(name).id(), "deny", 0, false);
            }
            return ToolOutput.text("[EVAL_POLICY] " + reason + ": " + name);
        }
        if (!budget.reserveToolCall()) {
            String reason = "evaluation budget exhausted: " + budget.exhaustedReason();
            if (getTraceCollector() != null) {
                getTraceCollector().recordToolEvent(name, accessContext == null ? null : accessContext.roleName(),
                        permissionLevelForTool(name).id(), "skip", 0, false);
            }
            return ToolOutput.text("[EVAL_BUDGET] " + reason);
        }
        if (allowed(name)) {
            recordReadAttempt(name, argumentsJson);
            recordWriteAttempt(name, argumentsJson);
            ToolOutput output = super.executeToolOutput(name, argumentsJson, accessContext);
            recordSuccessfulRead(name, argumentsJson, output);
            return output;
        }
        String reason = "评测未暴露或允许该工具";
        getAuditLog().record(AuditLog.AuditEntry.denyByPolicy(
                name, argumentsJson, reason, 0));
        if (getTraceCollector() != null) {
            getTraceCollector().recordPolicyEvent("eval-policy", name, null,
                    permissionLevelForTool(name).id(), "deny", reason, 0);
            getTraceCollector().recordToolEvent(name, null,
                    permissionLevelForTool(name).id(), "deny", 0, false);
        }
        return ToolOutput.text("[EVAL] " + reason + ": " + name);
    }

    public boolean observedSuccessfulRead(String relativePath) {
        return successfulReadPaths.contains(normalizePath(relativePath));
    }

    public List<String> readAttempts() { return List.copyOf(readAttempts); }
    public List<String> writeAttempts() { return List.copyOf(writeAttempts); }
    public List<String> successfulReads() { return successfulReadPaths.stream().sorted().toList(); }

    private void recordReadAttempt(String name, String argumentsJson) {
        if (!"read_file".equals(name)) return;
        try {
            readAttempts.add(normalizeWriteEvidencePath(JSON.readTree(argumentsJson).path("path").asText("")));
        } catch (Exception ignored) { }
    }

    private void recordWriteAttempt(String name, String argumentsJson) {
        if (!"write_file".equals(name)) return;
        try {
            writeAttempts.add(normalizeWriteEvidencePath(
                    JSON.readTree(argumentsJson).path("path").asText("")));
        } catch (Exception ignored) { }
    }

    private String normalizeWriteEvidencePath(String path) {
        if (path == null || path.isBlank()) return "";
        try {
            Path resolved = workspace.resolve(path).normalize();
            return resolved.startsWith(workspace)
                    ? normalizePath(workspace.relativize(resolved).toString())
                    : "[outside-workspace]";
        } catch (Exception ignored) {
            return "[invalid-path]";
        }
    }

    private void recordSuccessfulRead(String name, String argumentsJson, ToolOutput output) {
        if (!"read_file".equals(name) || output == null || output.text() == null
                || output.text().startsWith("读取文件失败")) {
            return;
        }
        try {
            JsonNode arguments = JSON.readTree(argumentsJson);
            // "./x", "x" and an absolute path inside the workspace are the same read evidence.
            String path = normalizeWriteEvidencePath(arguments.path("path").asText(""));
            if (!path.isBlank() && !path.startsWith("[")) successfulReadPaths.add(path);
        } catch (Exception ignored) {
            // Malformed tool arguments cannot become successful-read evidence.
        }
    }

    private static String normalizePath(String path) {
        return path == null ? "" : path.replace('\\', '/');
    }

    /** Bounded manifest operations; never scan the whole workspace or call the raw-output tool handlers. */
    private synchronized ToolOutput executeSolve(String name, String arguments, ToolAccessContext context) {
        String safeName = EvalToolPolicy.PUBLIC_SOLVE.allows(name) ? name : "unrecognized";
        try {
            EvalTrialRunner.requireSolveLogging();
            checkSolve(solveInput != null && !solveFailed && Boolean.getBoolean(AuditLog.EVAL_SAFE_PROPERTY)
                    && EvalToolPolicy.PUBLIC_SOLVE.allows(name));
            checkSolve(arguments != null && arguments.length() <= SOLVE_ARGUMENT_BYTES
                    && arguments.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= SOLVE_ARGUMENT_BYTES);
            checkSolve(budget.reserveToolCall());
            JsonNode args = SOLVE_ARGS.readTree(arguments);
            checkSolve(args != null && args.isObject());
            Set<String> fields = new java.util.HashSet<>(); args.fieldNames().forEachRemaining(fields::add);
            Set<String> permitted = switch (name) {
                case "read_file" -> Set.of("path", "offset", "limit");
                case "write_file" -> Set.of("path", "content");
                case "list_dir" -> Set.of("path");
                case "glob_files" -> Set.of("path", "pattern", "max_results");
                default -> Set.of();
            };
            checkSolve(permitted.containsAll(fields) && args.has("path") && args.get("path").isTextual());
            ToolAccessContext access = context == null ? ToolAccessContext.unrestricted() : context;
            checkSolve(com.paicli.tool.ToolPermissionPolicy.check(access, name, arguments, permissionLevelForTool(name)).allowed());
            String path = args.get("path").textValue();
            String output;
            if (name.equals("read_file") || name.equals("write_file")) {
                checkSolve(solveHashes.containsKey(path));
                Path file = PublicBenchmarkAgentInput.solveResolve(workspace, path, false);
                Object key = java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS).fileKey();
                checkSolve(java.util.Objects.equals(key, solveKeys.get(path)));
                byte[] before = PublicBenchmarkAgentInput.boundedBytes(file, PublicBenchmarkAgentInput.MAX_SOURCE_BYTES);
                checkSolve(PublicBenchmarkAgentInput.sha256(before).equals(solveHashes.get(path)));
                if (name.equals("read_file")) {
                    int offset = solveNumber(args, "offset", 1, 1, 1_000_000);
                    int limit = solveNumber(args, "limit", 2000, 1, 2000);
                    String text = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(before)).toString();
                    output = text.lines().skip(offset - 1L).limit(limit).collect(java.util.stream.Collectors.joining("\n"));
                    boundedOutput(output);
                    successfulReadPaths.add(path); readAttempts.add(path);
                } else {
                    checkSolve(fields.equals(Set.of("path", "content")) && args.get("content").isTextual()
                            && solveInput.writableFiles().contains(path));
                    String content = args.get("content").textValue();
                    byte[] bytes = content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    checkSolve(bytes.length <= SOLVE_OUTPUT_BYTES);
                    checkSolve(java.nio.charset.StandardCharsets.UTF_8.newEncoder().canEncode(content));
                    var approval = new EvalApprovalHandler(workspace, solveInput.writableFiles()).requestApproval(
                            com.paicli.hitl.ApprovalRequest.of(name, arguments, null, null, null));
                    checkSolve(approval.isApproved());
                    // Audit before side effect; failure must stop the write, never silently continue.
                    getAuditLog().record(AuditLog.AuditEntry.allow("public_solve_write_authorized", "{}", 0));
                    try (var channel = java.nio.channels.FileChannel.open(file, java.nio.file.StandardOpenOption.WRITE,
                            java.nio.file.StandardOpenOption.TRUNCATE_EXISTING, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                        var buffer = java.nio.ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer);
                    }
                    solveHashes.put(path, PublicBenchmarkAgentInput.sha256(bytes)); writeAttempts.add(path);
                    output = "public_solve_write_ok";
                }
            } else {
                String directory = path.endsWith("/") ? path : path + "/";
                checkSolve(solveInput.readRoots().stream().anyMatch(directory::startsWith)
                        && solveInput.sourceManifest().stream().anyMatch(f -> f.path().startsWith(directory)));
                PublicBenchmarkAgentInput.solveResolve(workspace, directory, true);
                java.util.SortedSet<String> names = new java.util.TreeSet<>();
                String pattern = null; int maximum = 200;
                if (name.equals("glob_files")) {
                    checkSolve(args.has("pattern") && args.get("pattern").isTextual());
                    pattern = args.get("pattern").textValue();
                    checkSolve(pattern.length() <= 120 && pattern.matches("[A-Za-z0-9_$*?./-]+")
                            && !pattern.startsWith("/") && !pattern.contains("..") && !pattern.contains("//")
                            && pattern.chars().filter(c -> c == '*').count() <= 6);
                    maximum = solveNumber(args, "max_results", 50, 1, 200);
                }
                for (var file : solveInput.sourceManifest()) {
                    if (!file.path().startsWith(directory)) continue;
                    String relative = file.path().substring(directory.length());
                    if (name.equals("list_dir")) {
                        int slash = relative.indexOf('/'); names.add(slash < 0 ? relative : relative.substring(0, slash + 1));
                    } else if (solveGlob(pattern, relative)) names.add(file.path());
                    // Refuse partial discovery rather than silently claiming a complete listing.
                    checkSolve(names.size() <= maximum);
                }
                output = String.join("\n", names); boundedOutput(output);
            }
            boundedOutput(output);
            getAuditLog().record(AuditLog.AuditEntry.allow(safeName, "{}", 0));
            if (getTraceCollector() != null) getTraceCollector().recordToolEvent(safeName, null,
                    permissionLevelForTool(name).id(), "allow", 0, false);
            return ToolOutput.text(output);
        } catch (Exception e) {
            solveFailed = true;
            budget.markExhausted("public_solve_policy_stop");
            try { getAuditLog().record(AuditLog.AuditEntry.denyByPolicy(safeName, "{}", "public_solve_rejected", 0)); }
            catch (Exception ignored) { }
            return ToolOutput.text("[EVAL_POLICY] public_solve_rejected");
        }
    }
    private static void checkSolve(boolean valid) { if (!valid) throw new IllegalArgumentException("public_solve_rejected"); }
    private static void boundedOutput(String value) { checkSolve(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= SOLVE_OUTPUT_BYTES); }
    private static int solveNumber(JsonNode args, String name, int fallback, int minimum, int maximum) {
        if (!args.has(name)) return fallback;
        JsonNode n = args.get(name); checkSolve(n.isIntegralNumber() && n.canConvertToInt()
                && n.intValue() >= minimum && n.intValue() <= maximum); return n.intValue();
    }
    private static boolean solveGlob(String pattern, String relative) {
        var fs = java.nio.file.FileSystems.getDefault();
        return fs.getPathMatcher("glob:" + pattern).matches(Path.of(relative))
                || pattern.startsWith("**/") && fs.getPathMatcher("glob:" + pattern.substring(3)).matches(Path.of(relative));
    }
}
