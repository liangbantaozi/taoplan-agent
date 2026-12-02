package com.paicli.review;

import com.paicli.policy.PolicyException;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;

/** 审查 diff 与取证工具共用的路径过滤策略。 */
public final class ReviewPathPolicy {
    private static final Set<String> IGNORED_DIRS = Set.of(
            ".git", ".paicli", "target", ".home", ".m2", "tmp", "backups"
    );
    private static final String DENIED = "审查路径不可访问";

    private ReviewPathPolicy() {}

    public static boolean isSensitiveOrIgnoredPath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return false;
        }
        for (String segment : relativePath.replace('\\', '/').split("/")) {
            String name = segment.toLowerCase(Locale.ROOT);
            if (IGNORED_DIRS.contains(name) || name.startsWith(".env")) {
                return true;
            }
        }
        return false;
    }

    /** 仅返回项目内已存在且可审查的真实目标，拒绝消息不回显输入。 */
    public static Path resolveAllowed(Path projectRoot, String input) {
        if (input == null || input.isBlank()) {
            throw new PolicyException(DENIED);
        }
        try {
            Path root = projectRoot.toRealPath();
            Path raw = Path.of(input);
            for (Path segment : raw) {
                if ("..".equals(segment.toString())) {
                    throw new PolicyException(DENIED);
                }
            }
            Path target = resolveEntry(root, root.resolve(raw).normalize());
            if (target != null) {
                return target;
            }
        } catch (IOException | InvalidPathException | SecurityException e) {
            throw new PolicyException(DENIED);
        }
        throw new PolicyException(DENIED);
    }

    /** 遍历时检查已规范化的项目根及其绝对条目。 */
    public static Path resolveEntry(Path projectRoot, Path entry) {
        if (!isInsideAllowed(projectRoot, entry)) {
            return null;
        }
        try {
            Path target = entry.toRealPath();
            return isInsideAllowed(projectRoot, target) ? target : null;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    private static boolean isInsideAllowed(Path root, Path entry) {
        return entry.startsWith(root) && !isSensitiveOrIgnoredPath(root.relativize(entry).toString());
    }
}
