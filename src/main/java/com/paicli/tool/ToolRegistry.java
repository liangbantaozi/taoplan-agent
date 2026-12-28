package com.paicli.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.browser.BrowserAuditMetadata;
import com.paicli.browser.BrowserCheckResult;
import com.paicli.browser.BrowserConnector;
import com.paicli.browser.BrowserGuard;
import com.paicli.context.ContextProfile;
import com.paicli.lsp.LspDiagnosticReport;
import com.paicli.lsp.LspManager;
import com.paicli.mcp.protocol.McpToolDescriptor;
import com.paicli.rag.CodeRetriever;
import com.paicli.rag.SearchResultFormatter;
import com.paicli.rag.VectorStore;
import com.paicli.policy.AuditLog;
import com.paicli.policy.CommandGuard;
import com.paicli.policy.PathGuard;
import com.paicli.policy.PolicyException;
import com.paicli.review.ReviewPathPolicy;
import com.paicli.runtime.CancellationContext;
import com.paicli.snapshot.RestoreResult;
import com.paicli.snapshot.SnapshotService;
import com.paicli.skill.Skill;
import com.paicli.skill.SkillContextBuffer;
import com.paicli.skill.SkillRegistry;
import com.paicli.trace.RunTraceCollector;
import com.paicli.web.FetchResult;
import com.paicli.web.HtmlExtractor;
import com.paicli.web.NetworkPolicy;
import com.paicli.web.SearchProvider;
import com.paicli.web.SearchProviderFactory;
import com.paicli.web.SearchResult;
import com.paicli.web.WebFetcher;

import java.io.File;
import java.io.InputStreamReader;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

/**
 * 工具注册表 - 管理所有可用工具
 */
public class ToolRegistry {
    private static final ObjectMapper mapper = new ObjectMapper();
    private static final int DEFAULT_COMMAND_TIMEOUT_SECONDS = 60;
    private static final int DEFAULT_TOOL_BATCH_TIMEOUT_SECONDS = 90;
    private static final int MAX_PARALLEL_TOOLS = 4;
    private static final int MAX_COMMAND_OUTPUT_CHARS = 8_000;
    private static final int MAX_READ_FILE_LINES = 2_000;
    private static final int DEFAULT_UNRANGED_READ_MAX_LINES = 400;
    private static final int DEFAULT_UNRANGED_READ_MAX_CHARS = 32_768;
    private static final int MAX_RANGED_READ_CHARS = 65_536;
    private static final long MAX_LINE_COUNT_SCAN_BYTES = 10L * 1024L * 1024L;
    private static final int MAX_GREP_RESULTS = 200;
    private static final int MAX_GREP_CONTEXT_LINES = 5;
    private static final int DEFAULT_GREP_MAX_CHARS = 24_000;
    private static final int MAX_GREP_MAX_CHARS = 60_000;
    private static final int DEFAULT_GREP_HEAD_LIMIT = 20;
    private static final String STEP_SEARCH_SERVER = "step_search";
    private static final String STEP_SEARCH_TOOL = "mcp__" + STEP_SEARCH_SERVER + "__web_search";
    private static final String STEP_FETCH_TOOL = "mcp__" + STEP_SEARCH_SERVER + "__web_fetch";
    private static final Set<String> SEARCH_EXCLUDED_DIRS = Set.of(
            ".git", ".paicli", "target", "node_modules", "dist", "build", "coverage", ".idea", ".gradle"
    );
    // write_file 单次写入字节数上限。LLM 想塞超大内容时通常是误生成（重复粘贴 / hallucinate 大段日志），
    // 5MB 对常规代码生成 / 文档撰写完全够用，超过即拒，避免磁盘灌满与误覆盖。
    private static final int MAX_WRITE_FILE_BYTES = 5 * 1024 * 1024;
    // 需要审计的内置工具（与 ApprovalPolicy 的 DANGEROUS_TOOLS 保持一致）；MCP 工具按前缀动态纳入审计。
    private static final Set<String> AUDIT_TOOLS = Set.of("write_file", "execute_command", "create_project", "revert_turn");
    private final Map<String, Tool> tools = new ConcurrentHashMap<>();
    private final Map<String, McpRegisteredTool> mcpTools = new ConcurrentHashMap<>();
    private final long commandTimeoutSeconds;
    private final long toolBatchTimeoutSeconds;
    private static final int DEFAULT_FETCH_MAX_CHARS = 8_000;
    private String projectPath = System.getProperty("user.dir");
    private PathGuard pathGuard = new PathGuard(projectPath);
    private final AuditLog auditLog = new AuditLog();
    private SearchProvider searchProvider;
    private WebFetcher webFetcher;
    private HtmlExtractor htmlExtractor;
    private NetworkPolicy networkPolicy;
    private ContextProfile contextProfile = ContextProfile.from(null);
    private BrowserGuard browserGuard;
    private BrowserConnector browserConnector;
    private BiConsumer<String, String> memorySaver;
    private SkillRegistry skillRegistry;
    private SkillContextBuffer skillContextBuffer;
    private java.util.function.BiConsumer<String, String[]> writeFileObserver = (p, ba) -> {};
    private LspManager lspManager = new LspManager(projectPath);
    private SnapshotService snapshotService = SnapshotService.forProject(Path.of(projectPath));
    private boolean customSnapshotService;
    private volatile String currentProvider = "";
    private volatile String currentModel = "";
    private RunTraceCollector traceCollector;

    public ToolRegistry() {
        this(DEFAULT_COMMAND_TIMEOUT_SECONDS, DEFAULT_TOOL_BATCH_TIMEOUT_SECONDS);
    }

    ToolRegistry(long commandTimeoutSeconds) {
        this(commandTimeoutSeconds, Math.max(commandTimeoutSeconds + 5, DEFAULT_TOOL_BATCH_TIMEOUT_SECONDS));
    }

    ToolRegistry(long commandTimeoutSeconds, long toolBatchTimeoutSeconds) {
        this.commandTimeoutSeconds = commandTimeoutSeconds;
        this.toolBatchTimeoutSeconds = toolBatchTimeoutSeconds;
        // 注册内置工具
        registerFileTools();
        registerShellTools();
        registerCodeTools();
        registerRagTools();
        registerWebTools();
        registerBrowserTools();
        registerMemoryTools();
        registerSkillTools();
        registerSnapshotTools();
    }

    /**
     * 设置代码检索的项目路径
     */
    public void setProjectPath(String projectPath) {
        this.projectPath = projectPath;
        this.pathGuard = new PathGuard(projectPath);
        this.lspManager.setProjectPath(projectPath);
        if (!customSnapshotService) {
            this.snapshotService.close();
            this.snapshotService = SnapshotService.forProject(Path.of(projectPath));
        }
    }

    /**
     * 获取代码检索的项目路径
     */
    public String getProjectPath() {
        return projectPath;
    }

    public void setContextProfile(ContextProfile contextProfile) {
        if (contextProfile != null) {
            this.contextProfile = contextProfile;
        }
    }

    public ContextProfile getContextProfile() {
        return contextProfile;
    }

    public void setCurrentModel(String provider, String model) {
        this.currentProvider = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        this.currentModel = model == null ? "" : model.trim().toLowerCase(Locale.ROOT);
    }

    public void setBrowserGuard(BrowserGuard browserGuard) {
        this.browserGuard = browserGuard;
    }

    protected BrowserGuard getBrowserGuard() {
        return browserGuard;
    }

    public void setBrowserConnector(BrowserConnector browserConnector) {
        this.browserConnector = browserConnector;
    }

    public void setMemorySaver(Consumer<String> memorySaver) {
        this.memorySaver = memorySaver == null ? null : (fact, scope) -> memorySaver.accept(fact);
    }

    public void setScopedMemorySaver(BiConsumer<String, String> memorySaver) {
        this.memorySaver = memorySaver;
    }

    public void setSkillRegistry(SkillRegistry skillRegistry) {
        this.skillRegistry = skillRegistry;
    }

    public SkillRegistry getSkillRegistry() {
        return skillRegistry;
    }

    public void setSkillContextBuffer(SkillContextBuffer skillContextBuffer) {
        this.skillContextBuffer = skillContextBuffer;
    }

    public SkillContextBuffer getSkillContextBuffer() {
        return skillContextBuffer;
    }

    /**
     * 注册 write_file 写入观察者：参数 (path, [before, after])，
     * before == null 表示新建文件或读不出原文。
     * 用于把 write_file 接到行内 diff 渲染等只读副作用里；
     * 观察者抛异常不影响 write_file 主路径。
     */
    public void setWriteFileObserver(java.util.function.BiConsumer<String, String[]> observer) {
        this.writeFileObserver = observer == null ? (p, ba) -> {} : observer;
    }

    public void setLspManager(LspManager lspManager) {
        this.lspManager = lspManager == null ? new LspManager(projectPath) : lspManager;
        this.lspManager.setProjectPath(projectPath);
    }

