package com.paicli.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.w3c.dom.Element;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

/** Trusted host-side task configuration. Hidden selectors are never serialized to Agent input. */
public record PublicBenchmarkTaskSpec(Identity identity, List<String> productionRoots,
                                      String smokeSource, List<Selector> selectors,
                                      Path baselineResult, Path goldResult, Path candidateControlResult, String testsSha256) {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static final String PREPARATION_FILE = "public-task-preparation.json";
    public enum Build { MAVEN, MAVEN_WRAPPER, ANT, GRADLE }
    public record Identity(String id, String repo, String commit, Build build, String module, int jdk) {}
    public record Selector(String value, boolean failToPass) {}
    public record Grade(int executed, int successful, boolean complete, boolean passed, String reason) {}
    // Frozen from e0eb16b8870fc05c03ab794e502dd76f97422e26 test sources plus the
    // reviewed 4538 test.patch (12 direct + 6 nested NodeTest, 7 NodePositionTest).
    // Never infer expected identities from candidate XML. See the stage9 evidence review.
    private static final Map<String, Set<String>> JAVAPARSER_CLASS_TESTS = Map.of(
            "NodeTest", Set.of(
                    "NodeTest#removeOrphanCommentPositiveCase",
                    "NodeTest#removeOrphanCommentNegativeCase",
                    "NodeTest#hasJavaDocCommentPositiveCaseWithSetJavaDocComment",
                    "NodeTest#hasJavaDocCommentPositiveCaseWithSetComment",
                    "NodeTest#hasJavaDocCommentNegativeCaseNoComment",
                    "NodeTest#hasJavaDocCommentNegativeCaseLineComment",
                    "NodeTest#hasJavaDocCommentNegativeCaseBlockComment",
                    "NodeTest#findCompilationUnitOfCommentNode",
                    "NodeTest#findCompilationUnitOfOrphanCommentNode",
                    "NodeTest#removeAllOnRequiredProperty",
                    "NodeTest#removingTheSecondOfAListOfIdenticalStatementsDoesNotMessUpTheParents",
                    "NodeTest#findNodeByRange",
                    "NodeTest$PreOrderIteratorTest#rootHasNoChild",
                    "NodeTest$PreOrderIteratorTest#rootHasChild",
                    "NodeTest$PreOrderIteratorTest#astHasMultipleLeafs",
                    "NodeTest$PostOrderIteratorTest#rootHasNoChild",
                    "NodeTest$PostOrderIteratorTest#rootHasChild",
                    "NodeTest$PostOrderIteratorTest#astHasMultipleLeafs"),
            "NodePositionTest", Set.of(
                    "NodePositionTest#packageProtectedClassShouldHavePositionSet",
                    "NodePositionTest#packageProtectedInterfaceShouldHavePositionSet",
                    "NodePositionTest#packageProtectedEnumShouldHavePositionSet",
                    "NodePositionTest#packageProtectedAnnotationShouldHavePositionSet",
                    "NodePositionTest#packageProtectedFieldShouldHavePositionSet",
                    "NodePositionTest#packageProtectedMethodShouldHavePositionSet",
                    "NodePositionTest#packageProtectedConstructorShouldHavePositionSet"));
    private static final List<Identity> CATALOG = List.of(
            new Identity("google__gson-2479", "google/gson", "4dfae77af3d543bea2782f85a154cc070290f086", Build.MAVEN, "gson", 11),
            new Identity("javaparser__javaparser-4538", "javaparser/javaparser", "e0eb16b8870fc05c03ab794e502dd76f97422e26", Build.MAVEN_WRAPPER, "javaparser-core-testing", 17),
            new Identity("projectlombok__lombok-3422", "projectlombok/lombok", "dbd6ad41df78e1c1491be60ec0166ceb3bd8bb05", Build.ANT, "", 11),
            new Identity("apache__druid-13704", "apache/druid", "51dfde02840017092486fb75be2b16566aff6a19", Build.MAVEN, "processing", 11),
            new Identity("reactivex__rxjava-7597", "reactivex/rxjava", "13a8d83656940dce0c18e8e0a2a17ac157dd1ddb", Build.GRADLE, "", 11));

    public PublicBenchmarkTaskSpec {
        productionRoots = List.copyOf(productionRoots);
        selectors = List.copyOf(selectors);
        validateSourceScope(productionRoots, smokeSource);
        if (selectors.isEmpty() || selectors.size() > 500) throw new IllegalArgumentException("1..500 selectors required");
        Set<String> seen = new HashSet<>();
        for (Selector selector : selectors) {
            if (!selector.value().matches("[A-Za-z0-9_.$#() >-]{1,300}") || !seen.add(selector.value())) {
                throw new IllegalArgumentException("invalid or duplicate selector");
            }
            selectorKey(identity.build(), selector.value());
        }
    }

    public static List<Identity> catalog() { return CATALOG; }
    public static Identity identity(String id) {
        return CATALOG.stream().filter(s -> s.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unsupported public task: " + id));
    }
    public static PublicBenchmarkTaskSpec pilot() {
        return new PublicBenchmarkTaskSpec(CATALOG.get(0), List.of("gson/src/main/java/"),
                "gson/src/main/java/com/google/gson/GsonBuilder.java", List.of(
                new Selector("com.google.gson.GsonBuilderTest#testRegisterTypeAdapterForObjectAndJsonElements", true),
                new Selector("com.google.gson.GsonBuilderTest#testRegisterTypeHierarchyAdapterJsonElements", true),
                new Selector("com.google.gson.GsonBuilderTest#testModificationAfterCreate", false)), null, null, null, "legacy-pilot-selectors");
    }

    public static PublicBenchmarkTaskSpec load(Path taskDir) throws Exception {
        Identity id = identity(yamlValue(taskDir.resolve("task.yaml"), "instance_id"));
        if (!id.commit().equals(yamlValue(taskDir.resolve("task.yaml"), "base_commit"))
                || !id.repo().equals(yamlValue(taskDir.resolve("task.yaml"), "repo"))) {
            throw new IllegalArgumentException("task identity/repository/base commit mismatch");
        }
        Path preparation = taskDir.resolve(PREPARATION_FILE);
        if (!Files.exists(preparation) && id.equals(CATALOG.get(0))) return pilot();
        if (!Files.isRegularFile(preparation) || Files.isSymbolicLink(preparation)) {
            throw new IllegalArgumentException("task pending preparation: " + id.id() + " requires " + PREPARATION_FILE);
        }
        JsonNode root = readSmallJson(preparation);
        Set<String> fields = new HashSet<>();
        root.fieldNames().forEachRemaining(fields::add);
        if (!fields.equals(Set.of("schemaVersion", "instanceId", "repo", "baseCommit", "disposition",
                "productionRoots", "smokeSource", "testsSha256", "baselineResult", "goldResult", "candidateControlResult"))) {
            throw new IllegalArgumentException("unexpected preparation fields");
        }
        if (!"public-task-preparation-v1".equals(root.path("schemaVersion").asText())
                || !"accepted-offline-mock".equals(root.path("disposition").asText())
                || !id.id().equals(root.path("instanceId").asText())
                || !id.repo().equals(root.path("repo").asText())
                || !id.commit().equals(root.path("baseCommit").asText())) {
            throw new IllegalArgumentException("preparation identity or operator disposition rejected");
        }
        Path testsFile = taskDir.resolve("tests.json");
        JsonNode tests = readSmallJson(testsFile);
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(testsFile)));
        if (!hash.equals(root.path("testsSha256").asText())) throw new IllegalArgumentException("test metadata hash mismatch");
        List<Selector> selectors = new ArrayList<>();
        for (String key : List.of("FAIL_TO_PASS", "PASS_TO_PASS")) {
            if (!tests.path(key).isArray() || tests.path(key).isEmpty()) throw new IllegalArgumentException("nonempty " + key + " required");
            for (JsonNode s : tests.path(key)) {
                if (!s.isTextual()) throw new IllegalArgumentException("selector must be text");
                selectors.add(new Selector(s.textValue(), key.equals("FAIL_TO_PASS")));
            }
        }
        if (!root.path("productionRoots").isArray()) throw new IllegalArgumentException("productionRoots array required");
        List<String> roots = new ArrayList<>();
        for (JsonNode r : root.path("productionRoots")) {
            if (!r.isTextual()) throw new IllegalArgumentException("production root must be text");
            roots.add(r.textValue());
        }
        return new PublicBenchmarkTaskSpec(id, roots, root.path("smokeSource").asText(), selectors,
                evidencePath(taskDir, root.path("baselineResult")), evidencePath(taskDir, root.path("goldResult")),
                evidencePath(taskDir, root.path("candidateControlResult")), hash);
    }

    private static Path evidencePath(Path taskDir, JsonNode value) {
        if (!value.isTextual()) throw new IllegalArgumentException("control evidence path must be text (empty before controls)");
        return value.asText().isBlank() ? null : taskDir.resolve(value.asText()).toAbsolutePath().normalize();
    }

    /** New or explicitly prepared tasks require independently recorded baseline, gold, and mock-candidate controls for this exact verifier ID. */
    public void requireAgentControls(String imageId) throws Exception {
        if (identity.equals(CATALOG.get(0)) && "legacy-pilot-selectors".equals(testsSha256)
                && baselineResult == null && goldResult == null && candidateControlResult == null) return;
        for (var control : List.of(Map.entry("baseline", baselineResult == null ? Path.of("") : baselineResult),
                Map.entry("gold", goldResult == null ? Path.of("") : goldResult),
                Map.entry("mock-candidate", candidateControlResult == null ? Path.of("") : candidateControlResult))) {
            JsonNode result = readSmallJson(control.getValue());
            if (!identity.id().equals(result.path("taskId").asText())
                    || !("public-" + control.getKey()).equals(result.path("mode").asText())
                    || !"completed".equals(result.path("runStatus").asText())
                    || !"pass".equals(result.path("evalVerdict").asText())
                    || !result.path("llmCalls").isArray() || !result.path("llmCalls").isEmpty()) {
                throw new IllegalArgumentException("independent " + control.getKey() + " control evidence required");
            }
            String actual = "";
            String specification = "";
            for (JsonNode evidence : result.path("evidence")) {
                if ("taskSpecFingerprint".equals(evidence.path("type").asText())) specification = evidence.path("summary").asText();
                if ("imageIdentity".equals(evidence.path("type").asText())) {
                    actual = readSmallJson(Path.of(evidence.path("summary").asText())).path("imageId").asText();
                }
            }
            if (!fingerprint().equals(specification)) throw new IllegalArgumentException("control task specification fingerprint mismatch");
            if (!imageId.equals(actual)) throw new IllegalArgumentException("control verifier image ID mismatch");
        }
    }

    public String fingerprint() {
        try {
            String material = identity.id() + "\n" + identity.repo() + "\n" + identity.commit() + "\n"
                    + identity.build() + "\n" + identity.module() + "\n" + identity.jdk() + "\n"
                    + String.join("\n", productionRoots) + "\n" + smokeSource + "\n" + testsSha256 + "\n"
                    + selectors.stream().map(s -> s.failToPass() + ":" + s.value()).collect(java.util.stream.Collectors.joining("\n"));
            for (Selector selector : selectors) {
                String key = selectorKey(identity.build(), selector.value());
                if (!key.contains("#")) {
                    material += "\nclass-identities-v1:" + key + "\n"
                            + String.join("\n", new TreeSet<>(expectedClassTests(key)));
                }
            }
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    static JsonNode readSmallJson(Path path) throws Exception {
        if (!Files.isRegularFile(path) || Files.isSymbolicLink(path) || Files.size(path) > 1024 * 1024) {
            throw new IllegalArgumentException("missing/unsafe bounded JSON evidence: " + path);
        }
        return JSON.readTree(path.toFile());
    }

    static String yamlValue(Path yaml, String key) throws Exception {
        List<String> values = Files.readAllLines(yaml).stream().filter(l -> l.startsWith(key + ":"))
                .map(l -> l.substring(key.length() + 1).trim()).toList();
        if (values.size() != 1) throw new IllegalArgumentException("exactly one task field required: " + key);
        return values.get(0);
    }

    public static void validateSourceScope(List<String> roots, String source) {
        if (roots == null || roots.isEmpty() || roots.size() > 8) throw new IllegalArgumentException("reviewed production roots required");
        for (String root : roots) {
            safeRelative(root);
            if (!root.endsWith("/") || root.length() < 5) throw new IllegalArgumentException("narrow production directory required");
        }
        validateSourcePath(roots, source);
    }

    public static void validateSourcePath(List<String> roots, String source) {
        safeRelative(source);
        if (!source.endsWith(".java") || roots.stream().noneMatch(source::startsWith)) {
            throw new IllegalArgumentException("candidate is outside reviewed production Java sources: " + source);
        }
    }

    private static void safeRelative(String value) {
        if (value == null || !value.matches("[A-Za-z0-9_./-]+") || value.startsWith("/")) {
            throw new IllegalArgumentException("unsafe relative source path");
        }
        for (String part : value.split("/")) {
            String lower = part.toLowerCase(Locale.ROOT);
            if (part.equals(".") || part.equals("..") || lower.startsWith(".")
                    || Set.of("test", "tests", "testing", "verifier", "output", "target", "build").contains(lower)) {
                throw new IllegalArgumentException("forbidden source path component: " + part);
            }
        }
    }

    /** Generate fixed build adapters; task metadata cannot inject a shell command. */
    String testScript() {
        String reports = "/tmp/taoplan-reports-" + UUID.randomUUID();
        StringBuilder script = new StringBuilder("mkdir -p '" + reports + "'; rc=0; ");
        if (identity.build() == Build.MAVEN || identity.build() == Build.MAVEN_WRAPPER) {
            // JavaParser tests consume the installed core artifact. Rebuild after applying the
            // candidate/test patches, as its upstream evaluator does, without deleting outputs.
            if (identity.build() == Build.MAVEN_WRAPPER) {
                script.append("./mvnw -o install -B -pl '").append(identity.module())
                        .append("' -DskipTests -am || exit 23; ");
            }
            for (int i = 0; i < selectors.size(); i++) {
                String marker = reports + "/" + i + ".started";
                script.append("touch '").append(marker).append("'; ");
                script.append(identity.build() == Build.MAVEN ? "/usr/share/maven/bin/mvn" : "./mvnw")
                        .append(" -o test -B -pl '").append(identity.module()).append("' '-Dtest=")
                        .append(selectors.get(i).value()).append("' || rc=1; ")
                        // reportsDirectory is not a Surefire user property in these upstream POMs.
                        // Select only XML freshly written after this command's unique marker.
                        .append(exportReports(identity.module() + "/target/surefire-reports", marker));
            }
        } else if (identity.build() == Build.GRADLE) {
            String init = "allprojects { tasks.withType(Test) { reports.junitXml.destination = file('" + reports + "') } }";
            script.append("printf '%s' '").append(init.replace("'", "'\\''")).append("' > '").append(reports).append("/init.gradle'; ")
                    .append("./gradlew --offline --no-daemon --rerun-tasks -I '").append(reports).append("/init.gradle' test");
            selectors.stream().map(s -> selectorKey(Build.GRADLE, s.value()).split("#", 2)[0]).distinct()
                    .forEach(c -> script.append(" --tests '").append(c).append("'"));
            script.append(" || rc=1; ").append(exportReports(reports));
        } else {
            String xml = "<project basedir=\"/testbed\"><import file=\"/testbed/build.xml\"/>"
                    + "<target name=\"taoplan.verify\" depends=\"test.compile,test.formatter.compile\">"
                    + "<junit fork=\"true\" forkmode=\"once\" haltonfailure=\"no\" failureproperty=\"taoplan.failed\" errorproperty=\"taoplan.failed\">"
                    + "<formatter type=\"xml\"/><classpath location=\"build/ant\"/><classpath refid=\"cp.test\"/>"
                    + "<classpath refid=\"cp.stripe\"/><classpath refid=\"packing.basedirs.path\"/>"
                    + "<classpath location=\"build/tests\"/><classpath location=\"build/teststubs\"/>"
                    + "<test name=\"lombok.transform.TestWithDelombok\" todir=\"" + reports + "\"/>"
                    + "</junit><fail if=\"taoplan.failed\" message=\"test failures\"/></target></project>";
            // Windows hosts pass this script through docker.exe argv, which mangles embedded double quotes.
            String encoded = Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8));
            script.append("printf '%s' '").append(encoded).append("' | base64 -d > '").append(reports).append("/verify.xml'; ")
                    .append("ant -f '").append(reports).append("/verify.xml' taoplan.verify || rc=1; ")
                    .append(exportReports(reports));
        }
        return script.append("exit $rc").toString();
    }

    private static String exportReports(String directory) {
        return exportReports(directory, null);
    }

    private static String exportReports(String directory, String newerThan) {
        return "for f in '" + directory + "'/TEST-*.xml; do [ -f \"$f\" ] || continue; "
                + (newerThan == null ? "" : "[ \"$f\" -nt '" + newerThan + "' ] || continue; ")
                + "printf '\\nTAOPLAN_JUNIT '; base64 -w 0 \"$f\"; printf '\\n'; done; ";
    }

    /** Parse fresh XML artifacts, never Maven aggregate summaries or command exit alone. */
    Grade grade(String output, int exitCode, boolean baseline) {
        Map<String, String> outcomes = new HashMap<>();
        boolean malformed = false;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            for (String line : output.split("\\R")) {
                if (!line.startsWith("TAOPLAN_JUNIT ")) continue;
                if (line.length() > 8 * 1024 * 1024) throw new IllegalArgumentException("report too large");
                byte[] xml = Base64.getDecoder().decode(line.substring(14));
                var document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
                var cases = document.getElementsByTagName("testcase");
                for (int i = 0; i < cases.getLength(); i++) {
                    Element test = (Element) cases.item(i);
                    String key = test.getAttribute("classname") + "#" + test.getAttribute("name");
                    String status = test.getElementsByTagName("skipped").getLength() > 0 ? "skip"
                            : test.getElementsByTagName("failure").getLength() + test.getElementsByTagName("error").getLength() > 0 ? "fail" : "pass";
                    if (test.getAttribute("classname").isBlank() || test.getAttribute("name").isBlank()
                            || outcomes.putIfAbsent(key, status) != null) malformed = true;
                }
            }
        } catch (Exception e) { malformed = true; }
        int executed = 0, successful = 0;
        boolean expected = true;
        boolean identityMismatch = false;
        for (Selector selector : selectors) {
            String key = selectorKey(identity.build(), selector.value());
            Set<String> actual = outcomes.keySet().stream().filter(test -> matchesSelector(key, test))
                    .collect(java.util.stream.Collectors.toSet());
            if (!key.contains("#")) {
                Set<String> frozen = expectedClassTests(key);
                if (frozen.isEmpty() || !actual.equals(frozen)) {
                    identityMismatch = true;
                    continue;
                }
            }
            List<String> matching = actual.stream().map(outcomes::get).toList();
            if (matching.isEmpty() || matching.contains("skip")) { expected = false; continue; }
            executed++;
            boolean pass = matching.stream().allMatch("pass"::equals);
            if (pass) successful++;
            if (baseline && selector.failToPass() ? pass : !pass) expected = false;
        }
        // Class runs have a closed identity universe; unrelated XML cannot pad it.
        if (selectors.stream().anyMatch(s -> !selectorKey(identity.build(), s.value()).contains("#"))) {
            identityMismatch |= outcomes.keySet().stream().anyMatch(test -> selectors.stream()
                    .noneMatch(s -> matchesSelector(selectorKey(identity.build(), s.value()), test)));
        }
        boolean complete = !malformed && !identityMismatch && executed == selectors.size();
        boolean passed = complete && expected && (baseline ? exitCode == 0 || exitCode == 1 : exitCode == 0);
        return new Grade(executed, successful, complete, passed,
                "executed selected tests=" + executed + "/" + selectors.size() + ", successful=" + successful
                        + (malformed ? "; invalid/duplicate XML reports" : "")
                        + (identityMismatch ? "; frozen class test identities missing/unknown" : ""));
    }

    private Set<String> expectedClassTests(String selector) {
        if (!identity.equals(CATALOG.get(1))) return Set.of();
        String prefix = "com.github.javaparser.ast.";
        String shortName = selector.startsWith(prefix) ? selector.substring(prefix.length()) : selector;
        return JAVAPARSER_CLASS_TESTS.getOrDefault(shortName, Set.of()).stream()
                .map(test -> prefix + test).collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static boolean matchesSelector(String selector, String test) {
        String[] selected = selector.split("#", 2);
        String[] actual = test.split("#", 2);
        String clazz = actual[0];
        // Maven's short class selectors include that class's JUnit nested classes.
        if (!selected[0].contains(".")) clazz = clazz.substring(clazz.lastIndexOf('.') + 1);
        boolean classMatches = clazz.equals(selected[0])
                || (selected.length == 1 && clazz.startsWith(selected[0] + "$"));
        return classMatches && (selected.length == 1 || selected[1].equals(actual[1]));
    }

    private static String selectorKey(Build build, String value) {
        if (build == Build.GRADLE) {
            if (!value.matches("[A-Za-z0-9_.$]+ > [A-Za-z0-9_$]+")) throw new IllegalArgumentException("invalid Gradle selector");
            return value.replace(" > ", "#");
        }
        if (build == Build.ANT) {
            var match = java.util.regex.Pattern.compile("(.+)\\(([A-Za-z0-9_.$]+)\\)").matcher(value);
            if (!match.matches()) throw new IllegalArgumentException("invalid Ant selector");
            return match.group(2) + "#" + match.group(1);
        }
        if (!value.matches("[A-Za-z0-9_.$]+(#[A-Za-z0-9_$]+)?")) throw new IllegalArgumentException("invalid Maven selector");
        return value;
    }
}
