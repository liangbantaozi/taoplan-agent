package com.paicli.eval;

import com.paicli.llm.LlmClient;
import com.paicli.trace.RunTraceCollector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.io.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static com.paicli.eval.PublicBenchmarkModelProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

/** One serial, fail-fast, explicitly enabled acceptance. Retains all owned containers and evidence. */
@EnabledIfSystemProperty(named="paicli.public.bridge.acceptance",matches="true")
class PublicBenchmarkModelBridgeDockerTest {
    static final String SOURCE=PublicBenchmarkSolveContract.SOURCE_ROOT+"com/github/javaparser/ast/Node.java";
    static final String VERIFIER="sha256:748a775293d6a41904628c7cecc1e4a6ba62378c9dc047bc7b5b6ee585c93fa3";
    static final String BASE="sha256:a0603aab698040d9c94259f379ec0487da1678560748d6c7508483034033c53d";
    static final String ID=PublicBenchmarkMain.hash("stage12-s3-offline-fake-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    static Path root;
    static final List<String> containers=new ArrayList<>();
    static long began;
    static long freeBefore;
    static long stageSeconds;
    static void check(boolean ok,String reason) {if(!ok)throw new IllegalStateException(reason);}
    static void write(Path path,Object value)throws Exception {Files.write(path,JSON.writeValueAsBytes(value),StandardOpenOption.CREATE_NEW);}
    static String sha(Path path)throws Exception {return PublicBenchmarkMain.hash(PublicBenchmarkAgentInput.boundedBytes(path,64*1024*1024));}
    static List<LlmClient.Tool> tools(PublicBenchmarkAgentInput.SolveInput input)throws Exception {
        EvalTrialRunner.requireSolveLogging();
        System.setProperty(com.paicli.policy.AuditLog.EVAL_SAFE_PROPERTY,"true");
        System.setProperty("paicli.snapshot.enabled","false");System.setProperty("paicli.lsp.enabled","false");
        var registry=EvalToolRegistry.publicSolve(root.resolve("context/source"),input,new RunTraceCollector(),input.budget().create());
        try{return registry.getToolDefinitions();}finally{if(registry.getSnapshotService()!=null)registry.getSnapshotService().close();}
    }
    /** Operator preparation only; no Docker/process/key discovery or real provider. */
    public static void main(String[] args)throws Exception {
        root=Path.of(args[1]).toAbsolutePath().normalize();
        if(args[0].equals("inspect-existing")) {
            var p=plan();String name=args[2];
            var state=PublicBenchmarkModelBroker.boundedControl(List.of("docker","inspect","--format={{.State.Running}}",name),Duration.ofSeconds(10));
            check(state.exitCode()==0 && state.output().trim().equals("false"),"existing container must already be stopped");
            var request=new PublicBenchmarkAgentRunner.SolveRequest(p.inputFile(),root.resolve("runs/probe-normal/workspace"),p.contract().agentImageId(),
                    Duration.ofSeconds(90),PublicBenchmarkAgentRunner.ResourceLimits.defaults(),Map.of("LANG","C.UTF-8"),"0".repeat(32),ID,p.input().digest());
            var prepared=new PublicBenchmarkAgentRunner.PreparedRun(List.of("read-only-inspect"),Duration.ofSeconds(10),name);
            PublicBenchmarkModelBroker.inspectSolve(prepared,request,PublicBenchmarkModelBroker::boundedControl);
            write(root.resolve("existing-inspect-repair-validation.json"),Map.of("status","PASS","existingContainer",name,"readOnly",true,
                    "containerRunning",false,"newContainers",0,"providerCalls",0,"scope","actual inspect shape only; no agent execution or bootstrap identity claim"));
            System.out.println("existing_stopped_container_inspect_patch_validated");return;
        }
        if(args[0].equals("prepare")) {
            Path baseline=Path.of(args[2]),task=Path.of(args[3]),jar=Path.of(args[4]);
            var spec=PublicBenchmarkTaskSpec.load(task);spec.requireAgentControls(VERIFIER);
            Path context=Files.createDirectory(root.resolve("context")),metadata=Files.createDirectory(root.resolve("metadata"));
            byte[] source=PublicBenchmarkAgentInput.boundedBytes(baseline.resolve(SOURCE),PublicBenchmarkAgentInput.MAX_SOURCE_BYTES);
            Path target=context.resolve("source/"+SOURCE);Files.createDirectories(target.getParent());Files.write(target,source);
            Files.copy(jar,context.resolve("tao-plan-agent.jar"));
            Files.copy(Path.of("src/main/resources/logback-public-solve.xml"),context.resolve("logback-public-solve.xml"));
            var budget=new EvalCase.Budget(8,60000,8,120000);
            var input=new PublicBenchmarkAgentInput.SolveInput(PublicBenchmarkAgentInput.SOLVE_VERSION,spec.identity().id(),spec.identity().commit(),
                    "react","Add only the comment // STAGE12_S3_MARKER to the authorized Node.java. This is an offline plumbing marker, not a bug fix.",ID,
                    budget,List.of(PublicBenchmarkSolveContract.SOURCE_ROOT),List.of(PublicBenchmarkSolveContract.SOURCE_ROOT),
                    List.of("javaparser-core/src/test/"),List.of(new PublicBenchmarkAgentInput.SourceFile(SOURCE,PublicBenchmarkMain.hash(source),source.length)));
            write(metadata.resolve("solve-input.json"),input);
            String runtime="ARG BASE_IMAGE\nFROM ${BASE_IMAGE} AS fixed_runtime\nFROM scratch AS runtime\n"
                    +"COPY --from=fixed_runtime /opt/java/openjdk /opt/java/openjdk\n"
                    +"COPY --from=fixed_runtime /usr/lib/x86_64-linux-gnu /lib/x86_64-linux-gnu\n"
                    +"COPY --from=fixed_runtime /lib64 /lib64\n"
                    +"ENV PATH=/opt/java/openjdk/bin JAVA_HOME=/opt/java/openjdk JAVA_VERSION=jdk-17.0.18+8 LANG=C.UTF-8 LC_ALL=C.UTF-8\n";
            String template=Files.readString(Path.of("evaluation/public/Dockerfile.agent-solve"));
            template=template.replace("ARG BASE_IMAGE\nFROM ${BASE_IMAGE}","FROM runtime");
            check(!template.contains("FROM ${BASE_IMAGE}"),"template line endings rejected");
            Files.writeString(context.resolve("Dockerfile"),runtime+template);
            Files.writeString(context.resolve(".dockerignore"),"*\n!Dockerfile\n!source/\n!source/**\n!tao-plan-agent.jar\n!logback-public-solve.xml\n");
            write(metadata.resolve("preparation.json"),Map.of("task",task.toString(),"baseline",baseline.toString(),"baseImageId",BASE,
                    "verifierImageId",VERIFIER,"jarSha256",sha(jar),"fullBaselineTreeSha256",PublicBenchmarkAgentPipelineRunner.fullTreeHash(baseline,PublicBenchmarkCandidateCollector.Limits.defaults()),
                    "specFingerprint",spec.fingerprint(),"sourceManifestSha256",PublicBenchmarkMain.hash(JSON.writeValueAsBytes(input.sourceManifest()))));
            write(root.resolve("checkpoint.json"),Map.of("status","offline-prepared","providerCalls",0,"containersStarted",0));
            System.out.println("stage12_s3_prepared_no_execution");return;
        }
        check(args[0].equals("bind"),"unsupported action");
        String image=args[2];check(image.matches("sha256:[0-9a-f]{64}"),"unpinned image");
        var preparation=PublicBenchmarkMain.smallJson(root.resolve("metadata/preparation.json"));
        var input=PublicBenchmarkAgentInput.readSolve(root.resolve("metadata/solve-input.json"));var definitions=tools(input);
        Path jar=root.resolve("context/tao-plan-agent.jar"),metadata=root.resolve("metadata");String jarHash=sha(jar);
        var audit=JSON.createObjectNode().put("schemaVersion","public-solve-image-audit-v1").put("sourceOnlyVerified",true)
                .put("agentImageId",image).put("agentJarSha256",jarHash).put("sourceManifestSha256",preparation.path("sourceManifestSha256").asText())
                .put("fullBaselineTreeSha256",preparation.path("fullBaselineTreeSha256").asText());
        write(metadata.resolve("image-audit.json"),audit);
        var a=JSON.createObjectNode().put("schemaVersion","public-solve-authorization-v1").put("approved",true).put("purpose","offline-fake")
                .put("instanceId",input.instanceId()).put("baseCommit",input.baseCommit()).put("specFingerprint",preparation.path("specFingerprint").asText())
                .put("verifierImageId",VERIFIER).put("agentImageId",image).put("agentJarSha256",jarHash).put("harnessJarSha256",jarHash)
                .put("executionIdentitySha256",ID).put("inputDigest",input.digest()).put("inputFileSha256",sha(metadata.resolve("solve-input.json")))
                .put("sourceManifestSha256",preparation.path("sourceManifestSha256").asText()).put("problemSha256",PublicBenchmarkMain.hash(input.problemStatement().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .put("imageAuditSha256",sha(metadata.resolve("image-audit.json"))).put("provider","glm").put("model","glm-4.5-air")
                .put("endpoint",PublicBenchmarkSolveContract.ENDPOINT).put("mode","react").put("repetitions",1).put("outerTimeoutMillis",180000)
                .put("collectorTimeoutMillis",120000).put("verifierTimeoutMillis",300000).put("diskWarningBytes",3L*1024*1024*1024)
                .put("toolsSha256",PublicBenchmarkMain.hash(JSON.writeValueAsBytes(definitions)));
        a.set("tools",JSON.valueToTree(definitions));a.set("budget",JSON.valueToTree(input.budget()));
        a.set("readRoots",JSON.valueToTree(input.readRoots()));a.set("writeRoots",JSON.valueToTree(input.writeRoots()));a.set("protectedPaths",JSON.valueToTree(input.protectedPaths()));
        var egress=List.of("reviewed-problem-statement","scoped-production-source","trial-conversation-and-tool-results");a.set("egressCategories",JSON.valueToTree(egress));
        write(metadata.resolve("approval.json"),a);
        var contract=new PublicBenchmarkSolveContract(PublicBenchmarkSolveContract.VERSION,input.instanceId(),input.baseCommit(),preparation.path("specFingerprint").asText(),
                VERIFIER,image,jarHash,"react",1,"glm","glm-4.5-air",PublicBenchmarkSolveContract.ENDPOINT,input.budget(),180000,input.readRoots(),input.writeRoots(),input.protectedPaths(),
                egress,"approval.json",sha(metadata.resolve("approval.json")));
        Files.writeString(metadata.resolve("contract.json"),contract.toJson());Files.createDirectory(root.resolve("runs"));
        System.out.println("stage12_s3_bound_offline_fake");
    }
    static void budget()throws Exception {
        long free=Files.getFileStore(root).getUsableSpace();
        check(stageSeconds>0 && stageSeconds<=1800 && System.nanoTime()-began<TimeUnit.SECONDS.toNanos(stageSeconds),"stage execution time exceeded");
        check(free>=40L*1024*1024*1024 && freeBefore-free<=3L*1024*1024*1024 && 92196716544L-free<=45L*1024*1024*1024,"stage disk budget exceeded");
    }
    static PublicBenchmarkRunner.DockerControlResult control(List<String> command,Duration timeout)throws Exception {
        budget();
        if(command.get(1).equals("create") || command.get(1).equals("run")) {
            check(containers.size()<9,"container cap exceeded");containers.add(command.get(command.indexOf("--name")+1));
            Files.write(root.resolve("container-manifest.json"),JSON.writeValueAsBytes(containers));
        }
        return PublicBenchmarkModelBroker.boundedControl(command,timeout);
    }
    static PublicBenchmarkMain.SolvePlan plan() {
        Path meta=root.resolve("metadata");
        try{return PublicBenchmarkMain.preflight(meta.resolve("contract.json"),meta.resolve("approval.json"),meta.resolve("image-audit.json"),meta.resolve("solve-input.json"),
                root.resolve("context/tao-plan-agent.jar"),Path.of(PublicBenchmarkMain.smallJson(meta.resolve("preparation.json")).path("task").asText()),root.resolve("context/source"),root.resolve("runs/e2e"));}
        catch(Exception e){throw new IllegalStateException("approved preflight failed");}
    }
    @Test void serialRealDockerBridgeAcceptance()throws Exception {
        root=Path.of(System.getProperty("paicli.public.bridge.output")).toAbsolutePath().normalize();
        assertTrue(root.toString().startsWith("D:\\"));assertTrue(System.getProperty("java.io.tmpdir").startsWith("D:/"));
        began=System.nanoTime();var stageApproval=PublicBenchmarkMain.smallJson(root.resolve("authorization.json"));
        freeBefore=stageApproval.path("startFreeBytes").longValue();stageSeconds=stageApproval.path("maxElapsedSeconds").longValue();
        var plan=plan();var outcomes=new ArrayList<Object>();
        try {
            for(String scenario:List.of("normal","pollution","oversize","backpressure","cancel","kill-attach")) {
                var outcome=probe(plan,scenario);outcomes.add(outcome);write(root.resolve("probe-"+scenario+".json"),outcome);
            }
            var runner=new PublicBenchmarkAgentPipelineRunner((c,t,n)->{throw new AssertionError("mock executor forbidden");},
                    new PublicBenchmarkRunner((c,t,n)->{
                        budget();check(containers.size()<9,"container cap exceeded");containers.add(n);Files.write(root.resolve("container-manifest.json"),JSON.writeValueAsBytes(containers));
                        return PublicBenchmarkRunner.ProcessCommandExecutor.execute(c,t,n);
                    },PublicBenchmarkModelBridgeDockerTest::control),PublicBenchmarkModelBridgeDockerTest::control,PublicBenchmarkCandidateCollector.Limits.defaults());
            var calls=new AtomicInteger();String original=Files.readString(root.resolve("context/source/"+SOURCE));
            var transport=new PublicBenchmarkModelBroker.Transport() {
                public PublicBenchmarkModelBroker.Reply call(PublicBenchmarkModelProtocol.Request r)throws Exception {
                    int i=calls.incrementAndGet();check(i<=2,"unexpected fake call");
                    var response=i==1?new LlmClient.ChatResponse("assistant",null,null,List.of(new LlmClient.ToolCall("marker_write",new LlmClient.ToolCall.Function("write_file",
                            JSON.writeValueAsString(Map.of("path",SOURCE,"content",original+"\n// STAGE12_S3_MARKER\n"))))),11,7,0):new LlmClient.ChatResponse("assistant","Marker complete.",null,9,3);
                    return new PublicBenchmarkModelBroker.Reply(response,new Usage((long)response.inputTokens(),(long)response.outputTokens(),null));
                }
                public void cancel() { }
            };
            var result=runner.runSolve(plan,transport,PublicBenchmarkModelBroker::startMinimal,PublicBenchmarkModelBridgeDockerTest::control);
            assertEquals("public_solve_independently_verified",result.reason());assertEquals("completed",result.flowStatus());
            assertEquals(EvalResult.EvalVerdict.FAIL,result.verifierResult().evalVerdict());assertFalse(result.scoreEligible());
            assertEquals(List.of(SOURCE),result.changedPaths());assertEquals(2,result.usage().knownCalls());
            assertEquals(0,result.usage().unknownCalls());assertTrue(result.agent().stopConfirmed());assertTrue(result.agent().processQuiescent());
            assertEquals(9,containers.size());
            write(root.resolve("acceptance.json"),Map.of("status","PASS","probeCount",6,"containers",containers,"fakeModelCalls",calls.get(),"actualProviderCalls",0,"candidateVerdict","fail","scoreEligible",false));
        } finally {
            var states=new ArrayList<Object>();for(String name:containers) {
                PublicBenchmarkRunner.requireContainerStopped(name,false,PublicBenchmarkModelBroker::boundedControl);
                var state=PublicBenchmarkModelBroker.boundedControl(List.of("docker","inspect","--format={{.State.Running}}",name),Duration.ofSeconds(10));
                assertEquals(0,state.exitCode());assertEquals("false",state.output().trim());states.add(Map.of("name",name,"running",false,"retained",true));
            }
            write(root.resolve("stopped-container-audit.json"),states);
        }
    }
    static Object probe(PublicBenchmarkMain.SolvePlan plan,String scenario)throws Exception {
        Path out=Files.createDirectory(root.resolve("runs/probe-"+scenario)),workspace=Files.createDirectory(out.resolve("workspace"));
        Path classFile=workspace.resolve("probe-classes/com/paicli/eval/PublicBenchmarkModelBridgeDockerTest$Probe.class");Files.createDirectories(classFile.getParent());
        try(var stream=PublicBenchmarkModelBridgeDockerTest.class.getResourceAsStream("PublicBenchmarkModelBridgeDockerTest$Probe.class")){check(stream!=null,"probe class missing");Files.copy(stream,classFile);}
        String session=UUID.randomUUID().toString().replace("-","");var request=new PublicBenchmarkAgentRunner.SolveRequest(plan.inputFile(),workspace,plan.contract().agentImageId(),
                Duration.ofSeconds(90),PublicBenchmarkAgentRunner.ResourceLimits.defaults(),Map.of("LANG","C.UTF-8","LC_ALL","C.UTF-8","TZ","Etc/UTC"),session,ID,plan.input().digest());
        var production=PublicBenchmarkAgentRunner.prepareSolveCreate(request);var command=new ArrayList<>(production.command());
        int image=command.indexOf(request.imageId());command.subList(image+1,command.size()).clear();
        command.addAll(List.of("java","-Dlogback.configurationFile=/opt/taoplan/logback-public-solve.xml","-Duser.home=/tmp/taoplan-home","-Djava.io.tmpdir=/tmp",
                "-cp","/workspace/probe-classes:/opt/taoplan/tao-plan-agent.jar","com.paicli.eval.PublicBenchmarkModelBridgeDockerTest$Probe",scenario,session,ID,plan.contract().agentJarSha256()));
        var prepared=new PublicBenchmarkAgentRunner.PreparedRun(command,production.timeout(),production.containerName());
        var dispatched=new AtomicInteger();var cancelled=new CountDownLatch(1);var process=new AtomicReference<Process>();
        var transport=new PublicBenchmarkModelBroker.Transport() {
            public PublicBenchmarkModelBroker.Reply call(PublicBenchmarkModelProtocol.Request r)throws Exception {
                dispatched.incrementAndGet();
                if(scenario.equals("cancel") || scenario.equals("kill-attach")) {
                    if(scenario.equals("kill-attach")){Process owned=process.get();check(owned!=null,"attach missing");owned.destroyForcibly();}
                    cancelled.await(20,TimeUnit.SECONDS);throw new IOException("fixed_fake_cancelled");
                }
                String answer=scenario.equals("backpressure")?"X".repeat(1024*1024):"PUBLIC_REPLY";
                return new PublicBenchmarkModelBroker.Reply(new LlmClient.ChatResponse("assistant",answer,null,5,2),new Usage(5L,2L,null));
            }
            public void cancel(){cancelled.countDown();}
        };
        Path ledger=out.resolve("host-usage.jsonl");PublicBenchmarkModelBroker.DockerSession result;
        try(var journal=new PublicBenchmarkModelBroker.FileJournal(ledger,8)) {
            result=PublicBenchmarkModelBroker.runDocker(prepared,request,new PublicBenchmarkModelBroker.Limits(8,60000,15000,10000,2000),plan.tools(),transport,journal,
                    c->{var p=PublicBenchmarkModelBroker.startMinimal(c);process.set(p);return p;},PublicBenchmarkModelBridgeDockerTest::control);
        }
        var recovery=PublicBenchmarkModelBroker.recover(ledger,session,ID,8);
        write(out.resolve("probe-observation.json"),Map.of("agent",result,"usage",recovery,"actualProviderCalls",0));
        assertTrue(result.stopConfirmed(),scenario+" stop confirmation");assertNotNull(result.broker(),scenario+" broker started");assertTrue(result.processQuiescent(),scenario+" process quiescence");
        if(scenario.equals("normal")){assertTrue(result.broker().completed());assertEquals(0,result.attachExitCode());assertEquals(1,recovery.knownCalls());assertEquals(1,dispatched.get());}
        else {assertFalse(result.broker().completed(),scenario);if(scenario.equals("pollution") || scenario.equals("oversize")){assertEquals(0,dispatched.get());}
            else if(scenario.equals("backpressure")){assertEquals(1,recovery.knownCalls());assertEquals(0,recovery.unknownCalls());}
            else {assertEquals(1,dispatched.get());assertEquals(1,recovery.unknownCalls());}}
        assertFalse(Files.readString(ledger).contains("PRIVATE_"));
        return Map.of("scenario",scenario,"status","PASS","container",prepared.containerName(),"agent",result,"usage",recovery,"actualProviderCalls",0,"retained",true);
    }
    /** Synthetic container program only. No key, HTTP, shell, fixture grader, or arbitrary host path. */
    public static class Probe {
        public static void main(String[] args)throws Exception {
            String scenario=args[0],session=args[1],identity=args[2];
            if(scenario.equals("pollution")){System.out.print("PRIVATE_PROTOCOL_CANARY");System.out.flush();Thread.sleep(60000);return;}
            if(scenario.equals("oversize")){var out=new DataOutputStream(new FileOutputStream(FileDescriptor.out));out.writeInt(0x54504c31);out.writeInt(MAX_FRAME+1);out.flush();Thread.sleep(60000);return;}
            try(var connection=new Connection(new FileInputStream(FileDescriptor.in),new FileOutputStream(FileDescriptor.out),()->{})) {
                if(scenario.equals("normal")) {
                    for(String path:List.of("/gold.patch","/test.patch","/testbed","/source/.git","/source/javaparser-core/src/test","/root/.m2","/usr/share/maven","/var/run/docker.sock","/run/docker.sock","/host"))
                        if(Files.exists(Path.of(path)))throw new IOException("isolation_probe_rejected");
                    for(String name:System.getenv().keySet())if(name.matches("(?i).*(key|token|secret|password|credential).*"))throw new IOException("env_probe_rejected");
                    String jarHash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of("/opt/taoplan/tao-plan-agent.jar"))));
                    if(!jarHash.equals(args[3]))throw new IOException("jar_probe_rejected");
                    try(var files=Files.walk(Path.of("/source"))) {if(files.filter(Files::isRegularFile).count()!=1)throw new IOException("source_projection_rejected");}
                    System.err.print("PRIVATE_STDERR_CANARY");System.err.flush();
                    try(var proxy=new PublicBenchmarkProxyLlm(connection,session,identity,10000)) {
                        var reply=proxy.chat(List.of(LlmClient.Message.user("PRIVATE_REQUEST_CANARY")),List.of());
                        if(!"PUBLIC_REPLY".equals(reply.content()))throw new IOException("roundtrip_rejected");proxy.finish();
                    }
                } else {
                    var hello=connection.receive(10000);if(!hello.type().equals("hello"))throw new IOException("hello_rejected");
                    connection.send(ready(session,identity),10000);connection.send(request(session,1,List.of(LlmClient.Message.user("PRIVATE_REQUEST_CANARY")),List.of()),10000);
                    if(scenario.equals("cancel")){Thread.sleep(1000);connection.send(cancel(session,1),1000);}
                    Thread.sleep(60000);
                }
            } catch(Exception ignored){System.exit(2);}
        }
    }
}