    public LspDiagnosticReport flushPendingLspDiagnostics() {
        return lspManager == null ? LspDiagnosticReport.EMPTY : lspManager.flushPendingDiagnostics();
    }

    public SnapshotService getSnapshotService() {
        return snapshotService;
    }

    public void setSnapshotService(SnapshotService snapshotService) {
        this.snapshotService = snapshotService == null ? SnapshotService.forProject(Path.of(projectPath)) : snapshotService;
        this.customSnapshotService = snapshotService != null;
    }

    public void setTraceCollector(RunTraceCollector traceCollector) {
        this.traceCollector = traceCollector;
    }

    public RunTraceCollector getTraceCollector() {
        return traceCollector;
    }

    /**
     * 注册文件操作工具
     */
    private void registerFileTools() {
        // read_file 工具
        tools.put("read_file", new Tool(
                "read_file",
                "读取文件内容（仅限项目根目录之内）；省略 offset/limit 时在安全上限内读取全文，大文件自动截断并提示使用 offset/limit 分段读取",
                createParameters(
                        new Param("path", "string", "文件路径", true),
                        new Param("offset", "integer", "起始行号，1 表示第一行；省略时在安全上限内读取全文", false),
                        new Param("limit", "integer", "最多读取多少行；省略时在安全上限内读取全文，显式指定最大 2000 行", false)
                ),
                args -> readFile(args, false)
        ));

        // write_file 工具
        tools.put("write_file", new Tool(
                "write_file",
                "写入文件内容（仅限项目根目录之内，单文件 5MB 上限）",
                createParameters(
                        new Param("path", "string", "文件路径", true),
                        new Param("content", "string", "文件内容", true)
                ),
                args -> {
                    String path = args.get("path");
                    String content = args.get("content") == null ? "" : args.get("content");
                    int contentBytes = content.getBytes(StandardCharsets.UTF_8).length;
                    if (contentBytes > MAX_WRITE_FILE_BYTES) {
                        throw new PolicyException("写入内容 " + contentBytes + " 字节超过 "
                                + (MAX_WRITE_FILE_BYTES / 1024 / 1024) + "MB 上限");
                    }
                    Path safe = pathGuard.resolveSafe(path);
                    String before = null;
                    try {
                        if (Files.exists(safe) && Files.isRegularFile(safe)) {
                            before = Files.readString(safe);
                        }
                    } catch (Exception ignored) {
                        // 二进制 / 大文件 / 编码错读不出来时，前文当 null 处理（diff 退化为长度提示）
                    }
                    try {
                        Path parent = safe.getParent();
                        if (parent != null) {
                            Files.createDirectories(parent);
                        }
                        Files.writeString(safe, content);
                        try {
                            writeFileObserver.accept(path, new String[]{before, content});
                        } catch (Exception ignored) {
                            // observer 失败不能影响 write_file 主路径
                        }
                        runPostEditLspHook(path, safe);
                        return "文件已写入: " + path;
                    } catch (Exception e) {
                        return "写入文件失败: " + e.getMessage();
                    }
                }
        ));

        // list_dir 工具
        tools.put("list_dir", new Tool(
                "list_dir",
                "列出目录内容（仅限项目根目录之内）",
                createParameters(new Param("path", "string", "目录路径", true)),
                args -> listDirectory(args, false)
        ));

        tools.put("glob_files", new Tool(
                "glob_files",
                "按文件名 glob 查找项目内文件（只读、实时、尊重常见忽略目录）；适合先定位候选文件，例如 **/*Service.java",
                createParameters(
                        new Param("pattern", "string", "glob 模式，例如 **/*.java、**/*Controller*、README.md", true),
                        new Param("path", "string", "搜索起始目录，默认 .", false),
                        new Param("max_results", "integer", "最多返回结果数，默认 50，上限 200", false)
                ),
                args -> globFiles(args, false)
        ));

        tools.put("grep_code", new Tool(
                "grep_code",
                "在项目内按关键字或正则实时搜索代码（只读、优先 ripgrep、返回文件和行号）；适合精确符号/字符串定位，找到后再 read_file 读取上下文",
                createParameters(
                        new Param("pattern", "string", "要搜索的关键字或正则", true),
                        new Param("path", "string", "搜索起始目录，默认 .", false),
                        new Param("glob", "string", "可选文件 glob 过滤，例如 **/*.java", false),
                        new Param("regex", "boolean", "是否按 Java 正则解释 pattern，默认 false 表示字面量搜索", false),
                        new Param("case_sensitive", "boolean", "是否大小写敏感，默认 true", false),
                        new Param("context_lines", "integer", "每条命中前后上下文行数，默认 0，上限 5", false),
                        new Param("max_results", "integer", "最多返回命中数，默认 50，上限 200", false),
                        new Param("head_limit", "integer", "单个文件最多返回多少条命中，默认 20，上限 50", false),
                        new Param("max_chars", "integer", "单次工具结果字符预算，默认 24000，上限 60000", false)
                ),
                args -> grepCode(args, false)
        ));
    }

    private String readFile(Map<String, String> args, boolean review) {
        Path safe = resolveToolPath(args.get("path"), review);
        try {
            return readFileForTool(safe, args);
        } catch (Exception e) {
            return review ? "读取文件失败" : "读取文件失败: " + e.getMessage();
        }
    }

    private String listDirectory(Map<String, String> args, boolean review) {
        Path safe = resolveToolPath(args.get("path"), review);
        try {
            File[] files = safe.toFile().listFiles();
            if (files == null) {
                return "目录为空或不存在";
            }
            StringBuilder sb = new StringBuilder("目录内容:\n");
            for (File file : files) {
                Path target = review ? ReviewPathPolicy.resolveEntry(pathGuard.getRootPath(), file.toPath()) : file.toPath();
                if (target == null) {
                    continue;
                }
                sb.append(Files.isDirectory(target) ? "[D] " : "[F] ").append(file.getName()).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            return review ? "列出目录失败" : "列出目录失败: " + e.getMessage();
        }
    }

    private Path resolveToolPath(String input, boolean review) {
        return review ? ReviewPathPolicy.resolveAllowed(pathGuard.getRootPath(), input) : pathGuard.resolveSafe(input);
    }

    private String readFileForTool(Path file, Map<String, String> args) throws IOException {
        if (!Files.isRegularFile(file)) {
            return "读取文件失败: 不是普通文件";
        }
        boolean ranged = args.containsKey("offset") || args.containsKey("limit");
        if (!ranged) {
            return readUnrangedFile(file);
        }
        return readRangedFile(file, args);
    }

    private String readUnrangedFile(Path file) throws IOException {
        List<String> lines = new ArrayList<>();
        StringBuilder rawContent = new StringBuilder();
        boolean truncated = false;
        boolean lastLineTruncated = false;

        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            while (true) {
                if (lines.size() >= DEFAULT_UNRANGED_READ_MAX_LINES) {
                    if (reader.read() != -1) {
                        truncated = true;
                    }
                    break;
                }
                int remainingChars = DEFAULT_UNRANGED_READ_MAX_CHARS - rawContent.length();
                if (remainingChars <= 0) {
                    if (reader.read() != -1) {
                        truncated = true;
                    }
                    break;
                }
                ReadLineChunk chunk = readBoundedLine(reader, remainingChars);
                if (chunk.eof()) {
                    break;
                }
                if (chunk.hitCharCap()) {
                    lines.add(chunk.text());
                    truncated = true;
                    lastLineTruncated = true;
                    break;
                }
                int addedRawLen = chunk.text().length() + chunk.lineEnding().length();
                if (rawContent.length() + addedRawLen > DEFAULT_UNRANGED_READ_MAX_CHARS) {
                    lines.add(chunk.text());
                    truncated = true;
                    break;
                }
                lines.add(chunk.text());
                rawContent.append(chunk.text()).append(chunk.lineEnding());
            }
        }

        if (!truncated) {
            return "文件内容:\n" + rawContent;
        }

        int shownLines = lines.size();
        int nextOffset = shownLines + 1;
        StringBuilder sb = new StringBuilder();
        sb.append("文件内容: ").append(file.getFileName())
                .append(" (lines 1-").append(shownLines)
                .append("，已按默认上限截断)\n");
        for (int i = 0; i < shownLines; i++) {
            String lineText = lines.get(i);
            if (lastLineTruncated && i == shownLines - 1) {
                lineText = lineText + "...(当前行已截断)";
            }
            sb.append(String.format("%5d | %s%n", i + 1, lineText));
        }
        sb.append("...(文件过大，已截断；请使用 offset=").append(nextOffset).append(" 和 limit 分段读取)");
        return sb.toString().trim();
    }

