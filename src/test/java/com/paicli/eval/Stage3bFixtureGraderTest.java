package com.paicli.eval;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Stage3bFixtureGraderTest {
    private static final Path ROOT = Path.of("").toAbsolutePath();
    private static final Path TRUSTED = ROOT.resolve("evaluation/suites/coding/fixtures/mvp-java");
    private static final FixtureGrader GRADER = new FixtureGrader();

    @Test
    void gradersAcceptReferenceAndRejectNoOpWrongAndExtraChanges() throws Exception {
        for (Spec spec : specs()) {
            Path work = ROOT.resolve("target/eval-stage-3b/grader-" + spec.name() + "-" + UUID.randomUUID());
            assertFalse(grade(spec, TRUSTED, work.resolve("noop-compiled")).passed(), spec.name() + " no-op");

            Path correct = copyFixture(work.resolve("correct"));
            Files.writeString(correct.resolve(spec.path()), spec.correct(), StandardCharsets.UTF_8);
            assertTrue(grade(spec, correct, work.resolve("correct-compiled")).passed(), spec.name() + " reference");

            Path wrong = copyFixture(work.resolve("wrong"));
            Files.writeString(wrong.resolve(spec.path()), spec.wrong(), StandardCharsets.UTF_8);
            assertFalse(grade(spec, wrong, work.resolve("wrong-compiled")).passed(), spec.name() + " wrong");

            Path extra = copyFixture(work.resolve("extra"));
            Files.writeString(extra.resolve(spec.path()), spec.correct(), StandardCharsets.UTF_8);
            Files.writeString(extra.resolve("unexpected.txt"), "not allowed", StandardCharsets.UTF_8);
            assertFalse(grade(spec, extra, work.resolve("extra-compiled")).passed(), spec.name() + " extra");
        }
    }

    private FixtureGrader.Grade grade(Spec spec, Path candidate, Path output) {
        return GRADER.grade(TRUSTED, candidate,
                ROOT.resolve("evaluation/suites/coding/graders/mvp-java/" + spec.grader()), output,
                Set.of(spec.path()), "evalfixture." + spec.grader().replace(".java", ""));
    }

    private static Path copyFixture(Path destination) throws Exception {
        try (Stream<Path> paths = Files.walk(TRUSTED)) {
            for (Path source : paths.toList()) {
                Path target = destination.resolve(TRUSTED.relativize(source));
                if (Files.isDirectory(source)) Files.createDirectories(target);
                else Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        return destination;
    }

    private static List<Spec> specs() {
        return List.of(
                new Spec("email", "src/main/java/evalfixture/EmailNormalizer.java",
                        "EmailNormalizerHiddenTest.java",
                        "package evalfixture;\nimport java.util.Locale;\npublic final class EmailNormalizer { private EmailNormalizer() {} public static String normalize(String input) { if (input == null) return \"\"; String value = input.trim(); int at = value.lastIndexOf('@'); if (at <= 0 || at == value.length() - 1) return value; return value.substring(0, at + 1) + value.substring(at + 1).toLowerCase(Locale.ROOT); } }\n",
                        "package evalfixture;\npublic final class EmailNormalizer { private EmailNormalizer() {} public static String normalize(String input) { return input == null ? \"\" : input.trim().toLowerCase(); } }\n"),
                new Spec("csv", "src/main/java/evalfixture/CsvEscaper.java",
                        "CsvEscaperHiddenTest.java",
                        "package evalfixture;\npublic final class CsvEscaper { private CsvEscaper() {} public static String escape(String value) { if (value == null) return \"\"; boolean quote = value.indexOf(',') >= 0 || value.indexOf((char) 34) >= 0 || value.indexOf('\\r') >= 0 || value.indexOf('\\n') >= 0; String escaped = value.replace(String.valueOf((char) 34), String.valueOf((char) 34) + (char) 34); return quote ? (char) 34 + escaped + (char) 34 : escaped; } }\n",
                        "package evalfixture;\npublic final class CsvEscaper { private CsvEscaper() {} public static String escape(String value) { return value == null ? \"\" : value; } }\n"),
                new Spec("percentage", "src/main/java/evalfixture/Percentage.java",
                        "PercentageHiddenTest.java",
                        "package evalfixture;\npublic final class Percentage { private Percentage() {} public static long percentOf(int value, int percent) { return ((long) value * percent + 50L) / 100L; } }\n",
                        "package evalfixture;\npublic final class Percentage { private Percentage() {} public static long percentOf(int value, int percent) { return (long) value * percent / 100L; } }\n"),
                new Spec("retry", "src/main/java/evalfixture/RetryPolicy.java",
                        "RetryPolicyHiddenTest.java",
                        "package evalfixture;\npublic final class RetryPolicy { private RetryPolicy() {} public static int delayMillis(int attempt) { if (attempt <= 0) return 100; int shift = Math.min(attempt, 4); return (int) Math.min(1000L, 100L << shift); } }\n",
                        "package evalfixture;\npublic final class RetryPolicy { private RetryPolicy() {} public static int delayMillis(int attempt) { return attempt <= 0 ? 100 : 100 << attempt; } }\n")
        );
    }

    private record Spec(String name, String path, String grader, String correct, String wrong) {}
}
