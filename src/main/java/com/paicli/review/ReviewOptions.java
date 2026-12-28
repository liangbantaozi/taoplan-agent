package com.paicli.review;

import com.paicli.policy.PathGuard;
import com.paicli.policy.PolicyException;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * `/review` 命令的解析后参数模型。
 */
public record ReviewOptions(
        Mode mode,
        String baseRef,
        String headRef,
        String patchPath,
        String focusPrompt
) {
    public enum Mode {
        WORKING_TREE,
        STAGED,
        BASE_REF,
        PATCH_FILE
    }

    private static final Pattern SAFE_GIT_REF = Pattern.compile("^[A-Za-z0-9._/~^][A-Za-z0-9._/~^-]*$");

    public ReviewOptions {
        Objects.requireNonNull(mode, "mode");
        focusPrompt = focusPrompt == null ? "" : focusPrompt.trim();
    }

    public static ReviewOptions workingTree(String focusPrompt) {
        return new ReviewOptions(Mode.WORKING_TREE, null, null, null, focusPrompt);
    }

    public static ReviewOptions staged(String focusPrompt) {
        return new ReviewOptions(Mode.STAGED, null, null, null, focusPrompt);
    }

    public static ReviewOptions baseRef(String baseRef, String headRef, String focusPrompt) {
        validateGitRef(baseRef, "base ref");
        String effectiveHead = (headRef == null || headRef.isBlank()) ? "HEAD" : headRef.trim();
        validateGitRef(effectiveHead, "head ref");
        return new ReviewOptions(Mode.BASE_REF, baseRef.trim(), effectiveHead, null, focusPrompt);
    }

    public static ReviewOptions patchFile(String patchPath, Path projectRoot, String focusPrompt) {
        String normalized = validatePatchPath(patchPath, projectRoot);
        return new ReviewOptions(Mode.PATCH_FILE, null, null, normalized, focusPrompt);
    }

    public static ReviewOptions parse(String rawPayload) {
        return parse(rawPayload, null);
    }

    public static ReviewOptions parse(String rawPayload, Path projectRoot) {
        if (rawPayload == null || rawPayload.isBlank()) {
            return workingTree("");
        }

        List<Token> tokens = tokenize(rawPayload);
        if (tokens.isEmpty()) {
            return workingTree("");
        }

        Mode mode = null;
        String baseRef = null;
        String headRef = null;
        String patchPath = null;
        int index = 0;

        while (index < tokens.size()) {
            Token current = tokens.get(index);
            String value = current.value();

            if ("--staged".equals(value)) {
                ensureModeUnset(mode, "--staged");
                mode = Mode.STAGED;
                index++;
                continue;
            }
            if ("--base".equals(value)) {
                ensureModeUnset(mode, "--base");
                if (index + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("参数 --base 缺少 Git ref，例如: /review --base main");
                }
                String refArg = tokens.get(index + 1).value();
                String[] refs = parseBaseArg(refArg);
                baseRef = refs[0];
                headRef = refs[1];
                mode = Mode.BASE_REF;
                index += 2;
                continue;
            }
            if ("--patch".equals(value)) {
                ensureModeUnset(mode, "--patch");
                if (index + 1 >= tokens.size()) {
                    throw new IllegalArgumentException("参数 --patch 缺少相对路径，例如: /review --patch changes.diff");
                }
                patchPath = validatePatchPath(tokens.get(index + 1).value(), projectRoot);
                mode = Mode.PATCH_FILE;
                index += 2;
                continue;
            }
            if (value.startsWith("--") || (value.startsWith("-") && value.length() > 1)) {
                throw new IllegalArgumentException("未知审查选项: " + value
                        + "（支持 --staged、--base <ref>、<base>...<head>、--patch <relative-path>）");
            }
            if (mode == null && value.contains("...")) {
                String[] refs = parseTripleDotRange(value);
                baseRef = refs[0];
                headRef = refs[1];
                mode = Mode.BASE_REF;
                index++;
                continue;
            }
            break;
        }

        String focusPrompt = "";
        if (index < tokens.size()) {
            focusPrompt = rawPayload.substring(tokens.get(index).startOffset()).trim();
        }

        if (mode == null) {
            return workingTree(focusPrompt);
        }
        return switch (mode) {
            case WORKING_TREE -> workingTree(focusPrompt);
            case STAGED -> staged(focusPrompt);
            case BASE_REF -> new ReviewOptions(Mode.BASE_REF, baseRef, headRef, null, focusPrompt);
            case PATCH_FILE -> new ReviewOptions(Mode.PATCH_FILE, null, null, patchPath, focusPrompt);
        };
    }

    private static void ensureModeUnset(Mode existing, String flag) {
        if (existing != null) {
            throw new IllegalArgumentException("审查范围选项冲突，不能重复或混用 " + flag);
        }
    }

    private static String[] parseBaseArg(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("Git ref 不能为空");
        }
        if (raw.contains("...")) {
            return parseTripleDotRange(raw);
        }
        validateGitRef(raw, "base ref");
        return new String[]{raw.trim(), "HEAD"};
    }

    private static String[] parseTripleDotRange(String raw) {
        int sep = raw.indexOf("...");
        if (sep <= 0 || sep + 3 >= raw.length() || raw.indexOf("...", sep + 3) >= 0) {
            throw new IllegalArgumentException("无效的分支范围语法: " + raw + "（应为 <base>...<head>）");
        }
        String base = raw.substring(0, sep);
        String head = raw.substring(sep + 3);
        validateGitRef(base, "base ref");
        validateGitRef(head, "head ref");
        return new String[]{base, head};
    }

    static void validateGitRef(String ref, String label) {
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException(label + " 不能为空");
        }
        String trimmed = ref.trim();
        if (trimmed.startsWith("-")) {
            throw new IllegalArgumentException("非法的 " + label + "（禁止以 '-' 开头）: " + trimmed);
        }
        if (trimmed.contains("..")
                || trimmed.contains("@{")
                || trimmed.contains("//")
                || trimmed.endsWith("/")
                || trimmed.endsWith(".")
                || trimmed.toLowerCase(Locale.ROOT).endsWith(".lock")
                || !SAFE_GIT_REF.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("非法的 " + label + ": " + trimmed);
        }
    }

    static String validatePatchPath(String rawPath, Path projectRoot) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("补丁文件路径不能为空");
        }
        String trimmed = rawPath.trim();
        String normalized = trimmed.replace('\\', '/');
        if (normalized.startsWith("/") || normalized.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("--patch 只允许项目根内的相对路径");
        }
        Path parsed;
        try {
            parsed = Path.of(normalized);
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("--patch 路径包含非法字符");
        }
        if (parsed.isAbsolute()) {
            throw new IllegalArgumentException("--patch 只允许项目根内的相对路径");
        }
        for (String segment : normalized.split("/")) {
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("--patch 路径禁止包含 '..' 越界段");
            }
        }
        String cleanRelative = normalized.startsWith("./") ? normalized.substring(2) : normalized;
        if (ReviewPathPolicy.isSensitiveOrIgnoredPath(cleanRelative)) {
            throw new IllegalArgumentException("--patch 不允许读取敏感或忽略路径");
        }
        if (projectRoot != null) {
            try {
                PathGuard guard = new PathGuard(projectRoot.toString());
                Path resolved = guard.resolveSafe(cleanRelative);
                if (ReviewPathPolicy.isSensitiveOrIgnoredPath(guard.getRootPath().relativize(resolved).toString())) {
                    throw new IllegalArgumentException("--patch 不允许读取敏感或忽略路径");
                }
            } catch (PolicyException | InvalidPathException e) {
                throw new IllegalArgumentException("--patch 路径越界或非法");
            }
        }
        return cleanRelative;
    }

    private record Token(String value, int startOffset) {
    }

    private static List<Token> tokenize(String raw) {
        List<Token> tokens = new ArrayList<>();
        int i = 0;
        int len = raw.length();
        while (i < len) {
            while (i < len && Character.isWhitespace(raw.charAt(i))) {
                i++;
            }
            if (i >= len) {
                break;
            }
            int start = i;
            char first = raw.charAt(i);
            if (first == '"' || first == '\'') {
                char quote = first;
                i++;
                StringBuilder sb = new StringBuilder();
                while (i < len && raw.charAt(i) != quote) {
                    sb.append(raw.charAt(i));
                    i++;
                }
                if (i < len && raw.charAt(i) == quote) {
                    i++;
                }
                tokens.add(new Token(sb.toString(), start));
            } else {
                while (i < len && !Character.isWhitespace(raw.charAt(i))) {
                    i++;
                }
                tokens.add(new Token(raw.substring(start, i), start));
            }
        }
        return tokens;
    }
}