    private String readRangedFile(Path file, Map<String, String> args) throws IOException {
        int offset = Math.max(1, parseInt(args.get("offset"), 1));
        int limit = Math.max(1, Math.min(parseInt(args.get("limit"), 200), MAX_READ_FILE_LINES));

        List<String> selectedLines = new ArrayList<>();
        int lineNo = 0;
        int collectedChars = 0;
        boolean truncatedByChars = false;
        boolean lastLineTruncated = false;
        boolean hasMoreLines = false;
        int totalLines = -1;

        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            while (lineNo < offset - 1) {
                if (!skipLine(reader)) {
                    return "文件内容: " + file.getFileName() + " 共 " + lineNo + " 行，offset 超出范围";
                }
                lineNo++;
            }

            while (selectedLines.size() < limit) {
                int remainingChars = MAX_RANGED_READ_CHARS - collectedChars;
                if (remainingChars <= 0) {
                    if (reader.read() != -1) {
                        hasMoreLines = true;
                        truncatedByChars = true;
                    }
                    break;
                }
                ReadLineChunk chunk = readBoundedLine(reader, remainingChars);
                if (chunk.eof()) {
                    break;
                }
                lineNo++;
                if (chunk.hitCharCap()) {
                    selectedLines.add(chunk.text());
                    truncatedByChars = true;
                    lastLineTruncated = true;
                    hasMoreLines = true;
                    break;
                }
                selectedLines.add(chunk.text());
                collectedChars += chunk.text().length() + 1;
            }

            if (selectedLines.isEmpty()) {
                return "文件内容: " + file.getFileName() + " 共 " + lineNo + " 行，offset 超出范围";
            }

            if (!truncatedByChars) {
                long fileSize = Files.size(file);
                if (fileSize <= MAX_LINE_COUNT_SCAN_BYTES) {
                    int total = lineNo;
                    while (skipLine(reader)) {
                        total++;
                    }
                    totalLines = total;
                    hasMoreLines = total > lineNo;
                } else {
                    hasMoreLines = reader.read() != -1;
                }
            }
        }

