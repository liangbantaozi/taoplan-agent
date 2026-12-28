package com.paicli.review;

import java.util.List;
import java.util.Objects;

/**
 * 收集到的待审 Diff 与元数据。
 */
public record ReviewDiffBundle(
        ReviewOptions.Mode mode,
        String sourceDescription,
        List<String> changedFiles,
        String diffText,
        boolean truncated,
        int totalRawBytes,
        List<String> skippedPaths
) {
    public ReviewDiffBundle {
        Objects.requireNonNull(mode, "mode");
        sourceDescription = sourceDescription == null ? "" : sourceDescription;
        changedFiles = changedFiles == null ? List.of() : List.copyOf(changedFiles);
        diffText = diffText == null ? "" : diffText;
        totalRawBytes = Math.max(0, totalRawBytes);
        skippedPaths = skippedPaths == null ? List.of() : List.copyOf(skippedPaths);
    }

    public boolean isEmpty() {
        return diffText.isBlank() && changedFiles.isEmpty();
    }
}
