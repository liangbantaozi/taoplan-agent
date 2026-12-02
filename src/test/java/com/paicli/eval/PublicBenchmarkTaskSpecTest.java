package com.paicli.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class PublicBenchmarkTaskSpecTest {
    @TempDir Path temp;
    static final ObjectMapper JSON = new ObjectMapper();

    @Test void javaParserPartialClassCannotPass() {
        var spec = synthetic(PublicBenchmarkTaskSpec.catalog().get(1), "NodeTest", "NodePositionTest");
        String partial = xmlReport("com.github.javaparser.ast.NodeTest", "findNodeByRange", "pass")
                + xmlReport("com.github.javaparser.ast.NodePositionTest", "packageProtectedClassShouldHavePositionSet", "pass");
        assertFalse(spec.grade(partial, 0, false).complete(), "two real methods cannot stand in for 25 methods");
    }

    @Test void catalogPinsFiveIdentitiesButNewTasksCannotRunWithoutPreparation() throws Exception {
        assertEquals(5, PublicBenchmarkTaskSpec.catalog().size());
        for (var id : PublicBenchmarkTaskSpec.catalog()) {
            Path task = Files.createDirectory(temp.resolve(id.id()));
            writeIdentity(task, id);
            if (id.id().equals("google__gson-2479")) assertEquals(id, PublicBenchmarkTaskSpec.load(task).identity());
            else assertTrue(assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkTaskSpec.load(task))
                    .getMessage().contains("pending preparation"));
        }
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkTaskSpec.identity("unknown"));
    }

    @Test void preparationBindsIdentityMetadataHashAndReviewedScope() throws Exception {
        Path task = prepared(temp.resolve("task"), PublicBenchmarkTaskSpec.catalog().get(1));
        var spec = PublicBenchmarkTaskSpec.load(task);
        assertEquals("src/main/java/Fixture.java", spec.smokeSource()); // Synthetic fixture, not a claimed upstream path.
        assertThrows(Exception.class, () -> spec.requireAgentControls("sha256:" + "a".repeat(64)));
        Files.writeString(task.resolve("tests.json"), "{}");
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkTaskSpec.load(task));
        Files.writeString(task.resolve("task.yaml"), "instance_id: javaparser__javaparser-4538\nbase_commit: " + "0".repeat(40) + "\nrepo: javaparser/javaparser\n");
        assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkTaskSpec.load(task));
    }

    @Test void scopeRejectsCrossRepositoryTraversalTestsAndBuildFiles() {
        var pilot = PublicBenchmarkTaskSpec.pilot();
        for (String path : List.of("../gson/src/main/java/X.java", "gson/src/main/java/../X.java",
                "gson/src/test/X.java", "src/main/java/X.java", "gson/src/main/java/.git/X.java",
                "gson/src/main/java/pom.xml", "D:/x.java", "gson/src/main/java/tests/X.java")) {
            assertThrows(IllegalArgumentException.class, () -> PublicBenchmarkRunner.validateCandidatePath(path, pilot), path);
        }
    }

    @Test void mavenMethodIdentityCannotBeReplacedByDuplicateAggregateOrAnotherTest() {
        var spec = PublicBenchmarkTaskSpec.pilot();
        assertTrue(spec.grade(pilotReports(false), 0, false).passed());
        assertTrue(spec.grade(pilotReports(true), 1, true).passed());
        assertFalse(spec.grade(pilotReports(true), 1, false).passed());
        assertFalse(spec.grade(pilotReports(false), 0, true).passed());
        assertFalse(spec.grade(pilotReports(false), 1, false).passed());
        assertFalse(spec.grade("BUILD SUCCESS\nTests run: 3, Failures: 0\n", 0, false).complete());
        assertFalse(spec.grade(pilotReports(false) + pilotReports(false), 0, false).complete());
        String missing = xmlReport("com.google.gson.GsonBuilderTest", "testModificationAfterCreate", "pass");
        assertFalse(spec.grade(missing.repeat(3), 0, false).complete());
        assertFalse(spec.grade(pilotReports(false).replace("TAOPLAN_JUNIT", "not-a-report"), 0, false).passed());
    }

    @Test void skippedAndMalformedXmlAreNotPassAndExternalEntitiesAreRejected() {
        var spec = synthetic(PublicBenchmarkTaskSpec.catalog().get(1), "NodeTest", "NodePositionTest");
        assertFalse(spec.grade(xmlReport("p.NodeTest", "one", "skip") + xmlReport("p.NodePositionTest", "two", "pass"), 0, false).complete());
        assertFalse(spec.grade("TAOPLAN_JUNIT !!!\n", 0, false).complete());
        String xml = "<!DOCTYPE x [<!ENTITY x SYSTEM 'file:///unreadable'>]><testsuite><testcase classname='p.NodeTest' name='one'>&x;</testcase></testsuite>";
        assertFalse(spec.grade(encoded(xml), 0, false).complete());
    }

    @Test void mavenClassAndShortClassMethodSelectorsUseActualCases() {
        var id = PublicBenchmarkTaskSpec.catalog().get(1);
        var classes = synthetic(id, "NodeTest", "NodePositionTest");
        assertTrue(classes.testScript().contains("./mvnw -o install -B -pl 'javaparser-core-testing' -DskipTests -am || exit 23;"));
        assertFalse(classes.testScript().contains(" clean "));
        assertTrue(classes.testScript().contains("javaparser-core-testing/target/surefire-reports"));
        assertTrue(classes.testScript().contains("[ \"$f\" -nt '"));
        assertFalse(classes.testScript().contains("-Dsurefire.reportsDirectory="));
        String output = xmlReport("com.example.NodeTest", "one", "pass")
                + xmlReport("com.example.NodeTest", "two", "pass")
                + xmlReport("com.example.NodePositionTest", "one", "pass");
        assertFalse(classes.grade(output, 0, false).complete());
        assertTrue(classes.grade(javaParserReports(false), 0, false).passed());
        var methods = synthetic(id, "NodeTest#one", "NodePositionTest#one");
        assertTrue(methods.grade(output, 0, false).passed());
        assertFalse(classes.grade(output + xmlReport("com.example.NodeTest", "three", "fail"), 1, false).passed());
    }

    @Test void antAndGradleMatchParameterizedAndMethodIdentitiesWithoutCountingSummaries() {
        var ant = synthetic(PublicBenchmarkTaskSpec.catalog().get(2), "javac-HelperInMethod.java(lombok.transform.TestWithDelombok)",
                "javac-HelperInInitializationBlock.java(lombok.transform.TestWithDelombok)");
        String output = xmlReport("lombok.transform.TestWithDelombok", "javac-HelperInMethod.java", "fail")
                + xmlReport("lombok.transform.TestWithDelombok", "javac-HelperInInitializationBlock.java", "pass");
        assertTrue(ant.grade(output, 1, true).passed());
        var gradle = synthetic(PublicBenchmarkTaskSpec.catalog().get(4), "p.SwitchTest > race", "p.SwitchTest > normal");
        assertTrue(gradle.grade(xmlReport("p.SwitchTest", "race", "pass") + xmlReport("p.SwitchTest", "normal", "pass"), 0, false).passed());
        assertFalse(gradle.grade("p.SwitchTest > race PASSED\nBUILD SUCCESS\n", 0, false).complete());
        String antScript = ant.testScript();
        var encoded = java.util.regex.Pattern.compile("printf '%s' '([A-Za-z0-9+/=]+)' \\| base64 -d").matcher(antScript);
        assertTrue(encoded.find());
        String antXml = new String(java.util.Base64.getDecoder().decode(encoded.group(1)), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(antXml.contains("<formatter type=\"xml\"/>"));
        assertTrue(antXml.contains("<test name=\"lombok.transform.TestWithDelombok\""));
        assertFalse(antScript.contains("<project"));
        assertTrue(gradle.testScript().contains("--offline --no-daemon --rerun-tasks"));
        assertFalse(gradle.testScript().contains("rm "));
    }

    @Test void mavenClassSelectorIncludesFailuresInNestedJunitClasses() {
        var classes = synthetic(PublicBenchmarkTaskSpec.catalog().get(1), "NodeTest", "NodePositionTest");
        String output = javaParserReports(true);
        assertTrue(classes.grade(output, 1, true).passed());
        assertFalse(classes.grade(output, 0, false).passed());
        assertFalse(classes.grade(xmlReport("other.NotNodeTest", "broken", "fail")
                + xmlReport("p.NodePositionTest", "position", "pass"), 1, true).complete());
    }

    @Test void frozenJavaParserClassesRequireEveryMethodAndNestedClassExactlyOnce() {
        var classes = synthetic(PublicBenchmarkTaskSpec.catalog().get(1), "NodeTest", "NodePositionTest");
        var qualified = synthetic(PublicBenchmarkTaskSpec.catalog().get(1),
                "com.github.javaparser.ast.NodeTest", "com.github.javaparser.ast.NodePositionTest");
        assertTrue(qualified.grade(javaParserReports(false), 0, false).passed());
        for (String id : javaParserTestIds()) {
            String[] parts = id.split("#");
            String report = xmlReport(parts[0], parts[1], "pass");
            String full = javaParserReports(false);
            assertFalse(classes.grade(full.replace(report, ""), 0, false).complete(), "missing " + id);
            assertFalse(classes.grade(full + report, 0, false).complete(), "duplicate " + id);
            assertFalse(classes.grade(full.replace(report, xmlReport(parts[0], parts[1], "skip")), 0, false).complete(), "skipped " + id);
            assertFalse(classes.grade(full.replace(report, xmlReport(parts[0], "forgedMethod", "pass")), 0, false).complete(), "forged " + id);
        }
        String withoutNested = javaParserTestIds().stream().filter(id -> !id.contains("$"))
                .map(id -> { String[] p = id.split("#"); return xmlReport(p[0], p[1], "pass"); })
                .collect(java.util.stream.Collectors.joining());
        assertFalse(classes.grade(withoutNested, 0, false).complete());
        String wrongPackage = javaParserTestIds().stream().map(id -> {
            String[] p = id.split("#"); return xmlReport(p[0].replace("com.github.javaparser.ast.", "wrong.package."), p[1], "pass");
        }).collect(java.util.stream.Collectors.joining());
        assertFalse(classes.grade(wrongPackage, 0, false).complete());
        assertFalse(classes.grade(javaParserReports(false) + xmlReport("unknown.OtherTest", "extra", "pass"), 0, false).complete());
        assertFalse(classes.grade(javaParserReports(false) + xmlReport("com.github.javaparser.ast.NodeTest$UnknownNested", "extra", "pass"), 0, false).complete());
        assertFalse(synthetic(PublicBenchmarkTaskSpec.catalog().get(1), "UnknownTest", "NodePositionTest")
                .grade(xmlReport("p.UnknownTest", "one", "fail") + javaParserReports(false), 1, true).complete());
    }

    @Test void missingFailingNestedMethodCannotTurnBaselineIntoValidControl() {
        var classes = synthetic(PublicBenchmarkTaskSpec.catalog().get(1), "NodeTest", "NodePositionTest");
        String failed = xmlReport("com.github.javaparser.ast.NodeTest$PostOrderIteratorTest", "rootHasChild", "fail");
        assertTrue(classes.grade(javaParserReports(true), 1, true).passed());
        assertFalse(classes.grade(javaParserReports(true).replace(failed, ""), 1, true).complete());
    }

    @Test void methodSelectorsKeepSingleMethodAndNestedExactClassBehavior() {
        var methods = synthetic(PublicBenchmarkTaskSpec.catalog().get(1),
                "NodeTest$PostOrderIteratorTest#rootHasChild", "NodePositionTest#packageProtectedClassShouldHavePositionSet");
        String partial = xmlReport("com.github.javaparser.ast.NodeTest$PostOrderIteratorTest", "rootHasChild", "pass")
                + xmlReport("com.github.javaparser.ast.NodePositionTest", "packageProtectedClassShouldHavePositionSet", "pass");
        assertTrue(methods.grade(partial, 0, false).passed());
        String wrongNested = xmlReport("com.github.javaparser.ast.NodeTest$PreOrderIteratorTest", "rootHasChild", "pass")
                + xmlReport("com.github.javaparser.ast.NodePositionTest", "packageProtectedClassShouldHavePositionSet", "pass");
        assertFalse(methods.grade(wrongNested, 0, false).complete());
    }

    @Test void allThreeControlsBindCurrentSpecAndVerifierImage() throws Exception {
        var initial = PublicBenchmarkTaskSpec.load(prepared(temp.resolve("controls"), PublicBenchmarkTaskSpec.catalog().get(1)));
        Path baseline = temp.resolve("baseline.json"), gold = temp.resolve("gold.json"), candidate = temp.resolve("candidate.json");
        var spec = new PublicBenchmarkTaskSpec(initial.identity(), initial.productionRoots(), initial.smokeSource(),
                initial.selectors(), baseline, gold, candidate, initial.testsSha256());
        String imageId = "sha256:" + "a".repeat(64);
        Path image = temp.resolve("image.json");
        JSON.writeValue(image.toFile(), Map.of("imageId", imageId));
        for (var entry : Map.of(baseline, "baseline", gold, "gold", candidate, "mock-candidate").entrySet()) {
            JSON.writeValue(entry.getKey().toFile(), Map.of("taskId", spec.identity().id(), "mode", "public-" + entry.getValue(),
                    "runStatus", "completed", "evalVerdict", "pass", "llmCalls", List.of(), "evidence", List.of(
                            Map.of("type", "imageIdentity", "summary", image.toString()),
                            Map.of("type", "taskSpecFingerprint", "summary", spec.fingerprint()))));
        }
        spec.requireAgentControls(imageId);
        assertThrows(IllegalArgumentException.class, () -> spec.requireAgentControls("sha256:" + "b".repeat(64)));
        var changed = new PublicBenchmarkTaskSpec(spec.identity(), spec.productionRoots(), spec.smokeSource(), spec.selectors(),
                baseline, gold, candidate, "changed-metadata-hash");
        assertThrows(IllegalArgumentException.class, () -> changed.requireAgentControls(imageId));
        Files.writeString(candidate, "{}");
        assertThrows(IllegalArgumentException.class, () -> spec.requireAgentControls(imageId));
    }

    @Test void preparedGsonTaskRequiresAllThreeControlsWhileUnpreparedPilotKeepsLegacyFallback() throws Exception {
        String imageId = "sha256:" + "9".repeat(64);
        Path legacyDir = Files.createDirectory(temp.resolve("gson-legacy"));
        writeIdentity(legacyDir, PublicBenchmarkTaskSpec.catalog().get(0));
        PublicBenchmarkTaskSpec legacySpec = PublicBenchmarkTaskSpec.load(legacyDir);
        assertEquals("legacy-pilot-selectors", legacySpec.testsSha256());
        assertDoesNotThrow(() -> legacySpec.requireAgentControls(imageId));

        Path preparedGsonDir = Files.createDirectories(temp.resolve("gson-prepared"));
        writeIdentity(preparedGsonDir, PublicBenchmarkTaskSpec.catalog().get(0));
        byte[] gsonTests = JSON.writeValueAsBytes(Map.of(
                "FAIL_TO_PASS", List.of(
                        "com.google.gson.GsonBuilderTest#testRegisterTypeAdapterForObjectAndJsonElements",
                        "com.google.gson.GsonBuilderTest#testRegisterTypeHierarchyAdapterJsonElements"),
                "PASS_TO_PASS", List.of(
                        "com.google.gson.GsonBuilderTest#testModificationAfterCreate")));
        Files.write(preparedGsonDir.resolve("tests.json"), gsonTests);
        var prep = new LinkedHashMap<String, Object>();
        prep.put("schemaVersion", "public-task-preparation-v1");
        prep.put("instanceId", "google__gson-2479");
        prep.put("repo", "google/gson");
        prep.put("baseCommit", "4dfae77af3d543bea2782f85a154cc070290f086");
        prep.put("disposition", "accepted-offline-mock");
        prep.put("productionRoots", List.of("gson/src/main/java/"));
        prep.put("smokeSource", "gson/src/main/java/com/google/gson/GsonBuilder.java");
        prep.put("testsSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(gsonTests)));
        prep.put("baselineResult", "");
        prep.put("goldResult", "");
        prep.put("candidateControlResult", "");
        JSON.writeValue(preparedGsonDir.resolve(PublicBenchmarkTaskSpec.PREPARATION_FILE).toFile(), prep);

        PublicBenchmarkTaskSpec unboundGson = PublicBenchmarkTaskSpec.load(preparedGsonDir);
        assertNotEquals("legacy-pilot-selectors", unboundGson.testsSha256());
        assertThrows(IllegalArgumentException.class, () -> unboundGson.requireAgentControls(imageId),
                "Prepared Gson task copy with unbound empty controls must fail closed");
    }

    static PublicBenchmarkTaskSpec synthetic(PublicBenchmarkTaskSpec.Identity id, String fail, String pass) {
        return new PublicBenchmarkTaskSpec(id, List.of("src/main/java/"), "src/main/java/Fixture.java",
                List.of(new PublicBenchmarkTaskSpec.Selector(fail, true), new PublicBenchmarkTaskSpec.Selector(pass, false)),
                null, null, null, "synthetic-only");
    }

    // Independent fixture from pinned source annotations and the reviewed test patch, not grader output.
    static List<String> javaParserTestIds() {
        String[] direct = {"removeOrphanCommentPositiveCase", "removeOrphanCommentNegativeCase",
                "hasJavaDocCommentPositiveCaseWithSetJavaDocComment", "hasJavaDocCommentPositiveCaseWithSetComment",
                "hasJavaDocCommentNegativeCaseNoComment", "hasJavaDocCommentNegativeCaseLineComment",
                "hasJavaDocCommentNegativeCaseBlockComment", "findCompilationUnitOfCommentNode",
                "findCompilationUnitOfOrphanCommentNode", "removeAllOnRequiredProperty",
                "removingTheSecondOfAListOfIdenticalStatementsDoesNotMessUpTheParents", "findNodeByRange"};
        List<String> ids = new ArrayList<>();
        for (String method : direct) ids.add("com.github.javaparser.ast.NodeTest#" + method);
        for (String nested : List.of("PreOrderIteratorTest", "PostOrderIteratorTest")) {
            for (String method : List.of("rootHasNoChild", "rootHasChild", "astHasMultipleLeafs"))
                ids.add("com.github.javaparser.ast.NodeTest$" + nested + "#" + method);
        }
        for (String kind : List.of("Class", "Interface", "Enum", "Annotation", "Field", "Method", "Constructor"))
            ids.add("com.github.javaparser.ast.NodePositionTest#packageProtected" + kind + "ShouldHavePositionSet");
        return List.copyOf(ids);
    }

    static String javaParserReports(boolean baseline) {
        return javaParserTestIds().stream().map(id -> {
            String[] parts = id.split("#");
            return xmlReport(parts[0], parts[1], baseline && id.endsWith("PostOrderIteratorTest#rootHasChild") ? "fail" : "pass");
        }).collect(java.util.stream.Collectors.joining());
    }

    static void writeIdentity(Path task, PublicBenchmarkTaskSpec.Identity id) throws Exception {
        Files.writeString(task.resolve("task.yaml"), "instance_id: " + id.id() + "\nbase_commit: " + id.commit() + "\nrepo: " + id.repo() + "\n");
    }

    static Path prepared(Path task, PublicBenchmarkTaskSpec.Identity id) throws Exception {
        Files.createDirectories(task);
        writeIdentity(task, id);
        byte[] tests = JSON.writeValueAsBytes(Map.of("FAIL_TO_PASS", List.of("NodeTest"), "PASS_TO_PASS", List.of("NodePositionTest")));
        Files.write(task.resolve("tests.json"), tests);
        var root = new LinkedHashMap<String, Object>();
        root.put("schemaVersion", "public-task-preparation-v1"); root.put("instanceId", id.id());
        root.put("repo", id.repo()); root.put("baseCommit", id.commit()); root.put("disposition", "accepted-offline-mock");
        root.put("productionRoots", List.of("src/main/java/")); root.put("smokeSource", "src/main/java/Fixture.java");
        root.put("testsSha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(tests)));
        root.put("baselineResult", ""); root.put("goldResult", ""); root.put("candidateControlResult", "");
        JSON.writeValue(task.resolve(PublicBenchmarkTaskSpec.PREPARATION_FILE).toFile(), root);
        return task;
    }

    static String pilotReports(boolean baseline) {
        return PublicBenchmarkTaskSpec.pilot().selectors().stream().map(s -> {
            String[] parts = s.value().split("#");
            return xmlReport(parts[0], parts[1], baseline && s.failToPass() ? "fail" : "pass");
        }).collect(java.util.stream.Collectors.joining());
    }

    static String xmlReport(String clazz, String method, String status) {
        return encoded("<testsuite><testcase classname='" + clazz + "' name='" + method + "'>"
                + (status.equals("fail") ? "<failure/>" : status.equals("skip") ? "<skipped/>" : "") + "</testcase></testsuite>");
    }
    static String encoded(String xml) {
        return "TAOPLAN_JUNIT " + Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8)) + "\n";
    }
}