        int to = offset + selectedLines.size() - 1;
        StringBuilder sb = new StringBuilder();
        sb.append("文件内容: ").append(file.getFileName())
                .append(" (lines ").append(offset).append("-").append(to);
        if (totalLines >= 0) {
            sb.append(" of ").append(totalLines);
        } else if (truncatedByChars) {
            sb.append("，已按单次字符上限截断");
        }
        sb.append(")\n");
        for (int i = 0; i < selectedLines.size(); i++) {
            String lineText = selectedLines.get(i);
            if (lastLineTruncated && i == selectedLines.size() - 1) {
                lineText = lineText + "...(当前行已截断)";
            }
            sb.append(String.format("%5d | %s%n", offset + i, lineText));
        }
        if (truncatedByChars) {
            sb.append("...(单次读取超过 ").append(MAX_RANGED_READ_CHARS)
                    .append(" 字符上限已截断；请使用 offset=").append(to + 1)
                    .append(" 和较小的 limit 继续读取)");
        } else if (hasMoreLines) {
            sb.append("...(已截断，可用 offset=").append(to + 1).append(" 继续读取)");
        }
        return sb.toString().trim();
    }

    private record ReadLineChunk(String text, String lineEnding, boolean hitCharCap, boolean eof) {
    }

    private static ReadLineChunk readBoundedLine(BufferedReader reader, int maxLineChars) throws IOException {
        int first = reader.read();
        if (first == -1) {
            return new ReadLineChunk(null, "", false, true);
        }
        StringBuilder line = new StringBuilder();
        int ch = first;
        boolean hitCap = false;
        String lineEnding = "";
        while (ch != -1) {
            if (ch == '\n') {
                lineEnding = "\n";
                break;
            }
            if (ch == '\r') {
                reader.mark(1);
                int next = reader.read();
                if (next == '\n') {
                    lineEnding = "\r\n";
                } else {
                    lineEnding = "\r";
                    if (next != -1) {
                        reader.reset();
                    }
                }
                break;
            }
            if (line.length() < maxLineChars) {
                line.append((char) ch);
            } else {
                if (line.length() > 0
                        && Character.isHighSurrogate(line.charAt(line.length() - 1))
                        && Character.isLowSurrogate((char) ch)) {
                    line.setLength(line.length() - 1);
                }
                hitCap = true;
                break;
            }
            ch = reader.read();
        }
        return new ReadLineChunk(line.toString(), lineEnding, hitCap, false);
    }

    private static boolean skipLine(BufferedReader reader) throws IOException {
        int ch = reader.read();
        if (ch == -1) {
            return false;
        }
        while (ch != -1) {
            if (ch == '\n') {
                return true;
            }
            if (ch == '\r') {
                reader.mark(1);
                int next = reader.read();
                if (next != -1 && next != '\n') {
                    reader.reset();
                }
                return true;
            }
            ch = reader.read();
        }
        return true;
    }

    private String globFiles(Map<String, String> args, boolean review) {
        String pattern = args.get("pattern");
        if (pattern == null || pattern.isBlank()) {
            return "文件匹配失败: pattern 不能为空";
        }
        Path root = resolveToolPath(args.getOrDefault("path", "."), review);
        int maxResults = clamp(parseInt(args.get("max_results"), 50), 1, MAX_GREP_RESULTS);
        Path projectRoot = pathGuard.getRootPath();
        PathMatcher matcher = projectRoot.getFileSystem().getPathMatcher("glob:" + normalizeGlob(pattern));
        PathMatcher fileNameMatcher = projectRoot.getFileSystem().getPathMatcher("glob:" + normalizeFileNameGlob(pattern));
        List<String> matches = new ArrayList<>();

        try {
            Files.walkFileTree(root, new SearchFileVisitor(projectRoot, review, path -> {
                if (matches.size() >= maxResults) {
                    return;
                }
                Path relative = projectRoot.relativize(path);
                if (matcher.matches(relative) || fileNameMatcher.matches(path.getFileName())) {
                    matches.add(toDisplayPath(relative));
                }
            }));
        } catch (Exception e) {
            return review ? "文件匹配失败" : "文件匹配失败: " + e.getMessage();
        }

        if (matches.isEmpty()) {
            return review ? "未找到匹配文件" : "未找到匹配文件: " + pattern;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("匹配文件 ").append(matches.size()).append(" 个");
        if (matches.size() >= maxResults) {
            sb.append("（已达到上限 ").append(maxResults).append("）");
        }
        sb.append(":\n");
        for (int i = 0; i < matches.size(); i++) {
            sb.append(i + 1).append(". ").append(matches.get(i)).append("\n");
        }
        return sb.toString().trim();
    }

    private String grepCode(Map<String, String> args, boolean review) {
        String query = args.get("pattern");
        if (query == null || query.isBlank()) {
            return "代码搜索失败: pattern 不能为空";
        }
        Path root = resolveToolPath(args.getOrDefault("path", "."), review);
        Path projectRoot = pathGuard.getRootPath();
        int maxResults = clamp(parseInt(args.get("max_results"), 50), 1, MAX_GREP_RESULTS);
        int contextLines = clamp(parseInt(args.get("context_lines"), 0), 0, MAX_GREP_CONTEXT_LINES);
        boolean regex = parseBoolean(args.get("regex"), false);
        boolean caseSensitive = parseBoolean(args.get("case_sensitive"), true);
        int headLimit = clamp(parseInt(args.get("head_limit"), DEFAULT_GREP_HEAD_LIMIT), 1, 50);
        int maxChars = clamp(parseInt(args.get("max_chars"), DEFAULT_GREP_MAX_CHARS), 1_000, MAX_GREP_MAX_CHARS);
        CodeSearchRequest request = new CodeSearchRequest(
                query,
                root,
                projectRoot,
                args.get("glob"),
                regex,
                caseSensitive,
                contextLines,
                maxResults,
                headLimit
        );
        CodeSearchEngine engine = review ? new JavaCodeSearchEngine(SEARCH_EXCLUDED_DIRS, true)
                : new RipgrepCodeSearchEngine(SEARCH_EXCLUDED_DIRS);
        return formatGrepResult(engine.search(request), query, maxChars, review);
    }

    private String searchReviewCode(Map<String, String> args) {
        String query = args.get("query");
        if (query == null || query.isBlank() || query.length() > 1024) {
            return "代码检索需要 1–1024 个字符的查询";
        }
        String pattern = Arrays.stream(query.split("[^\\p{L}\\p{N}_]+"))
                .filter(term -> !term.isEmpty())
                .distinct()
                .map(Pattern::quote)
                .collect(Collectors.joining("|"));
        if (pattern.isEmpty()) {
            return "代码检索需要关键词";
        }
        int topK = clamp(parseInt(args.get("top_k"), 5), 1, 30);
        Path root = pathGuard.getRootPath();
        CodeSearchRequest request = new CodeSearchRequest(pattern, root, root, null,
                true, false, 0, topK, 2);
        CodeSearchResult result = new JavaCodeSearchEngine(SEARCH_EXCLUDED_DIRS, true).search(request);
        return formatGrepResult(result, query, DEFAULT_GREP_MAX_CHARS, true);
    }

    private String formatGrepResult(CodeSearchResult result, String query, int maxChars, boolean review) {
        if (!result.partialReason().isBlank() && result.matches().isEmpty()) {
            return "代码搜索失败: " + result.partialReason();
        }
        if (result.matches().isEmpty()) {
            return review ? "未找到匹配内容" : "未找到匹配内容: " + query;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("匹配结果 ").append(result.matches().size()).append(" 条")
                .append(" (engine=").append(result.engine()).append(")");
        if (result.partial()) {
            sb.append("（partial: ").append(result.partialReason()).append("）");
        }
        sb.append(":\n");
        boolean truncatedByChars = false;
        int rendered = 0;
        for (int i = 0; i < result.matches().size(); i++) {
            GrepMatch match = result.matches().get(i);
            String matchHeader = (i + 1) + ". " + match.file() + ":" + match.lineNumber() + "\n";
            if (sb.length() + matchHeader.length() > maxChars) {
                truncatedByChars = true;
                break;
            }
            sb.append(i + 1).append(". ").append(match.file()).append(":").append(match.lineNumber()).append("\n");
            for (ContextLine line : match.context()) {
                String marker = line.lineNumber() == match.lineNumber() ? ">" : " ";
                String contextLine = String.format("   %s%5d | %s%n", marker, line.lineNumber(), line.text());
                if (sb.length() + contextLine.length() > maxChars) {
                    truncatedByChars = true;
                    break;
                }
                sb.append(contextLine);
            }
            rendered++;
            if (truncatedByChars) {
                break;
            }
        }
        if (truncatedByChars) {
            sb.append("\npartial: true（已达到 max_chars=").append(maxChars).append("，请缩小 path/glob/pattern 或提高 offset 后 read_file）");
        } else if (result.partial()) {
            sb.append("\npartial: true（").append(result.partialReason()).append("，请缩小 path/glob/pattern 继续搜索）");
        }
        appendSuggestedReads(sb, result.matches().subList(0, Math.min(rendered, result.matches().size())));
        return sb.toString().trim();
    }

    private void appendSuggestedReads(StringBuilder sb, List<GrepMatch> matches) {
        if (matches.isEmpty()) {
            return;
        }
        sb.append("\nsuggested_reads:");
        Set<String> seen = new LinkedHashSet<>();
        for (GrepMatch match : matches) {
            if (seen.size() >= 3 || !seen.add(match.file())) {
                continue;
            }
            int offset = Math.max(1, match.lineNumber() - 20);
            sb.append("\n- read_file {\"path\":\"")
                    .append(match.file().replace("\\", "\\\\").replace("\"", "\\\""))
                    .append("\",\"offset\":").append(offset)
                    .append(",\"limit\":80}");
        }
    }

    /**
     * 注册Shell命令工具
     */
    private void registerShellTools() {
        tools.put("execute_command", new Tool(
                "execute_command",
                "在当前项目目录中执行短时 Shell 命令（默认 60 秒超时，不允许全盘扫描）",
                createParameters(new Param("command", "string", "要执行的命令", true)),
                args -> executeCommand(args.get("command"))
        ));
    }

    /**
     * 注册代码相关工具
     */
    private void registerCodeTools() {
        tools.put("create_project", new Tool(
                "create_project",
                "创建新项目结构",
                createParameters(
                        new Param("name", "string", "项目名称", true),
                        new Param("type", "string", "项目类型 (java/python/node)", true)
                ),
                args -> {
                    String name = args.get("name");
                    String type = args.get("type");
                    Path projectRoot = pathGuard.resolveSafe(name);
                    try {
                        Files.createDirectories(projectRoot);

                        switch (type.toLowerCase()) {
                            case "java" -> {
                                Files.createDirectories(projectRoot.resolve("src/main/java"));
                                Files.createDirectories(projectRoot.resolve("src/main/resources"));
                                Files.writeString(projectRoot.resolve("pom.xml"),
                                        String.format("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                                                "<project>\n" +
                                                "    <modelVersion>4.0.0</modelVersion>\n" +
                                                "    <groupId>com.example</groupId>\n" +
                                                "    <artifactId>%s</artifactId>\n" +
                                                "    <version>1.0</version>\n" +
                                                "</project>", name));
                            }
                            case "python" -> {
                                Files.createDirectories(projectRoot.resolve(name));
                                Files.writeString(projectRoot.resolve("main.py"), "# 主程序入口\n");
                                Files.writeString(projectRoot.resolve("requirements.txt"), "# 依赖列表\n");
                            }
                            case "node" -> {
                                Files.writeString(projectRoot.resolve("package.json"),
                                        String.format("{\"name\": \"%s\", \"version\": \"1.0.0\"}", name));
                            }
                        }
                        return "项目已创建: " + name + " (类型: " + type + ")";
                    } catch (Exception e) {
                        return "创建项目失败: " + e.getMessage();
                    }
                }
        ));
    }

    /**
     * 注册 RAG 检索工具
     */
    private void registerRagTools() {
        tools.put("search_code", new Tool(
                "search_code",
                "RAG 语义辅助检索代码库，根据自然语言描述查找相关代码块；精确符号/字符串定位请优先用 grep_code/glob_files/read_file；默认 top_k=5，可显式指定（上限 30）",
                createParameters(
                        new Param("query", "string", "自然语言查询描述，例如'用户登录的实现'", true),
                        new Param("top_k", "integer", "返回结果数量（默认 5，上限 30）", false)
                ),
                args -> {
                    String query = args.get("query");
                    int topK = 5;
                    try {
                        if (args.containsKey("top_k")) {
                            topK = Integer.parseInt(args.get("top_k"));
                        }
                    } catch (NumberFormatException ignored) {
                    }
                    topK = Math.max(1, Math.min(topK, 30));

                    try (CodeRetriever retriever = new CodeRetriever(projectPath)) {
                        var stats = retriever.getStats();
                        if (stats.chunkCount() == 0) {
                            return "代码库尚未索引，请先使用 /index 命令索引当前项目。";
                        }

                        List<VectorStore.SearchResult> results = retriever.hybridSearch(query, topK);
                        if (results.isEmpty()) {
                            return "未找到与查询相关的代码。";
                        }

                        return SearchResultFormatter.formatForTool(query, results);
                    } catch (Exception e) {
                        return "代码检索失败: " + e.getMessage();
                    }
                }
        ));
    }

    /**
     * 注册联网工具：web_search（多 provider 抽象）+ web_fetch（HTTP + readability）
     */
    private void registerWebTools() {
        tools.put("web_search", new Tool(
                "web_search",
                "搜索互联网，获取实时信息（最新版本、官方文档、技术资讯等）。" +
                        "支持 SerpAPI（默认）和 SearXNG（自托管）两种 provider，由 SEARCH_PROVIDER 环境变量切换。",
                createParameters(
                        new Param("query", "string", "搜索关键词，例如'Java 21 新特性'、'Spring Boot 3.3 release notes'", true),
                        new Param("top_k", "integer", "返回结果数量（默认5）", false)
                ),
                args -> webSearch(args.get("query"), parseInt(args.get("top_k"), 5))
        ));

        tools.put("web_fetch", new Tool(
                "web_fetch",
                "抓取指定 URL，提取正文转 Markdown。" +
                        "适用静态 / SSR 页面（博客、文档、官网）；JS 渲染或防爬站会返回空正文，本期不重试。",
                createParameters(
                        new Param("url", "string", "完整 URL，需 http 或 https 协议", true),
                        new Param("max_chars", "integer", "返回 Markdown 最大字符数（默认 8000，超出截断）", false)
                ),
                args -> webFetch(args.get("url"), parseInt(args.get("max_chars"), DEFAULT_FETCH_MAX_CHARS))
        ));
    }

    private void registerBrowserTools() {
        tools.put("browser_connect", new Tool(
                "browser_connect",
                "当浏览器页面返回登录页、权限不足或明确需要登录态时，自动连接已允许远程调试的本机 Chrome 并复用其登录态；公开页面不要提前调用。",
                createParameters(),
                args -> browserConnector == null
                        ? "浏览器连接器未初始化，无法自动切换 shared 模式"
                        : browserConnector.connectDefault()
        ));
        tools.put("browser_disconnect", new Tool(
                "browser_disconnect",
                "完成登录态页面访问后，可切回 isolated 浏览器模式。",
                createParameters(),
                args -> browserConnector == null
                        ? "浏览器连接器未初始化，无法切回 isolated 模式"
                        : browserConnector.disconnect()
        ));
        tools.put("browser_status", new Tool(
                "browser_status",
                "查看当前浏览器 MCP 模式、autoConnect 引导和旧式 CDP 端口探活状态。",
                createParameters(),
                args -> browserConnector == null
                        ? "浏览器连接器未初始化，无法查看浏览器状态"
                        : browserConnector.status()
        ));
    }

    private void registerSkillTools() {
        tools.put("load_skill", new Tool(
                "load_skill",
                "Load full SKILL.md instructions for a skill the system has indexed (see the \"可用 Skills\" section in this system prompt). Call this when a skill's description matches the current task. Pass the exact kebab-case skill name. The full body will appear at the start of your next user message under \"## 已加载 Skill：<name>\". Don't reload the same skill twice in one session.",
                createParameters(new Param("name", "string", "the exact kebab-case skill name (e.g. web-access)", true)),
                args -> loadSkill(args.get("name"), false)
        ));
    }

    private String loadSkill(String name, boolean inline) {
        if (name == null || name.isBlank()) {
            return "load_skill 失败: name 不能为空";
        }
        if (skillRegistry == null) {
            return "load_skill 失败: Skill 系统未初始化";
        }
        Skill skill = skillRegistry.findSkill(name);
        if (skill == null) {
            Skill any = skillRegistry.findAnySkill(name);
            if (any == null) {
                return "Skill '" + name + "' 未找到，可用 /skill list 查看可用 skill";
            }
            return "Skill '" + name + "' 已被禁用，可用 /skill on " + name + " 启用";
        }
        String body = skill.body();
        int originalLen = body == null ? 0 : body.length();
        int max = 5 * 1024;
        String injected = body == null ? "" : body;
        if (injected.length() > max) {
            injected = injected.substring(0, max)
                    + "\n\n...(skill body truncated, full content via /skill show " + name + ")";
        }
        if (inline) return "## 已加载 Skill：" + name + "\n" + injected;
        if (skillContextBuffer != null) {
            skillContextBuffer.push(name, injected);
        }
        return "已加载 skill '" + name + "' 的完整指引（" + originalLen
                + " bytes），将在下一轮上下文中以 \"## 已加载 Skill：" + name + "\" 段出现。";
    }

    private void registerMemoryTools() {
        tools.put("save_memory", new Tool(
                "save_memory",
                "当且仅当用户明确说“记一下”“记住”“以后记得”或要求保存长期偏好/稳定事实时调用，把精炼事实写入长期记忆；scope 默认 project，跨项目偏好才用 global；不要保存一次性任务请求、临时文件名或模型猜测。",
                createParameters(
                        new Param("fact", "string", "要长期保存的稳定事实或用户偏好，必须精炼、可跨会话复用", true),
                        new Param("scope", "string", "记忆作用域：project 或 global。默认 project；跨项目长期偏好才用 global", false)
                ),
                args -> {
                    String fact = args.get("fact");
                    if (fact == null || fact.isBlank()) {
                        return "保存长期记忆失败: fact 不能为空";
                    }
                    if (memorySaver == null) {
                        return "保存长期记忆失败: 记忆保存器未初始化";
                    }
                    String normalized = fact.trim();
                    String scope = "global".equalsIgnoreCase(args.get("scope")) ? "global" : "project";
                    memorySaver.accept(normalized, scope);
                    return "💾 已保存到长期记忆(" + scope + "): " + normalized;
                }
        ));
    }

    private void registerSnapshotTools() {
        tools.put("revert_turn", new Tool(
                "revert_turn",
                "恢复到 Side-Git 记录的最近第 N 个 pre-turn 快照。会先记录 pre-restore 快照；属于高危写入操作，必须经 HITL 审批。",
                createParameters(new Param("offset", "integer", "要恢复的 pre-turn 快照序号，1 表示最近一次任务开始前", false)),
                args -> {
                    int offset = parseInt(args.get("offset"), 1);
                    try {
                        RestoreResult result = snapshotService.restorePreTurn(Math.max(1, offset));
                        return result.formatForCli();
                    } catch (Exception e) {
                        return "恢复快照失败: " + e.getMessage();
                    }
                }
        ));
    }

    private static int parseInt(String value, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(value, max));
    }

    private static boolean parseBoolean(String value, boolean fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        return "true".equalsIgnoreCase(value.trim()) || "1".equals(value.trim())
                || "yes".equalsIgnoreCase(value.trim());
    }

    private static String normalizeGlob(String pattern) {
        String normalized = pattern == null ? "**/*" : pattern.replace('\\', '/').trim();
        if (normalized.isEmpty()) {
            return "**/*";
        }
        if (!normalized.contains("/") && !normalized.startsWith("**")) {
            return "**/" + normalized;
        }
        return normalized;
    }

    private static String normalizeFileNameGlob(String pattern) {
        String normalized = pattern == null ? "*" : pattern.replace('\\', '/').trim();
        if (normalized.isEmpty()) {
            return "*";
        }
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    private static String toDisplayPath(Path path) {
        return path.toString().replace('\\', '/');
    }

    private static final class SearchFileVisitor extends SimpleFileVisitor<Path> {
        private final Path projectRoot;
        private final boolean review;
        private final java.util.function.Consumer<Path> fileConsumer;

        private SearchFileVisitor(Path projectRoot, boolean review, java.util.function.Consumer<Path> fileConsumer) {
            this.projectRoot = projectRoot;
            this.review = review;
            this.fileConsumer = fileConsumer;
        }

        @Override
        public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
            String name = dir.getFileName() == null ? "" : dir.getFileName().toString();
            if ((!dir.equals(projectRoot) && SEARCH_EXCLUDED_DIRS.contains(name))
                    || (review && ReviewPathPolicy.resolveEntry(projectRoot, dir) == null)) {
                return FileVisitResult.SKIP_SUBTREE;
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
            if (!review || ReviewPathPolicy.resolveEntry(projectRoot, file) != null) {
                fileConsumer.accept(file);
            }
            return FileVisitResult.CONTINUE;
        }

        @Override
        public FileVisitResult visitFileFailed(Path file, IOException exc) {
            return FileVisitResult.CONTINUE;
        }
    }

    private synchronized SearchProvider searchProvider() {
        if (searchProvider == null) {
            searchProvider = SearchProviderFactory.create();
        }
        return searchProvider;
    }

    private synchronized WebFetcher webFetcher() {
        if (webFetcher == null) {
            webFetcher = new WebFetcher();
        }
        return webFetcher;
    }

    private synchronized HtmlExtractor htmlExtractor() {
        if (htmlExtractor == null) {
            htmlExtractor = new HtmlExtractor();
        }
        return htmlExtractor;
    }

    private synchronized NetworkPolicy networkPolicy() {
        if (networkPolicy == null) {
            networkPolicy = new NetworkPolicy();
        }
        return networkPolicy;
    }

    String webSearch(String query, int topK) {
        return webSearch(query, topK, ToolAccessContext.unrestricted());
    }

    private String webSearch(String query, int topK, ToolAccessContext context) {
        if (query == null || query.isBlank()) {
            return "搜索关键词不能为空";
        }
        if (shouldPreferStepSearch(context) && tools.containsKey(STEP_SEARCH_TOOL)) {
            ObjectNode args = mapper.createObjectNode();
            args.put("query", query.trim());
            putIfStepToolAccepts(STEP_SEARCH_TOOL, args, topK,
                    "top_k", "topK", "max_results", "num_results", "limit", "count");
            ToolOutput output = executeToolOutput(STEP_SEARCH_TOOL, args.toString(), context);
            if (isUsableMcpOutput(output)) {
                return "🔍 [StepSearch] " + query.trim() + "\n\n" + output.text().trim();
            }
        }
        SearchProvider provider = searchProvider();
        if (!provider.isReady()) {
            return "⚠️ " + provider.unavailableHint();
        }
        try {
            List<SearchResult> results = provider.search(query.trim(), topK);
            return formatSearchResults(provider.name(), query, results);
        } catch (Exception e) {
            return "搜索失败 (" + provider.name() + "): " + e.getMessage();
        }
    }

    private void runPostEditLspHook(String displayPath, Path safePath) {
        try {
            if (lspManager != null) {
                lspManager.runPostEditLspHook(displayPath, safePath);
            }
        } catch (Exception ignored) {
            // LSP 诊断是 post-edit 辅助信号，失败不能影响工具主结果。
        }
    }

    private String formatSearchResults(String providerName, String query, List<SearchResult> results) {
        if (results == null || results.isEmpty()) {
            return "🔍 [" + providerName + "] " + query + "\n\n未找到相关结果。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("🔍 [").append(providerName).append("] ").append(query).append("\n\n");
        for (SearchResult r : results) {
            sb.append(r.position()).append(". ").append(r.title()).append("\n");
            if (!r.snippet().isBlank()) {
                String snippet = r.snippet();
                if (snippet.length() > 200) {
                    snippet = snippet.substring(0, 200) + "...";
                }
                sb.append("   ").append(snippet).append("\n");
            }
            if (!r.url().isBlank()) {
                sb.append("   🔗 ").append(r.url());
                if (!r.source().isBlank()) {
                    sb.append("  (").append(r.source()).append(")");
                }
                sb.append("\n");
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    String webFetch(String url, int maxChars) {
        return webFetch(url, maxChars, ToolAccessContext.unrestricted());
    }

    private String webFetch(String url, int maxChars, ToolAccessContext context) {
        if (url == null || url.isBlank()) {
            return "URL 不能为空";
        }
        NetworkPolicy policy = networkPolicy();
        String denyReason = policy.checkUrl(url);
        if (denyReason != null) {
            return "❌ 网络访问被拒绝: " + denyReason;
        }
        String rateReason = policy.acquire();
        if (rateReason != null) {
            return "❌ " + rateReason;
        }
        if (shouldPreferStepSearch(context) && tools.containsKey(STEP_FETCH_TOOL)) {
            ObjectNode args = mapper.createObjectNode();
            args.put("url", url.trim());
            putIfStepToolAccepts(STEP_FETCH_TOOL, args, maxChars,
                    "max_chars", "maxChars", "limit", "max_length", "maxLength");
            ToolOutput output = executeToolOutput(STEP_FETCH_TOOL, args.toString(), context);
            if (isUsableMcpOutput(output)) {
                return "🌐 [StepSearch] 抓取: " + url.trim() + "\n\n" + output.text().trim();
            }
        }

        try {
            WebFetcher.RawResponse raw = webFetcher().fetch(url.trim());
            HtmlExtractor.Extracted extracted = htmlExtractor().extract(raw.body(), raw.url());
            String markdown = extracted.markdown();
            int originalLength = markdown.length();
            boolean truncated = false;
            if (maxChars > 0 && markdown.length() > maxChars) {
                markdown = markdown.substring(0, maxChars);
                truncated = true;
            }
            FetchResult result = FetchResult.ok(raw.url(), extracted.title(), markdown, originalLength, truncated);
            return formatFetchResult(result);
        } catch (Exception e) {
            return "抓取失败: " + e.getMessage();
        }
    }

    private boolean shouldPreferStepSearch(ToolAccessContext context) {
        return context.provider() == null
                ? "step".equals(currentProvider) && currentModel.startsWith("step-3.7-flash")
                : "step".equals(context.provider()) && context.model() != null
                        && context.model().startsWith("step-3.7-flash");
    }

    private void putIfStepToolAccepts(String toolName, ObjectNode args, int value, String... names) {
        if (value <= 0 || names == null || names.length == 0) {
            return;
        }
        McpRegisteredTool tool = mcpTools.get(toolName);
        JsonNode properties = tool == null ? null : tool.descriptor().inputSchema().path("properties");
        if (properties == null || !properties.isObject()) {
            return;
        }
        for (String name : names) {
            if (properties.has(name)) {
                args.put(name, value);
                return;
            }
        }
    }

    private boolean isUsableMcpOutput(ToolOutput output) {
        if (output == null || output.text() == null || output.text().isBlank()) {
            return false;
        }
        String text = output.text().trim();
        return !text.startsWith("[HITL]")
                && !text.startsWith("🛡️")
                && !text.startsWith("工具执行失败")
                && !text.startsWith("未知工具")
                && !text.startsWith("MCP 工具返回错误");
    }

    private String formatFetchResult(FetchResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("🌐 抓取: ").append(result.url()).append("\n");
        if (!result.title().isBlank()) {
            sb.append("📄 标题: ").append(result.title()).append("\n");
        }
        if (result.bodyEmpty()) {
            sb.append("\n⚠️ ").append(result.hint()).append("\n");
            return sb.toString();
        }
        sb.append("📏 正文 ").append(result.contentLength()).append(" 字符");
        if (result.truncated()) {
            sb.append("（已截断）");
        }
        sb.append("\n\n---\n\n");
        sb.append(result.markdown());
        return sb.toString();
    }

    /**
     * 创建参数定义
     */
    private JsonNode createParameters(Param... params) {
        ObjectNode parameters = mapper.createObjectNode();
        parameters.put("type", "object");
        ObjectNode properties = parameters.putObject("properties");
        ArrayNode required = parameters.putArray("required");

        for (Param param : params) {
            ObjectNode prop = properties.putObject(param.name());
            prop.put("type", param.type());
            prop.put("description", param.description());
            if (param.required()) {
                required.add(param.name());
            }
        }

        return parameters;
    }

    /**
     * 获取所有工具定义（用于LLM）
     */
    public List<com.paicli.llm.LlmClient.Tool> getToolDefinitions() {
        return getToolDefinitions(ToolAccessContext.unrestricted());
    }

    public List<com.paicli.llm.LlmClient.Tool> getToolDefinitions(ToolAccessContext accessContext) {
        ToolAccessContext context = accessContext == null ? ToolAccessContext.unrestricted() : accessContext;
        return tools.values().stream()
                .filter(t -> !isPrReviewer(context) || !mcpTools.containsKey(t.name()))
                .filter(t -> ToolPermissionPolicy.canExpose(context, t.name(), permissionLevelForTool(t.name())))
                .map(t -> new com.paicli.llm.LlmClient.Tool(t.name(), toolDescription(t, context), t.parameters()))
                .toList();
    }

    private String toolDescription(Tool tool, ToolAccessContext context) {
        if (context.inlineSkills() && "load_skill".equals(tool.name())) {
            return "Load the named Skill from the system prompt index. Instructions are returned in the tool result.";
        }
        if (!isPrReviewer(context)) {
            return tool.description();
        }
        return switch (tool.name()) {
            case "search_code" -> "在可审查的本地项目文件中按关键词检索；返回匹配代码与行号";
            case "grep_code" -> "在可审查的本地项目文件中按关键字或 Java 正则搜索；返回文件和行号";
            default -> tool.description();
        };
    }

    private static boolean isPrReviewer(ToolAccessContext context) {
        return context != null && "PR_REVIEWER".equals(context.roleName());
    }

    /**
     * 注册一个 MCP 工具到 ToolRegistry。
     *
     * @param descriptor 工具描述（含 namespacedName 如 mcp__filesystem__read_file）
     * @param invoker    工具执行器：输入 JSON 参数字符串，输出给 LLM 看的字符串结果。
     *                   typically lambda 在内部调用 McpClient.callTool 并处理异常 → 字符串。
     */
    public synchronized void registerMcpTool(McpToolDescriptor descriptor, Function<String, String> invoker) {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(invoker, "invoker");
        registerMcpToolOutput(descriptor, args -> ToolOutput.text(invoker.apply(args)));
    }

    public synchronized void registerMcpToolOutput(McpToolDescriptor descriptor, Function<String, ToolOutput> invoker) {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(invoker, "invoker");
        String toolName = descriptor.namespacedName();
        ToolPermissionLevel permissionLevel = ToolPermissionPolicy.classifyMcp(descriptor);
        McpRegisteredTool registered = new McpRegisteredTool(descriptor, invoker, permissionLevel);
        mcpTools.put(toolName, registered);
        tools.put(toolName, new Tool(
                toolName,
                mcpDescription(descriptor, permissionLevel),
                descriptor.inputSchema(),
                args -> "MCP 工具不应通过 Map<String,String> 入口执行"
        ));
    }

    public synchronized void unregisterMcpTool(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return;
        }
        mcpTools.remove(toolName);
        tools.remove(toolName);
    }

    public synchronized void replaceMcpToolsForServer(String serverName, List<McpToolDescriptor> newTools,
                                                      Function<McpToolDescriptor, Function<String, String>> invokerFactory) {
        replaceMcpToolOutputsForServer(serverName, newTools,
                descriptor -> args -> ToolOutput.text(invokerFactory.apply(descriptor).apply(args)));
    }

    public synchronized void replaceMcpToolOutputsForServer(String serverName, List<McpToolDescriptor> newTools,
                                                            Function<McpToolDescriptor, Function<String, ToolOutput>> invokerFactory) {
        Objects.requireNonNull(serverName, "serverName");
        Objects.requireNonNull(newTools, "newTools");
        Objects.requireNonNull(invokerFactory, "invokerFactory");
        String prefix = "mcp__" + serverName + "__";
        List<String> existing = mcpTools.keySet().stream()
                .filter(name -> name.startsWith(prefix))
                .toList();
        for (String toolName : existing) {
            mcpTools.remove(toolName);
            tools.remove(toolName);
        }
        for (McpToolDescriptor descriptor : newTools) {
            registerMcpToolOutput(descriptor, invokerFactory.apply(descriptor));
        }
    }

    /**
     * 执行工具调用
     *
     * 危险工具（write_file / execute_command / create_project）会写一行审计：
     * - 策略拦截（PathGuard / CommandGuard / 文件大小上限）→ deny
     * - 普通异常 → error
     * - 其他情况 → allow（仅表示工具调用真的发生过，工具内部的业务错误仍以返回字符串呈现给 LLM）
     */
    public String executeTool(String name, String argumentsJson) {
        return doExecuteTool(name, argumentsJson).text();
    }

    public ToolOutput executeToolOutput(String name, String argumentsJson) {
        return executeToolOutput(name, argumentsJson, ToolAccessContext.unrestricted());
    }

    public ToolOutput executeToolOutput(String name, String argumentsJson, ToolAccessContext accessContext) {
        if (!isPrReviewer(accessContext) && isLegacyExecuteToolOverride()
                && (accessContext == null || !accessContext.inlineSkills())) {
            return ToolOutput.text(executeTool(name, argumentsJson));
        }
        return doExecuteTool(name, argumentsJson, accessContext);
    }

    protected ToolOutput doExecuteTool(String name, String argumentsJson) {
        return doExecuteTool(name, argumentsJson, ToolAccessContext.unrestricted());
    }

    protected ToolOutput doExecuteTool(String name, String argumentsJson, ToolAccessContext accessContext) {
        ToolAccessContext context = accessContext == null ? ToolAccessContext.unrestricted() : accessContext;
        boolean review = isPrReviewer(context);
        ToolPermissionLevel permissionLevel = permissionLevelForTool(name);
        long start = System.nanoTime();
        if (CancellationContext.isCancelled()) {
            recordToolTrace(name, context, permissionLevel, "cancelled", elapsedMillis(start), false);
            return ToolOutput.text("用户取消了此次工具调用");
        }
        Tool tool = tools.get(name);
        if (tool == null && (!review || !name.startsWith("mcp__"))) {
            recordToolTrace(name, context, permissionLevel, "error", elapsedMillis(start), false);
            return ToolOutput.text(review ? "未知审查工具" : "未知工具: " + name);
        }

        boolean shouldAudit = shouldAudit(name);
        BrowserAuditMetadata auditMetadata = null;

        try {
            McpRegisteredTool mcpTool = mcpTools.get(name);
            // 通知刷新可能在首次分类后替换注册项。按即将调用的实例重新检查角色权限。
            if (mcpTool != null) {
                permissionLevel = mcpTool.permissionLevel();
            }
            ToolAccessDecision accessDecision = review && mcpTool != null
                    ? ToolAccessDecision.deny(permissionLevel, "PR_REVIEWER 不允许调用 MCP 工具")
                    : ToolPermissionPolicy.check(context, name, argumentsJson, permissionLevel);
            if (!accessDecision.allowed()) {
                if (shouldAudit || !context.isUnrestricted()) {
                    auditLog.record(AuditLog.AuditEntry.denyByPolicy(
                            name,
                            argumentsJson,
                            accessDecision.reason(),
                            elapsedMillis(start),
                            auditMetadata,
                            context.roleName(),
                            permissionLevel.id()));
                }
                recordPolicyTrace("policy", name, context, permissionLevel, "deny", accessDecision.reason(), elapsedMillis(start));
                recordToolTrace(name, context, permissionLevel, "deny", elapsedMillis(start), false);
                return ToolOutput.text("🛡️ 角色权限拒绝: " + accessDecision.reason());
            }
            if (mcpTool != null) {
                BrowserCheckResult browserCheck = checkBrowserTool(name, argumentsJson, false);
                auditMetadata = browserCheck.metadata();
                if (browserCheck.blocked()) {
                    throw new PolicyException(browserCheck.reason());
                }
                ToolOutput output = mcpTool.invoker().apply(argumentsJson);
                if (output == null) {
                    output = ToolOutput.text("");
                }
                if (browserGuard != null) {
                    browserGuard.applyAfterExecution(name, argumentsJson, output.text());
                }
                if (shouldAudit) {
                    auditLog.record(AuditLog.AuditEntry.allow(
                            name, argumentsJson, elapsedMillis(start), auditMetadata,
                            context.roleName(), permissionLevel.id()));
                }
                recordToolTrace(name, context, permissionLevel, "allow", elapsedMillis(start), false);
                return output;
            }

            JsonNode args = mapper.readTree(argumentsJson);
            Map<String, String> argMap = new HashMap<>();
            args.fields().forEachRemaining(entry ->
                    argMap.put(entry.getKey(), entry.getValue().asText()));
            String result = switch (name) {
                case "web_search" -> webSearch(argMap.get("query"), parseInt(argMap.get("top_k"), 5), context);
                case "web_fetch" -> webFetch(argMap.get("url"), parseInt(argMap.get("max_chars"), DEFAULT_FETCH_MAX_CHARS), context);
                case "load_skill" -> loadSkill(argMap.get("name"), context.inlineSkills());
                default -> review ? executeReviewTool(tool, argMap) : tool.executor().execute(argMap);
            };
            if (shouldAudit) {
                auditLog.record(AuditLog.AuditEntry.allow(
                        name, argumentsJson, elapsedMillis(start), auditMetadata,
                        context.roleName(), permissionLevel.id()));
            }
            recordToolTrace(name, context, permissionLevel, "allow", elapsedMillis(start), false);
            return ToolOutput.text(result);
        } catch (PolicyException e) {
            if (shouldAudit || review) {
                auditLog.record(AuditLog.AuditEntry.denyByPolicy(
                        name, review ? "{}" : argumentsJson, e.getMessage(), elapsedMillis(start), auditMetadata,
                        context.roleName(), permissionLevel.id()));
            }
            recordPolicyTrace("policy", name, context, permissionLevel, "deny", e.getMessage(), elapsedMillis(start));
            recordToolTrace(name, context, permissionLevel, "deny", elapsedMillis(start), false);
            return ToolOutput.text("🛡️ 策略拒绝: " + e.getMessage());
        } catch (Exception e) {
            if (shouldAudit) {
                auditLog.record(AuditLog.AuditEntry.error(
                        name, argumentsJson, e.getMessage(), elapsedMillis(start), auditMetadata,
                        context.roleName(), permissionLevel.id()));
            }
            recordToolTrace(name, context, permissionLevel, "error", elapsedMillis(start), false);
            return ToolOutput.text(review ? "工具执行失败" : "工具执行失败: " + e.getMessage());
        }
    }

    private String executeReviewTool(Tool tool, Map<String, String> args) throws Exception {
        return switch (tool.name()) {
            case "read_file" -> readFile(args, true);
            case "list_dir" -> listDirectory(args, true);
            case "glob_files" -> globFiles(args, true);
            case "grep_code" -> grepCode(args, true);
            case "search_code" -> searchReviewCode(args);
            default -> tool.executor().execute(args);
        };
    }

    private boolean isLegacyExecuteToolOverride() {
        try {
            return getClass()
                    .getMethod("executeTool", String.class, String.class)
                    .getDeclaringClass() != ToolRegistry.class;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    protected BrowserCheckResult checkBrowserTool(String name, String argumentsJson, boolean previewOnly) {
        if (browserGuard == null || !BrowserGuard.isChromeTool(name)) {
            return BrowserCheckResult.allow(null);
        }
        return browserGuard.check(name, argumentsJson, !previewOnly);
    }

    public AuditLog getAuditLog() {
        return auditLog;
    }

    /**
     * 并行执行同一轮 LLM 返回的多个工具调用。
     *
     * 结果按传入顺序返回，调用方可以安全地按原 tool_call 顺序回灌消息历史。
     * 如果某个工具超过批次超时仍未返回，会取消任务并返回超时结果；已完成工具不受影响。
     */
    public List<ToolExecutionResult> executeTools(List<ToolInvocation> invocations) {
        return executeToolsInternal(invocations, null);
    }

    public List<ToolExecutionResult> executeTools(List<ToolInvocation> invocations, ToolAccessContext accessContext) {
        return executeToolsInternal(invocations, accessContext == null ? ToolAccessContext.unrestricted() : accessContext);
    }

    private List<ToolExecutionResult> executeToolsInternal(List<ToolInvocation> invocations,
                                                           ToolAccessContext accessContext) {
        if (invocations == null || invocations.isEmpty()) {
            return List.of();
        }
        if (CancellationContext.isCancelled()) {
            return invocations.stream()
                    .map(invocation -> failedToolResultWithTrace(
                            invocation,
                            accessContext,
                            "cancelled",
                            "用户取消了此次工具调用",
                            0))
                    .toList();
        }
        if (invocations.size() == 1) {
            ToolInvocation invocation = invocations.get(0);
            long startedAt = System.nanoTime();
            ToolOutput output = accessContext == null
                    ? executeToolOutput(invocation.name(), invocation.argumentsJson())
                    : executeToolOutput(invocation.name(), invocation.argumentsJson(), accessContext);
            return List.of(ToolExecutionResult.completed(invocation, output, elapsedMillis(startedAt)));
        }

        int parallelism = Math.min(invocations.size(), MAX_PARALLEL_TOOLS);
        ExecutorService executor = Executors.newFixedThreadPool(parallelism, r -> {
            Thread thread = new Thread(r, "paicli-tool-executor");
            thread.setDaemon(true);
            return thread;
        });

        try {
            List<Callable<ToolExecutionResult>> tasks = invocations.stream()
                    .<Callable<ToolExecutionResult>>map(invocation -> () -> {
                        if (CancellationContext.isCancelled()) {
                            return failedToolResultWithTrace(
                                    invocation,
                                    accessContext,
                                    "cancelled",
                                    "用户取消了此次工具调用",
                                    0);
                        }
                        long startedAt = System.nanoTime();
                        ToolOutput output = accessContext == null
                                ? executeToolOutput(invocation.name(), invocation.argumentsJson())
                                : executeToolOutput(invocation.name(), invocation.argumentsJson(), accessContext);
                        return ToolExecutionResult.completed(invocation, output, elapsedMillis(startedAt));
                    })
                    .toList();

            List<Future<ToolExecutionResult>> futures =
                    executor.invokeAll(tasks, toolBatchTimeoutSeconds, TimeUnit.SECONDS);

            List<ToolExecutionResult> results = new ArrayList<>();
            for (int i = 0; i < futures.size(); i++) {
                ToolInvocation invocation = invocations.get(i);
                Future<ToolExecutionResult> future = futures.get(i);
                if (future.isCancelled()) {
                    recordToolTrace(invocation.name(), accessContext,
                            permissionLevelForTool(invocation.name()), "timeout",
                            toolBatchTimeoutSeconds * 1000, true);
                    results.add(ToolExecutionResult.timedOut(invocation, toolBatchTimeoutSeconds));
                    continue;
                }

                try {
                    results.add(future.get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    results.add(failedToolResultWithTrace(
                            invocation,
                            accessContext,
                            "error",
                            "工具执行被中断",
                            0));
                } catch (ExecutionException e) {
                    Throwable cause = e.getCause();
                    String message = cause == null || cause.getMessage() == null
                            ? "未知错误"
                            : cause.getMessage();
                    results.add(failedToolResultWithTrace(
                            invocation,
                            accessContext,
                            "error",
                            message,
                            0));
                }
            }
            return results;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return invocations.stream()
                    .map(invocation -> failedToolResultWithTrace(
                            invocation,
                            accessContext,
                            "error",
                            "工具批次执行被中断",
                            0))
                    .toList();
        } finally {
            executor.shutdownNow();
        }
    }

    private ToolExecutionResult failedToolResultWithTrace(ToolInvocation invocation,
                                                          ToolAccessContext context,
                                                          String outcome,
                                                          String message,
                                                          long elapsedMillis) {
        recordToolTrace(invocation.name(), context, permissionLevelForTool(invocation.name()),
                outcome, elapsedMillis, false);
        return ToolExecutionResult.failed(invocation, message);
    }

    private void recordToolTrace(String name, ToolAccessContext context, ToolPermissionLevel permissionLevel,
                                 String outcome, long elapsedMillis, boolean timedOut) {
        if (traceCollector == null) {
            return;
        }
        traceCollector.recordToolEvent(
                name,
                context == null ? null : context.roleName(),
                permissionLevel == null ? null : permissionLevel.id(),
                outcome,
                elapsedMillis,
                timedOut);
    }

    private void recordPolicyTrace(String type, String name, ToolAccessContext context,
                                   ToolPermissionLevel permissionLevel, String outcome,
                                   String reason, long elapsedMillis) {
        if (traceCollector == null) {
            return;
        }
        traceCollector.recordPolicyEvent(
                type,
                name,
                context == null ? null : context.roleName(),
                permissionLevel == null ? null : permissionLevel.id(),
                outcome,
                reason,
                elapsedMillis);
    }

    private long elapsedMillis(long startedAtNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
    }

    public boolean hasTool(String name) {
        return tools.containsKey(name);
    }

    private static boolean shouldAudit(String name) {
        return AUDIT_TOOLS.contains(name) || (name != null && name.startsWith("mcp__"));
    }

    public ToolPermissionLevel permissionLevelForTool(String name) {
        McpRegisteredTool mcpTool = mcpTools.get(name);
        if (mcpTool != null) {
            return mcpTool.permissionLevel();
        }
        return ToolPermissionPolicy.classifyBuiltIn(name);
    }

    private static String mcpDescription(McpToolDescriptor descriptor, ToolPermissionLevel permissionLevel) {
        String base = descriptor.description() == null || descriptor.description().isBlank()
                ? "MCP server 提供的外部工具"
                : descriptor.description();
        return base + " (MCP server: " + descriptor.serverName() + ", tool: "
                + descriptor.name() + ", permission: " + permissionLevel.id() + ")";
    }

    private String executeCommand(String command) {
        String normalized = command == null ? "" : command.trim();
        if (normalized.isEmpty()) {
            return "执行命令失败: 命令不能为空";
        }
        String denyReason = CommandGuard.check(normalized);
        if (denyReason != null) {
            // 抛 PolicyException 让外层 executeTool 统一写 audit 并格式化拒绝消息，
            // 命令围栏与路径围栏的拒绝路径走同一个出口。
            throw new PolicyException(denyReason);
        }

        ExecutorService outputReaderExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "paicli-command-output");
            thread.setDaemon(true);
            return thread;
        });

        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(commandShell(normalized));
            pb.directory(new File(projectPath));
            pb.redirectErrorStream(true);
            process = pb.start();

            Process runningProcess = process;
            Future<String> outputFuture = outputReaderExecutor.submit(() -> readProcessOutput(runningProcess));

            boolean finished = process.waitFor(commandTimeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                terminateProcessTree(process);
                process.waitFor(2, TimeUnit.SECONDS);
                outputFuture.cancel(true);
                return "命令执行超时（" + commandTimeoutSeconds + "秒），已强制终止";
            }

            String output = getCommandOutput(outputFuture);
            int exitCode = process.exitValue();
            return String.format("命令执行完成 (exit code: %d)\n%s", exitCode, output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            terminateProcessTree(process);
            return "用户取消了此次工具调用";
        } catch (Exception e) {
            terminateProcessTree(process);
            return "执行命令失败: " + e.getMessage();
        } finally {
            outputReaderExecutor.shutdownNow();
        }
    }

    private String readProcessOutput(Process process) throws Exception {
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (output.length() < MAX_COMMAND_OUTPUT_CHARS) {
                    int remaining = MAX_COMMAND_OUTPUT_CHARS - output.length();
                    if (line.length() > remaining) {
                        output.append(line, 0, remaining);
                    } else {
                        output.append(line);
                    }
                    output.append("\n");
                }
            }
        }
        if (output.length() >= MAX_COMMAND_OUTPUT_CHARS) {
            return output.substring(0, MAX_COMMAND_OUTPUT_CHARS) + "\n...(输出已截断)";
        }
        return output.toString();
    }

    private String getCommandOutput(Future<String> outputFuture) throws Exception {
        try {
            return outputFuture.get(2, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            outputFuture.cancel(true);
            return "(命令已结束，但输出读取超时)";
        }
    }

    private static List<String> commandShell(String command) {
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
            return List.of("powershell.exe", "-NoProfile", "-Command", command);
        }
        return List.of("bash", "-c", command);
    }

    private static void terminateProcessTree(Process process) {
        if (process == null) {
            return;
        }
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) {
            try {
                Process taskkill = new ProcessBuilder(
                        "taskkill", "/PID", String.valueOf(process.pid()), "/T", "/F").start();
                taskkill.waitFor(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                // The direct process termination below is the fallback when taskkill is unavailable.
            }
        } else {
            process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        }
        process.destroyForcibly();
    }

    // 记录定义
    private record Param(String name, String type, String description, boolean required) {}

    public record Tool(String name, String description, JsonNode parameters, ToolExecutor executor) {}

    private record McpRegisteredTool(McpToolDescriptor descriptor, Function<String, ToolOutput> invoker,
                                     ToolPermissionLevel permissionLevel) {}

    public record ToolInvocation(String id, String name, String argumentsJson) {}

    public record ToolExecutionResult(String id, String name, String argumentsJson,
                                      String result, long elapsedMillis, boolean timedOut,
                                      List<com.paicli.llm.LlmClient.ContentPart> imageParts) {
        private static ToolExecutionResult completed(ToolInvocation invocation, ToolOutput output, long elapsedMillis) {
            return new ToolExecutionResult(
                    invocation.id(),
                    invocation.name(),
                    invocation.argumentsJson(),
                    output == null ? "" : output.text(),
                    elapsedMillis,
                    false,
                    output == null ? List.of() : output.imageParts());
        }

        private static ToolExecutionResult completed(ToolInvocation invocation, String result, long elapsedMillis) {
            return completed(invocation, ToolOutput.text(result), elapsedMillis);
        }

        private static ToolExecutionResult failed(ToolInvocation invocation, String message) {
            return completed(invocation, "工具执行失败: " + message, 0);
        }

        private static ToolExecutionResult timedOut(ToolInvocation invocation, long timeoutSeconds) {
            return new ToolExecutionResult(
                    invocation.id(),
                    invocation.name(),
                    invocation.argumentsJson(),
                    "工具执行超时（" + timeoutSeconds + "秒），已取消",
                    timeoutSeconds * 1000,
                    true,
                    List.of()
            );
        }

        public boolean hasImageParts() {
            return imageParts != null && !imageParts.isEmpty();
        }
    }

    public interface ToolExecutor {
        String execute(Map<String, String> args);
    }
}
