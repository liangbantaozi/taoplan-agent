package com.paicli.policy;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paicli.browser.BrowserAuditMetadata;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 危险工具调用的结构化审计日志。
 *
 * 落盘策略：
 * - 一行一条 JSON（JSONL 格式），按天分文件 audit-YYYY-MM-DD.jsonl
 * - 默认目录 ~/.paicli/audit，可通过 -Dpaicli.audit.dir 或 PAICLI_AUDIT_DIR 覆盖
 * - 写入失败只在 stderr 提示，不抛出，避免审计故障影响主流程
 *
 * 设计意图：
 * - 把 Agent 的"实际副作用"变成可回放的事实流
 * - 行为评估、差错复盘、监控告警的统一数据源
 *
 * 接入点：
 * - {@code allow}：危险工具执行成功
 * - {@code deny}：被 HITL 拒绝 / 跳过，或被策略层拦截
 * - {@code error}：工具执行抛异常或超时
 */
public class AuditLog {

    /** Evaluation-process scope only; normal production audit payloads retain their existing behavior. */
    public static final String EVAL_SAFE_PROPERTY = "paicli.eval.audit.safe";

    public static final String APPROVER_HITL = "hitl";
    public static final String APPROVER_POLICY = "policy";
    public static final String APPROVER_NONE = "none";
    public static final String APPROVER_MENTION = "mention";

    public static final String OUTCOME_ALLOW = "allow";
    public static final String OUTCOME_DENY = "deny";
    public static final String OUTCOME_ERROR = "error";

