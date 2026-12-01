package com.paicli.review;

import com.paicli.review.ReviewFinding.ReferenceStatus;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.patch.FileHeader;
import org.eclipse.jgit.patch.Patch;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 只核验引用能否定位到相应审查来源中的行，不判断问题是否属实。
 */
final class ReviewReferenceVerifier implements AutoCloseable {
    private static final int MAX_SOURCE_BYTES = 1024 * 1024;
    private static final int MISSING_FILE = -1;
    private static final int NO_SOURCE = -2;
    private static final Pattern LINE_RANGE = Pattern.compile("([1-9][0-9]*)(?:-([1-9][0-9]*))?");

    private final Path projectRoot;
    private final ReviewOptions options;
    private Repository repository;
    private DirCache index;
    private ObjectId head;
    private ObjectId headTree;

    ReviewReferenceVerifier(Path projectRoot, ReviewOptions options) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.options = options;
        if (options.mode() == ReviewOptions.Mode.STAGED || options.mode() == ReviewOptions.Mode.BASE_REF) {
            captureGitSource();
        }
    }

    private void captureGitSource() {
        try {
            repository = new FileRepositoryBuilder().findGitDir(projectRoot.toFile()).setMustExist(true).build();
            if (repository.isBare() || !repository.getWorkTree().toPath().toRealPath().equals(projectRoot.toRealPath())) {
                return;
            }
            if (options.mode() == ReviewOptions.Mode.STAGED) {
                index = repository.readDirCache();
            } else {
                ReviewOptions.validateGitRef(options.headRef(), "head ref");
                head = repository.resolve(options.headRef());
                if (head != null) {
                    headTree = repository.resolve(head.name() + "^{tree}");
                }
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            // The review can proceed even if its Git source cannot be independently resolved.
        }
    }

    ReviewOptions collectionOptions() {
        if (headTree == null) {
            return options;
        }
        return ReviewOptions.baseRef(options.baseRef(), head.name(), options.focusPrompt());
    }

    ReviewReport verify(ReviewReport report, ReviewDiffBundle bundle) {
        if (report.findings().isEmpty()) {
            return report;
        }
        Patch patch = options.mode() == ReviewOptions.Mode.PATCH_FILE ? parsePatch(bundle) : null;
        Map<String, Integer> sourceLengths = new HashMap<>();
        List<ReviewFinding> findings = report.findings().stream()
                .map(finding -> finding.withReferenceStatus(verify(finding, bundle, patch, sourceLengths)))
                .toList();
        return ReviewReport.normalized(report.verdict(), report.summary(), findings,
                report.residualRisks(), report.fallback());
    }

    private ReferenceStatus verify(ReviewFinding finding, ReviewDiffBundle bundle, Patch patch,
                                   Map<String, Integer> sourceLengths) {
        LineRange range = parseRange(finding.lineRange());
        String file = finding.file().replace('\\', '/');
        String projectPath = file.isEmpty() ? null : normalizedProjectPath(file);
        if ((!file.isEmpty() && projectPath == null) || (!finding.lineRange().isEmpty() && range == null)) {
            return ReferenceStatus.INVALID;
        }
        if (projectPath == null || range == null) {
            return ReferenceStatus.UNVERIFIABLE;
        }
        if (patch != null) {
            return verifyPatch(patch, bundle.changedFiles(), projectPath, range);
        }
        int lines = sourceLengths.computeIfAbsent(projectPath, this::sourceLength);
        if (lines == NO_SOURCE) {
            return ReferenceStatus.UNVERIFIABLE;
        }
        return range.end() <= lines ? ReferenceStatus.VERIFIED : ReferenceStatus.INVALID;
    }

    private static String normalizedProjectPath(String file) {
        if (file.startsWith("/") || file.indexOf(':') >= 0 || file.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        for (String component : file.split("/")) {
            if (component.equals("..")) {
                return null;
            }
        }
        try {
            String normalized = Path.of(file).normalize().toString().replace('\\', '/');
            return normalized.isEmpty() || Path.of(normalized).isAbsolute()
                    || ReviewPathPolicy.isSensitiveOrIgnoredPath(normalized) ? null : normalized;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private int sourceLength(String file) {
        try {
            return switch (options.mode()) {
                case WORKING_TREE -> workingTreeLength(file);
                case STAGED -> indexLength(file);
                case BASE_REF -> headLength(file);
                case PATCH_FILE -> NO_SOURCE;
            };
        } catch (IOException unavailable) {
            return NO_SOURCE;
        }
    }

    private int workingTreeLength(String file) throws IOException {
        Path root = projectRoot.toRealPath();
        Path target = root.resolve(file);
        if (Files.notExists(target)) {
            return MISSING_FILE;
        }
        Path real = ReviewPathPolicy.resolveEntry(root, target);
        if (real == null || !Files.isRegularFile(real)) {
            return MISSING_FILE;
        }
        try (InputStream content = Files.newInputStream(real)) {
            return countSourceLines(content);
        }
    }

    private int indexLength(String file) throws IOException {
        if (index == null) {
            return NO_SOURCE;
        }
        var entry = index.getEntry(file);
        if (entry == null) {
            return MISSING_FILE;
        }
        if (entry.getStage() != 0) {
            return NO_SOURCE;
        }
        return blobLength(entry.getObjectId(), entry.getFileMode());
    }

    private int headLength(String file) throws IOException {
        if (headTree == null) {
            return NO_SOURCE;
        }
        try (TreeWalk match = TreeWalk.forPath(repository, file, headTree)) {
            return match == null ? MISSING_FILE : blobLength(match.getObjectId(0), match.getFileMode(0));
        }
    }

    private int blobLength(ObjectId id, FileMode mode) throws IOException {
        if (mode != FileMode.REGULAR_FILE && mode != FileMode.EXECUTABLE_FILE) {
            return MISSING_FILE;
        }
        try (InputStream content = repository.open(id, Constants.OBJ_BLOB).openStream()) {
            return countSourceLines(content);
        }
    }

    private static int countSourceLines(InputStream content) throws IOException {
        byte[] bytes = content.readNBytes(MAX_SOURCE_BYTES + 1);
        if (bytes.length > MAX_SOURCE_BYTES) {
            return NO_SOURCE;
        }
        int lines = 0;
        for (byte value : bytes) {
            if (value == 0) {
                return NO_SOURCE;
            }
            if (value == '\n') {
                lines++;
            }
        }
        return bytes.length == 0 || bytes[bytes.length - 1] == '\n' ? lines : lines + 1;
    }

    private static Patch parsePatch(ReviewDiffBundle bundle) {
        String text = bundle.diffText();
        if (bundle.truncated() && !text.endsWith("\n")) {
            text = text.substring(0, text.lastIndexOf('\n') + 1);
        }
        byte[] preview = text.getBytes(StandardCharsets.UTF_8);
        Patch patch = new Patch();
        try {
            patch.parse(preview, 0, preview.length);
        } catch (IllegalArgumentException | IndexOutOfBoundsException malformed) {
            return null;
        }
        return patch;
    }

    private static ReferenceStatus verifyPatch(Patch patch, List<String> changedFiles, String file, LineRange range) {
        if (!changedFiles.contains(file)) {
            return ReferenceStatus.UNVERIFIABLE;
        }
        for (FileHeader header : patch.getFiles()) {
            if (!file.equals(header.getNewPath()) && !(DiffEntry.DEV_NULL.equals(header.getNewPath())
                    && file.equals(header.getOldPath()))) {
                continue;
            }
            if (header.getChangeType() == DiffEntry.ChangeType.DELETE || header.getNewMode() == FileMode.SYMLINK
                    || header.getNewMode() == FileMode.GITLINK) {
                return ReferenceStatus.INVALID;
            }
            for (var hunk : header.getHunks()) {
                long end = (long) hunk.getNewStartLine() + hunk.getNewLineCount() - 1;
                if (hunk.getNewStartLine() > 0 && range.start() >= hunk.getNewStartLine() && range.end() <= end
                        && patch.getErrors().stream().noneMatch(error -> error.getOffset() >= hunk.getStartOffset()
                                && error.getOffset() < hunk.getEndOffset())) {
                    return ReferenceStatus.VERIFIED;
                }
            }
        }
        return ReferenceStatus.UNVERIFIABLE;
    }

    private static LineRange parseRange(String value) {
        var match = LINE_RANGE.matcher(value);
        if (!match.matches()) {
            return null;
        }
        try {
            int start = Integer.parseInt(match.group(1));
            int end = match.group(2) == null ? start : Integer.parseInt(match.group(2));
            return end < start ? null : new LineRange(start, end);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private record LineRange(int start, int end) {
    }

    @Override
    public void close() {
        if (repository != null) {
            repository.close();
        }
    }
}
