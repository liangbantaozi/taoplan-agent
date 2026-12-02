package com.paicli.eval;

import java.nio.file.Path;
import java.time.Duration;

/** Entry point for the isolated, model-free public benchmark plumbing pilot. */
public final class PublicBenchmarkMain {
    private PublicBenchmarkMain() {}

    public static void main(String[] args) throws Exception {
        if (args != null && java.util.Arrays.asList(args).contains("--solve-execute")) {
            System.exit(liveCli(args));
            return;
        }
        if (args != null && java.util.Arrays.asList(args).contains("--solve-contract")) {
            try { solvePreflightCli(args); } catch(Exception ignored) { System.err.println("public_solve_preflight_rejected");System.exit(2); }
            return;
        }
        Arguments parsed = Arguments.parse(args);
        if (parsed.agentPipeline) {
            PublicBenchmarkAgentPipelineRunner.PipelineResult pipeline =
                    new PublicBenchmarkAgentPipelineRunner().run(
                            parsed.taskDir, parsed.workDir, parsed.agentImage, parsed.image,
                            parsed.agentMode, Duration.ofSeconds(parsed.agentTimeoutSeconds),
                            Duration.ofSeconds(parsed.timeoutSeconds), parsed.diskWarningBytes);
            System.out.println(java.nio.file.Files.readString(
                    pipeline.runDirectory().resolve("pipeline-summary.json")));
            EvalResult verified = pipeline.verifierResult();
            if (verified == null || verified.runStatus() == EvalResult.RunStatus.TIMEOUT
                    || verified.errorCategory() == EvalResult.ErrorCategory.INFRA_ERROR) {
                System.exit(verified != null && verified.runStatus() == EvalResult.RunStatus.TIMEOUT ? 124 : 2);
            }
            return;
        }
        EvalResult result = new PublicBenchmarkRunner().run(
                parsed.taskDir, parsed.workDir, parsed.image,
                Duration.ofSeconds(parsed.timeoutSeconds), parsed.diskWarningBytes,
                parsed.mode, parsed.candidatePatch);
        System.out.println(result.toJson());
        if (result.evalVerdict() != EvalResult.EvalVerdict.PASS) {
            System.exit(result.runStatus() == EvalResult.RunStatus.TIMEOUT ? 124 : 2);
        }
    }