    private static final ObjectMapper mapper = new ObjectMapper();
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.ROOT);
    private static final int MAX_FIELD_CHARS = 1000;

    private final Path auditDir;
    private final Object writeLock = new Object();

    public AuditLog() {
        this(defaultAuditDir());
    }

    public AuditLog(Path auditDir) {
        this.auditDir = auditDir;
    }

    public Path getAuditDir() {
        return auditDir;
    }

    public void record(AuditEntry entry) {
        if (entry == null) return;
        boolean safe = Boolean.getBoolean(EVAL_SAFE_PROPERTY);
        if (safe) entry = safeEvalEntry(entry);
        try {
            synchronized (writeLock) {
                Files.createDirectories(auditDir);
                Path file = todayFile();
                String json = mapper.writeValueAsString(entry);
                Files.writeString(file, json + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (IOException e) {
            if (safe) throw new IllegalStateException("eval audit write failed");
            // 生产默认仍保持审计失败不影响主流程。
            System.err.println("⚠️ 审计日志写入失败: " + e.getMessage());
        }
    }

    private static AuditEntry safeEvalEntry(AuditEntry entry) {
        return new AuditEntry(Instant.now().toString(),
                safeValue(entry.tool(), java.util.Set.of("read_file", "list_dir", "glob_files",
                        "write_file", "execute_command", "create_project", "search_code",
                        "grep_code", "web_search", "web_fetch", "revert_turn"), "unrecognized"),
                "[capture disabled]",
                safeValue(entry.outcome(), java.util.Set.of("allow", "deny", "error"), "unknown"),
                entry.reason() == null ? null : "eval audit payload capture disabled",
                safeValue(entry.approver(), java.util.Set.of("hitl", "policy", "none", "mention"), "unknown"),
                Math.max(0, entry.durationMs()), null,
                safeValue(entry.role(), java.util.Set.of("PLANNER", "WORKER", "REVIEWER", "PR_REVIEWER",
                        "planner", "worker", "reviewer", "pr_reviewer"), "unknown"),
                safeValue(entry.permissionLevel(), java.util.Set.of("read-only", "write",
                        "browser-sensitive", "external-side-effect"), "unknown"));
    }

    private static String safeValue(String value, java.util.Set<String> allowed, String fallback) {
        return value == null ? null : allowed.contains(value) ? value : fallback;
    }

    /**
     * 读取今天审计文件最近 n 条记录，按写入顺序返回（最新的在末尾）。
     */
    public List<AuditEntry> readRecent(int n) {
        if (n <= 0) return List.of();
        Path file = todayFile();
        if (!Files.exists(file)) return List.of();

        try {
            List<String> lines = Files.readAllLines(file);
            int from = Math.max(0, lines.size() - n);
            List<AuditEntry> entries = new ArrayList<>();
            for (int i = from; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.isBlank()) continue;
                try {
                    entries.add(mapper.readValue(line, new TypeReference<AuditEntry>() {}));
                } catch (Exception ignored) {
                    // 单行格式错误跳过，不影响其他记录
                }
            }
            return entries;
        } catch (IOException e) {
            return List.of();
        }
    }

    private Path todayFile() {
        return auditDir.resolve("audit-" + LocalDate.now().format(DATE_FMT) + ".jsonl");
    }

    private static Path defaultAuditDir() {
        String prop = System.getProperty("paicli.audit.dir");
        if (prop != null && !prop.isBlank()) {
            return Path.of(prop);
        }
        String env = System.getenv("PAICLI_AUDIT_DIR");
        if (env != null && !env.isBlank()) {
            return Path.of(env);
        }
        return Path.of(System.getProperty("user.home"), ".paicli", "audit");
    }

    private static String truncate(String s) {
        if (s == null) return null;
        String sanitized = sanitize(s);
        return sanitized.length() <= MAX_FIELD_CHARS ? sanitized : sanitized.substring(0, MAX_FIELD_CHARS) + "...(truncated)";
    }

    static String sanitize(String s) {
        if (s == null) return null;
        String sanitized = s.replaceAll("(?i)Bearer\\s+[^\\s\"'}]+", "Bearer ***");
        sanitized = sanitized.replaceAll(
                "(?i)(\"?(?:token|key|password|secret|authorization)\"?\\s*[:=]\\s*\")([^\"]+)(\")",
                "$1***$3");
        sanitized = sanitized.replaceAll(
                "(?i)(\\b(?:token|key|password|secret|authorization)\\b\\s*[:=]\\s*)([^\\s,}]+)",
                "$1***");
        return sanitized;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AuditEntry(
            String timestamp,
            String tool,
            String args,
            String outcome,
            String reason,
            String approver,
            long durationMs,
            BrowserAuditMetadata metadata,
            String role,
            String permissionLevel
    ) {
        public static AuditEntry allow(String tool, String args, long durationMs) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_ALLOW, null, APPROVER_NONE, durationMs, null, null, null);
        }

        public static AuditEntry allow(String tool, String args, long durationMs, BrowserAuditMetadata metadata) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_ALLOW, null, APPROVER_NONE, durationMs, metadata, null, null);
        }

        public static AuditEntry allow(String tool, String args, long durationMs,
                                       BrowserAuditMetadata metadata, String role, String permissionLevel) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_ALLOW, null, APPROVER_NONE, durationMs, metadata, normalizeBlank(role),
                    normalizeBlank(permissionLevel));
        }

        public static AuditEntry allowByMention(String tool, String args, long durationMs) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_ALLOW, null, APPROVER_MENTION, durationMs, null, null, null);
        }

        public static AuditEntry denyByHitl(String tool, String args, String reason, long durationMs) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_DENY, reason, APPROVER_HITL, durationMs, null, null, null);
        }

        public static AuditEntry denyByHitl(String tool, String args, String reason, long durationMs,
                                            String role, String permissionLevel) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_DENY, reason, APPROVER_HITL, durationMs, null, normalizeBlank(role),
                    normalizeBlank(permissionLevel));
        }

        public static AuditEntry denyByPolicy(String tool, String args, String reason, long durationMs) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_DENY, reason, APPROVER_POLICY, durationMs, null, null, null);
        }

        public static AuditEntry denyByPolicy(String tool, String args, String reason, long durationMs,
                                              BrowserAuditMetadata metadata) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_DENY, reason, APPROVER_POLICY, durationMs, metadata, null, null);
        }

        public static AuditEntry denyByPolicy(String tool, String args, String reason, long durationMs,
                                              BrowserAuditMetadata metadata, String role, String permissionLevel) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_DENY, reason, APPROVER_POLICY, durationMs, metadata, normalizeBlank(role),
                    normalizeBlank(permissionLevel));
        }

        public static AuditEntry error(String tool, String args, String reason, long durationMs) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_ERROR, reason, APPROVER_NONE, durationMs, null, null, null);
        }

        public static AuditEntry error(String tool, String args, String reason, long durationMs,
                                       BrowserAuditMetadata metadata) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_ERROR, reason, APPROVER_NONE, durationMs, metadata, null, null);
        }

        public static AuditEntry error(String tool, String args, String reason, long durationMs,
                                       BrowserAuditMetadata metadata, String role, String permissionLevel) {
            return new AuditEntry(Instant.now().toString(), tool, truncate(args),
                    OUTCOME_ERROR, reason, APPROVER_NONE, durationMs, metadata, normalizeBlank(role),
                    normalizeBlank(permissionLevel));
        }
    }

    private static String normalizeBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