    record SolvePlan(PublicBenchmarkSolveContract contract, PublicBenchmarkAgentInput.SolveInput input,
                     PublicBenchmarkTaskSpec spec, Path task, Path source, Path work, Path inputFile,
                     String authorizationHash, String imageAuditHash, String sourceManifestHash,
                     java.util.List<com.paicli.llm.LlmClient.Tool> tools, String purpose, Path contractFile, Path approvalFile,
                     Path imageAuditFile, Path jarFile, long collectorTimeoutMillis, long verifierTimeoutMillis, long diskWarningBytes) { }
    static String hash(byte[] bytes) { return PublicBenchmarkAgentInput.sha256(bytes); }
    static com.fasterxml.jackson.databind.JsonNode smallJson(Path path) throws Exception {
        return PublicBenchmarkModelProtocol.JSON.readTree(PublicBenchmarkAgentInput.boundedBytes(path, 1024*1024));
    }
    /** Validates operator-owned approval, independently from any container-supplied fields. No key/network discovery. */
    static SolvePlan preflight(Path contractFile, Path approvalFile, Path imageAuditFile, Path inputFile,
                               Path jar, Path task, Path source, Path work) {
        try {
            var contract=PublicBenchmarkSolveContract.read(contractFile);
            Path approvalExpected=contractFile.toAbsolutePath().normalize().getParent().resolve(contract.authorizationRef()).normalize();
            if(!approvalExpected.equals(approvalFile.toAbsolutePath().normalize())) throw new IllegalArgumentException();
            byte[] approvalBytes=PublicBenchmarkAgentInput.boundedBytes(approvalFile,1024*1024);
            String approvalHash=hash(approvalBytes);var json=PublicBenchmarkModelProtocol.JSON;
            var a=json.readTree(approvalBytes);var input=PublicBenchmarkAgentInput.readSolve(inputFile);
            var spec=PublicBenchmarkTaskSpec.load(task);
            String jarHash=hash(PublicBenchmarkAgentInput.boundedBytes(jar,64*1024*1024));
            String auditHash=hash(PublicBenchmarkAgentInput.boundedBytes(imageAuditFile,1024*1024));
            var audit=smallJson(imageAuditFile);
            String manifestHash=hash(json.writeValueAsBytes(input.sourceManifest()));
            var expected=PublicBenchmarkModelProtocol.object();
            expected.put("schemaVersion","public-solve-authorization-v1").put("approved",true)
                    .put("instanceId",contract.instanceId()).put("baseCommit",contract.baseCommit())
                    .put("specFingerprint",contract.specFingerprint()).put("verifierImageId",contract.verifierImageId())
                    .put("agentImageId",contract.agentImageId()).put("agentJarSha256",jarHash).put("harnessJarSha256",jarHash)
                    .put("executionIdentitySha256",input.executionIdentitySha256()).put("inputDigest",input.digest())
                    .put("inputFileSha256",hash(PublicBenchmarkAgentInput.boundedBytes(inputFile,1024*1024)))
                    .put("sourceManifestSha256",manifestHash).put("problemSha256",hash(input.problemStatement().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                    .put("imageAuditSha256",auditHash).put("provider",contract.provider()).put("model",contract.model())
                    .put("endpoint",contract.endpoint()).put("mode",contract.mode()).put("repetitions",contract.repetitions())
                    .put("outerTimeoutMillis",contract.outerTimeoutMillis());
            expected.set("budget",json.valueToTree(contract.budget()));expected.set("readRoots",json.valueToTree(contract.readRoots()));
            expected.set("writeRoots",json.valueToTree(contract.writeRoots()));expected.set("protectedPaths",json.valueToTree(contract.protectedPaths()));
            expected.set("egressCategories",json.valueToTree(contract.egressCategories()));
            expected=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(json.writeValueAsBytes(expected));
            if(!a.isObject())throw new IllegalArgumentException();
            java.util.Set<String> fields=new java.util.HashSet<>();a.fieldNames().forEachRemaining(fields::add);
            var required=new java.util.HashSet<String>();expected.fieldNames().forEachRemaining(required::add);
            required.addAll(java.util.Set.of("purpose","tools","toolsSha256","collectorTimeoutMillis","verifierTimeoutMillis","diskWarningBytes"));if(!fields.equals(required))throw new IllegalArgumentException();
            for(var iterator=expected.fields();iterator.hasNext();) {var e=iterator.next();if(!e.getValue().equals(a.get(e.getKey())))throw new IllegalArgumentException();}
                        long collectorMillis=a.path("collectorTimeoutMillis").asLong(-1),verifierMillis=a.path("verifierTimeoutMillis").asLong(-1),diskBytes=a.path("diskWarningBytes").asLong(-1);
            if(!a.path("collectorTimeoutMillis").isIntegralNumber() || !a.path("verifierTimeoutMillis").isIntegralNumber()
                    || !a.path("diskWarningBytes").isIntegralNumber() || collectorMillis<=0 || collectorMillis>2400000
                    || verifierMillis<=0 || verifierMillis>2400000 || diskBytes<=0 || diskBytes>45L*1024*1024*1024)throw new IllegalArgumentException();
            String purpose=a.path("purpose").textValue();if(!java.util.Set.of("offline-fake","live-pilot").contains(purpose))throw new IllegalArgumentException();
            if(!contract.budget().equals(input.budget()) || !contract.readRoots().equals(input.readRoots())
                    || !contract.writeRoots().equals(input.writeRoots()) || !contract.protectedPaths().equals(input.protectedPaths())
                    || contract.outerTimeoutMillis()<Math.addExact(contract.budget().maxElapsedMillis(),60000)
                    || contract.outerTimeoutMillis()>86_400_000)throw new IllegalArgumentException();
            contract.requireMatches(spec,contract.verifierImageId(),contract.agentImageId(),jarHash,approvalHash);
            spec.requireAgentControls(contract.verifierImageId());
            if(!"public-solve-image-audit-v1".equals(audit.path("schemaVersion").asText())
                    || !audit.path("sourceOnlyVerified").isBoolean() || !audit.path("sourceOnlyVerified").booleanValue()
                    || !contract.agentImageId().equals(audit.path("agentImageId").textValue())
                    || !jarHash.equals(audit.path("agentJarSha256").textValue())
                    || !manifestHash.equals(audit.path("sourceManifestSha256").textValue())
                    || !audit.path("fullBaselineTreeSha256").asText().matches("[0-9a-f]{64}"))throw new IllegalArgumentException();
            var tools=new java.util.ArrayList<com.paicli.llm.LlmClient.Tool>();
            if(!a.path("tools").isArray() || a.path("tools").size()!=4
                    || !hash(json.writeValueAsBytes(a.get("tools"))).equals(a.path("toolsSha256").textValue()))throw new IllegalArgumentException();
            for(var tool:a.get("tools"))tools.add(json.treeToValue(tool,com.paicli.llm.LlmClient.Tool.class));
            if(!tools.stream().map(com.paicli.llm.LlmClient.Tool::name).collect(java.util.stream.Collectors.toSet())
                    .equals(PublicBenchmarkModelProtocol.TOOL_NAMES))throw new IllegalArgumentException();
            PublicBenchmarkModelProtocol.encode(PublicBenchmarkModelProtocol.request("0".repeat(32),1,
                    java.util.List.of(com.paicli.llm.LlmClient.Message.user("profile")),tools));
            Path target=work.toAbsolutePath().normalize();
            if(java.nio.file.Files.exists(target,java.nio.file.LinkOption.NOFOLLOW_LINKS) || target.getParent()==null
                    || !target.getParent().equals(target.getParent().toRealPath()))throw new IllegalArgumentException();
            for(Path protectedRoot:java.util.List.of(task,source,contractFile.toAbsolutePath().getParent(),approvalFile.toAbsolutePath().getParent(),
                    imageAuditFile.toAbsolutePath().getParent(),jar.toAbsolutePath().getParent())) {
                Path p=protectedRoot.toAbsolutePath().normalize();if(target.startsWith(p) || p.startsWith(target))throw new IllegalArgumentException();
            }
            input.requireTrusted(input.executionIdentitySha256(),a.path("inputDigest").textValue());input.verifySources(source);
            return new SolvePlan(contract,input,spec,task.toAbsolutePath().normalize(),source.toRealPath(),target,inputFile.toRealPath(),
                    approvalHash,auditHash,manifestHash,java.util.List.copyOf(tools),purpose,contractFile.toRealPath(),approvalFile.toRealPath(),
                    imageAuditFile.toRealPath(),jar.toRealPath(),collectorMillis,verifierMillis,diskBytes);
        } catch(Exception ignored) {throw new IllegalArgumentException("public_solve_preflight_rejected");}
    }
    private static final java.util.Set<String> SOLVE_KEYS=java.util.Set.of("--solve-contract","--solve-authorization","--solve-image-audit",
            "--solve-input","--solve-jar","--solve-source","--task-dir","--work-dir");
    static java.util.Map<String,String> solveArguments(String[] args) {
        try {return exactArguments(args,SOLVE_KEYS);}
        catch(Exception ignored) {throw new IllegalArgumentException("public_solve_arguments_rejected");}
    }
    private static java.util.Map<String,String> exactArguments(String[] args,java.util.Set<String> keys) {
        var values=new java.util.LinkedHashMap<String,String>();if(args==null || args.length!=keys.size()*2)throw new IllegalArgumentException();
        for(int i=0;i<args.length;i+=2)if(values.put(args[i],args[i+1])!=null)throw new IllegalArgumentException();
        if(!values.keySet().equals(keys))throw new IllegalArgumentException();
        return java.util.Map.copyOf(values);
    }

    // ---- S4-a live pilot entry: every gate passes before the explicitly configured dotenv key is read into memory. ----
    static final String LIVE_PURPOSE="live-pilot";
    static final String LIVE_ENV_PROPERTY="paicli.public.solve.env";
    static final String LIVE_REJECTED="public_solve_live_rejected", LIVE_FAILED="public_solve_live_failed";
    @FunctionalInterface interface KeyReader { String read() throws Exception; }
    @FunctionalInterface interface HarnessIdentity { String runningJarSha256() throws Exception; }
    @FunctionalInterface interface TransportFactory { PublicBenchmarkModelBroker.Transport create(String key) throws Exception; }
    @FunctionalInterface interface LiveExecutor {
        PublicBenchmarkAgentPipelineRunner.SolvePipelineResult execute(SolvePlan plan, PublicBenchmarkModelBroker.Transport transport) throws Exception;
    }
    record LiveDependencies(HarnessIdentity harness, KeyReader keys, TransportFactory transports, LiveExecutor executor) {
        static LiveDependencies production() {
            return new LiveDependencies(PublicBenchmarkMain::runningJarSha256,()->readGlmKey(resolveLiveEnvFile()),PublicBenchmarkGlmTransport::new,
                    (plan,transport)->new PublicBenchmarkAgentPipelineRunner().runSolve(plan,transport,
                            PublicBenchmarkModelBroker::startMinimal,PublicBenchmarkRunner::runDockerControl));
        }
    }
    /** Resolves the operator-supplied absolute dotenv path from -Dpaicli.public.solve.env; missing or relative paths fail closed. */
    static Path resolveLiveEnvFile() {
        try {
            String raw=System.getProperty(LIVE_ENV_PROPERTY);
            if(raw==null || raw.isBlank())throw new IllegalArgumentException();
            Path path=Path.of(raw.trim());
            if(!path.isAbsolute())throw new IllegalArgumentException();
            return path;
        } catch(Exception ignored) {throw new IllegalArgumentException("public_solve_key_rejected");}
    }
    static java.util.Map<String,String> liveArguments(String[] args) {
        try {
            var keys=new java.util.HashSet<>(SOLVE_KEYS);keys.add("--solve-execute");
            var values=exactArguments(args,java.util.Set.copyOf(keys));
            if(!LIVE_PURPOSE.equals(values.get("--solve-execute")))throw new IllegalArgumentException();
            return values;
        } catch(Exception ignored) {throw new IllegalArgumentException(LIVE_REJECTED);}
    }
    /** Gate order: arguments, preflight, live purpose, running harness identity; only then key, transport and execution. */
    static PublicBenchmarkAgentPipelineRunner.SolvePipelineResult executeLive(String[] args, LiveDependencies deps) {
        SolvePlan plan;
        try {
            var a=liveArguments(args);
            plan=preflight(Path.of(a.get("--solve-contract")),Path.of(a.get("--solve-authorization")),Path.of(a.get("--solve-image-audit")),
                    Path.of(a.get("--solve-input")),Path.of(a.get("--solve-jar")),Path.of(a.get("--task-dir")),
                    Path.of(a.get("--solve-source")),Path.of(a.get("--work-dir")));
            if(!LIVE_PURPOSE.equals(plan.purpose()))throw new IllegalArgumentException();
            String running=deps.harness().runningJarSha256();
            if(running==null || !running.equals(plan.contract().agentJarSha256()))throw new IllegalArgumentException();
        } catch(Exception ignored) {throw new IllegalArgumentException(LIVE_REJECTED);}
        PublicBenchmarkModelBroker.Transport transport=null;
        try {
            String key=deps.keys().read();
            transport=deps.transports().create(key);key=null;
            return deps.executor().execute(plan,transport);
        } catch(Exception ignored) {throw new IllegalStateException(LIVE_FAILED);
        } finally { if(transport!=null) try {transport.cancel();} catch(Exception ignored) { /* cleanup only */ } }
    }
    /** Hash of the JAR this class was actually loaded from; class directories and nested sources are rejected. */
    static String runningJarSha256() throws Exception {
        var source=PublicBenchmarkMain.class.getProtectionDomain().getCodeSource();
        Path jar=Path.of(source.getLocation().toURI());
        if(!jar.getFileName().toString().endsWith(".jar") || !java.nio.file.Files.isRegularFile(jar,java.nio.file.LinkOption.NOFOLLOW_LINKS))
            throw new IllegalArgumentException();
        return hash(PublicBenchmarkAgentInput.boundedBytes(jar,64*1024*1024));
    }
    /** Reads exactly one GLM_API_KEY from the given dotenv file. No environment or alternate-key fallback; fixed diagnostics only. */
    static String readGlmKey(Path file) {
        byte[] bytes=null;
        try {
            if(!java.nio.file.Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS))throw new IllegalArgumentException();
            bytes=PublicBenchmarkAgentInput.boundedBytes(file,64*1024);
            String text=java.nio.charset.StandardCharsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            String found=null;
            for(String line:text.split("\r?\n",-1)) {
                int eq=line.indexOf('=');
                if(eq<0 || !"GLM_API_KEY".equals(line.substring(0,eq).trim()))continue;
                if(found!=null)throw new IllegalArgumentException();
                String value=line.substring(eq+1).trim();
                if(value.length()>=2 && (value.startsWith("\"") && value.endsWith("\"") || value.startsWith("'") && value.endsWith("'")))
                    value=value.substring(1,value.length()-1);
                if(value.isEmpty() || value.length()>512 || !value.matches("[\\x21-\\x7E]+"))throw new IllegalArgumentException();
                found=value;
            }
            if(found==null)throw new IllegalArgumentException();
            return found;
        } catch(Exception ignored) {throw new IllegalArgumentException("public_solve_key_rejected");
        } finally { if(bytes!=null) java.util.Arrays.fill(bytes,(byte)0); }
    }
    private static int liveCli(String[] args) {
        PublicBenchmarkModelBroker.Transport[] owned=new PublicBenchmarkModelBroker.Transport[1];
        var production=LiveDependencies.production();
        var deps=new LiveDependencies(production.harness(),production.keys(),key->owned[0]=production.transports().create(key),production.executor());
        Thread hook=new Thread(()->{var t=owned[0];if(t!=null)t.cancel();});
        try {
            EvalTrialRunner.requireSolveLogging();
            Runtime.getRuntime().addShutdownHook(hook);
            var result=executeLive(args,deps);
            System.out.println(java.nio.file.Files.readString(result.runDirectory().resolve("pipeline-summary.json")));
            return "completed".equals(result.flowStatus()) && "public_solve_independently_verified".equals(result.reason())?0:2;
        } catch(Exception e) {
            System.err.println(e instanceof IllegalStateException?LIVE_FAILED:LIVE_REJECTED);return 2;
        } finally { try {Runtime.getRuntime().removeShutdownHook(hook);} catch(Exception ignored) { /* shutting down */ } }
    }
    private static void solvePreflightCli(String[] args) throws Exception {
        EvalTrialRunner.requireSolveLogging();var a=solveArguments(args);
        preflight(Path.of(a.get("--solve-contract")),Path.of(a.get("--solve-authorization")),Path.of(a.get("--solve-image-audit")),
                Path.of(a.get("--solve-input")),Path.of(a.get("--solve-jar")),Path.of(a.get("--task-dir")),
                Path.of(a.get("--solve-source")),Path.of(a.get("--work-dir")));
        System.out.println("public_solve_preflight_passed_execution_not_started");
        // No provider/credential or process discovery. Actual execution needs its separately approved bootstrap.
    }
    record Arguments(Path taskDir, Path workDir, String image,
                             long timeoutSeconds, long diskWarningBytes,
                             PublicBenchmarkRunner.Mode mode, Path candidatePatch,
                             boolean agentPipeline, String agentImage,
                             EvalMode agentMode, long agentTimeoutSeconds) {
        static Arguments parse(String[] args) {
            Path taskDir = null;
            Path workDir = null;
            String image = null;
            long timeoutSeconds = 600;
            long diskWarningGb = 15;
            PublicBenchmarkRunner.Mode mode = PublicBenchmarkRunner.Mode.GOLD;
            boolean agentPipeline = false;
            Path candidatePatch = null;
            String agentImage = null;
            EvalMode agentMode = EvalMode.REACT;
            Long agentTimeoutSeconds = null;
            for (int i = 0; i < args.length; i += 2) {
                if (i + 1 >= args.length) throw new IllegalArgumentException("missing value for " + args[i]);
                switch (args[i]) {
                    case "--task-dir" -> taskDir = Path.of(args[i + 1]);
                    case "--work-dir" -> workDir = Path.of(args[i + 1]);
                    case "--image" -> image = args[i + 1];
                    case "--timeout-seconds" -> timeoutSeconds = positive(args[i], args[i + 1]);
                    case "--disk-warning-gb" -> diskWarningGb = positive(args[i], args[i + 1]);
                    case "--mode" -> {
                        if ("agent-pipeline-mock".equals(args[i + 1])) agentPipeline = true;
                        else mode = PublicBenchmarkRunner.Mode.parse(args[i + 1]);
                    }
                    case "--candidate-patch" -> candidatePatch = Path.of(args[i + 1]);
                    case "--agent-image" -> agentImage = args[i + 1];
                    case "--agent-mode" -> agentMode = EvalMode.parse(args[i + 1]);
                    case "--agent-timeout-seconds" -> agentTimeoutSeconds = positive(args[i], args[i + 1]);
                    default -> throw new IllegalArgumentException("unknown argument: " + args[i]);
                }
            }
            if (taskDir == null || workDir == null) {
                throw new IllegalArgumentException("required: --task-dir <dir> --work-dir <dir>");
            }
            try {
                String taskId = PublicBenchmarkTaskSpec.yamlValue(taskDir.resolve("task.yaml"), "instance_id");
                PublicBenchmarkTaskSpec.identity(taskId);
                if (agentTimeoutSeconds == null) {
                    agentTimeoutSeconds = "apache__druid-13704".equals(taskId) ? 2400L : 600L;
                }
                if ("google__gson-2479".equals(taskId)) {
                    if (image == null) image = "taoplan-eval/sweb-gson-2479:pilot-offline";
                    if (agentImage == null) agentImage = "taoplan-eval/sweb-gson-2479:agent-java17";
                }
            } catch (Exception e) { throw new IllegalArgumentException("cannot resolve task identity", e); }
            if (image == null || (agentPipeline && (agentImage == null || agentImage.isBlank()))) {
                throw new IllegalArgumentException("new public tasks require explicit --image and pipeline --agent-image");
            }
            if (image.isBlank()) throw new IllegalArgumentException("image must not be blank");
            if (agentPipeline && candidatePatch != null) {
                throw new IllegalArgumentException("agent-pipeline-mock does not accept --candidate-patch");
            }
            if (!agentPipeline && mode == PublicBenchmarkRunner.Mode.MOCK_CANDIDATE && candidatePatch == null) {
                throw new IllegalArgumentException("mock-candidate mode requires --candidate-patch");
            }
            if (!agentPipeline && mode != PublicBenchmarkRunner.Mode.MOCK_CANDIDATE && candidatePatch != null) {
                throw new IllegalArgumentException("baseline/gold mode does not accept --candidate-patch");
            }
            return new Arguments(taskDir.toAbsolutePath().normalize(), workDir.toAbsolutePath().normalize(),
                    image, timeoutSeconds, Math.multiplyExact(diskWarningGb, 1024L * 1024L * 1024L),
                    mode, candidatePatch == null ? null : candidatePatch.toAbsolutePath().normalize(),
                    agentPipeline, agentImage, agentMode, agentTimeoutSeconds);
        }

        private static long positive(String name, String value) {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new IllegalArgumentException(name + " must be positive");
            return parsed;
        }
    }
}
