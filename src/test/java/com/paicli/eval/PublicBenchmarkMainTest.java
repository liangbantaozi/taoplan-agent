package com.paicli.eval;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paicli.llm.LlmClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.paicli.eval.PublicBenchmarkModelProtocol.JSON;

class PublicBenchmarkMainTest {
    @TempDir Path temp;
    static final String ROOT=PublicBenchmarkSolveContract.SOURCE_ROOT, SOURCE=ROOT+"Example.java";
    static final String AGENT="sha256:"+"a".repeat(64), VERIFIER="sha256:"+"b".repeat(64), ID="c".repeat(64);
    static final String ORIGINAL="class Example { int answer=1; }\n";
    record Fixture(Path contractFile,Path approvalFile,Path auditFile,Path inputFile,Path jar,Path task,Path source,Path work,
                   PublicBenchmarkSolveContract contract,PublicBenchmarkAgentInput.SolveInput input,List<LlmClient.Tool> tools) {
        PublicBenchmarkMain.SolvePlan plan() {return PublicBenchmarkMain.preflight(contractFile,approvalFile,auditFile,inputFile,jar,task,source,work);}
        void approval(ObjectNode value) throws Exception {
            Files.write(approvalFile,JSON.writeValueAsBytes(value));
            var c=contract;
            var replacement=new PublicBenchmarkSolveContract(c.schemaVersion(),c.instanceId(),c.baseCommit(),c.specFingerprint(),c.verifierImageId(),
                    c.agentImageId(),c.agentJarSha256(),c.mode(),c.repetitions(),c.provider(),c.model(),c.endpoint(),c.budget(),c.outerTimeoutMillis(),
                    c.readRoots(),c.writeRoots(),c.protectedPaths(),c.egressCategories(),c.authorizationRef(),PublicBenchmarkMain.hash(Files.readAllBytes(approvalFile)));
            Files.writeString(contractFile,replacement.toJson());
        }
    }
    static Fixture fixture(Path area) throws Exception {
        Files.createDirectories(area);
        Path metadata=Files.createDirectory(area.resolve("metadata")),source=Files.createDirectory(area.resolve("source")),task=Files.createDirectory(area.resolve("task"));
        Path runs=Files.createDirectory(area.resolve("runs")),work=runs.resolve("run");
        Files.createDirectories(source.resolve(SOURCE).getParent());Files.writeString(source.resolve(SOURCE),ORIGINAL);
        var identity=PublicBenchmarkTaskSpec.identity(PublicBenchmarkSolveContract.TASK);
        Files.writeString(task.resolve("task.yaml"),"instance_id: "+identity.id()+"\nbase_commit: "+identity.commit()+"\nrepo: "+identity.repo()+"\n");
        Files.writeString(task.resolve("test.patch"),"synthetic-test-patch");
        byte[] tests=JSON.writeValueAsBytes(Map.of("FAIL_TO_PASS",List.of("com.github.javaparser.ast.NodeTest#findNodeByRange"),
                "PASS_TO_PASS",List.of("com.github.javaparser.ast.NodePositionTest#packageProtectedClassShouldHavePositionSet")));
        Files.write(task.resolve("tests.json"),tests);
        var prep=JSON.createObjectNode().put("schemaVersion","public-task-preparation-v1").put("instanceId",identity.id()).put("repo",identity.repo())
                .put("baseCommit",identity.commit()).put("disposition","accepted-offline-mock").put("smokeSource",SOURCE)
                .put("testsSha256",PublicBenchmarkMain.hash(tests)).put("baselineResult","baseline.json").put("goldResult","gold.json")
                .put("candidateControlResult","candidate.json");prep.set("productionRoots",JSON.valueToTree(List.of(ROOT)));
        Files.write(task.resolve(PublicBenchmarkTaskSpec.PREPARATION_FILE),JSON.writeValueAsBytes(prep));
        var spec=PublicBenchmarkTaskSpec.load(task);
        Path verifierIdentity=task.resolve("verifier-image.json");Files.write(verifierIdentity,JSON.writeValueAsBytes(Map.of("imageId",VERIFIER)));
        for(var mode:Map.of("baseline","baseline.json","gold","gold.json","mock-candidate","candidate.json").entrySet())
            Files.write(task.resolve(mode.getValue()),JSON.writeValueAsBytes(Map.of("taskId",identity.id(),"mode","public-"+mode.getKey(),
                    "runStatus","completed","evalVerdict","pass","llmCalls",List.of(),"evidence",List.of(
                    Map.of("type","taskSpecFingerprint","summary",spec.fingerprint()),Map.of("type","imageIdentity","summary",verifierIdentity.toString())))));
        var budget=new EvalCase.Budget(8,20000,12,30000);
        byte[] bytes=Files.readAllBytes(source.resolve(SOURCE));
        var input=new PublicBenchmarkAgentInput.SolveInput(PublicBenchmarkAgentInput.SOLVE_VERSION,identity.id(),identity.commit(),"react",
                "Correct the authorized Java source.",ID,budget,List.of(ROOT),List.of(ROOT),List.of("javaparser-core/src/test/"),
                List.of(new PublicBenchmarkAgentInput.SourceFile(SOURCE,PublicBenchmarkMain.hash(bytes),bytes.length)));
        Path inputFile=metadata.resolve("solve-input.json");Files.write(inputFile,JSON.writeValueAsBytes(input));
        Path jar=metadata.resolve("reviewed.jar");Files.writeString(jar,"synthetic-reviewed-runtime");String jarHash=PublicBenchmarkMain.hash(Files.readAllBytes(jar));
        String manifestHash=PublicBenchmarkMain.hash(JSON.writeValueAsBytes(input.sourceManifest()));
        Path audit=metadata.resolve("image-audit.json");Files.write(audit,JSON.writeValueAsBytes(Map.of("schemaVersion","public-solve-image-audit-v1",
                "sourceOnlyVerified",true,"agentImageId",AGENT,"agentJarSha256",jarHash,"sourceManifestSha256",manifestHash,
                "fullBaselineTreeSha256",PublicBenchmarkAgentPipelineRunner.fullTreeHash(source,PublicBenchmarkCandidateCollector.Limits.defaults()))));
        var tools=PublicBenchmarkModelProtocol.TOOL_NAMES.stream().sorted().map(name -> new LlmClient.Tool(name,"authorized operation",
                JSON.createObjectNode().put("type","object"))).toList();
        var approval=JSON.createObjectNode().put("schemaVersion","public-solve-authorization-v1").put("approved",true).put("purpose","offline-fake")
                .put("instanceId",identity.id()).put("baseCommit",identity.commit()).put("specFingerprint",spec.fingerprint())
                .put("verifierImageId",VERIFIER).put("agentImageId",AGENT).put("agentJarSha256",jarHash).put("harnessJarSha256",jarHash)
                .put("executionIdentitySha256",ID).put("inputDigest",input.digest()).put("inputFileSha256",PublicBenchmarkMain.hash(Files.readAllBytes(inputFile)))
                .put("sourceManifestSha256",manifestHash).put("problemSha256",PublicBenchmarkMain.hash(input.problemStatement().getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .put("imageAuditSha256",PublicBenchmarkMain.hash(Files.readAllBytes(audit))).put("provider","glm").put("model","glm-4.5-air")
                .put("endpoint",PublicBenchmarkSolveContract.ENDPOINT).put("mode","react").put("repetitions",1).put("outerTimeoutMillis",120000)
                .put("collectorTimeoutMillis",10000).put("verifierTimeoutMillis",10000).put("diskWarningBytes",1024L*1024*1024)
                .put("toolsSha256",PublicBenchmarkMain.hash(JSON.writeValueAsBytes(tools)));
        approval.set("tools",JSON.valueToTree(tools));approval.set("budget",JSON.valueToTree(budget));approval.set("readRoots",JSON.valueToTree(input.readRoots()));
        approval.set("writeRoots",JSON.valueToTree(input.writeRoots()));approval.set("protectedPaths",JSON.valueToTree(input.protectedPaths()));
        var egress=List.of("reviewed-problem-statement","scoped-production-source","trial-conversation-and-tool-results");
        approval.set("egressCategories",JSON.valueToTree(egress));
        Path approvalFile=metadata.resolve("approval.json");Files.write(approvalFile,JSON.writeValueAsBytes(approval));
        var contract=new PublicBenchmarkSolveContract(PublicBenchmarkSolveContract.VERSION,identity.id(),identity.commit(),spec.fingerprint(),VERIFIER,AGENT,
                jarHash,"react",1,"glm","glm-4.5-air",PublicBenchmarkSolveContract.ENDPOINT,budget,120000,List.of(ROOT),List.of(ROOT),input.protectedPaths(),
                egress,"approval.json",PublicBenchmarkMain.hash(Files.readAllBytes(approvalFile)));
        Path contractFile=metadata.resolve("contract.json");Files.writeString(contractFile,contract.toJson());
        return new Fixture(contractFile,approvalFile,audit,inputFile,jar,task,source,work,contract,input,tools);
    }
    @Test void approvedPreflightBindsIndependentIdentitiesAndStartsNothing() throws Exception {
        var f=fixture(temp);var plan=f.plan();assertEquals("offline-fake",plan.purpose());assertEquals(4,plan.tools().size());
        assertFalse(Files.exists(f.work()));assertEquals(f.input().digest(),plan.input().digest());
    }
    @Test void rejectedApprovalAndUnknownFieldRemainClosedEvenWithMatchingHash() throws Exception {
        for(String field:List.of("approved","extra")) {
            var f=fixture(temp.resolve(field));var a=(ObjectNode)PublicBenchmarkMain.smallJson(f.approvalFile());
            if(field.equals("approved"))a.put(field,false);else a.put(field,"PRIVATE_ERROR_CANARY");f.approval(a);
            var e=assertThrows(IllegalArgumentException.class,f::plan);assertEquals("public_solve_preflight_rejected",e.getMessage());assertNull(e.getCause());
            assertFalse(Files.exists(f.work()));
        }
    }
    @Test void sourceJarImageAuditAndControlTamperingBlockBeforeOutput() throws Exception {
        for(String target:List.of("source","jar","audit","control")) {
            var f=fixture(temp.resolve(target));
            Path p=switch(target){case "source"->f.source().resolve(SOURCE);case "jar"->f.jar();case "audit"->f.auditFile();default->f.task().resolve("baseline.json");};
            Files.writeString(p,"PRIVATE_ERROR_CANARY");assertThrows(IllegalArgumentException.class,f::plan);assertFalse(Files.exists(f.work()));
        }
    }
    @Test void toolSchemaAndSeparateExecutionBudgetMustMatchApproval() throws Exception {
        for(String field:List.of("toolsSha256","verifierTimeoutMillis","collectorTimeoutMillis","diskWarningBytes")) {
            var f=fixture(temp.resolve(field));var a=(ObjectNode)PublicBenchmarkMain.smallJson(f.approvalFile());
            if(field.endsWith("Sha256"))a.put(field,"0".repeat(64));else a.put(field,0);f.approval(a);
            assertThrows(IllegalArgumentException.class,f::plan);
        }
    }
    @Test void outputCannotOverlapOperatorMetadataOrAlreadyExist() throws Exception {
        var f=fixture(temp);Files.createDirectory(f.work());assertThrows(IllegalArgumentException.class,f::plan);
        assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.preflight(f.contractFile(),f.approvalFile(),f.auditFile(),f.inputFile(),
                f.jar(),f.task(),f.source(),f.source().resolve("nested-run")));
    }
    @Test void solveArgumentsRejectUnknownDuplicateMissingAndCredentialFields() {
        var good=new String[]{"--solve-contract","a","--solve-authorization","b","--solve-image-audit","c","--solve-input","d",
                "--solve-jar","e","--solve-source","f","--task-dir","g","--work-dir","h"};
        assertEquals(8,PublicBenchmarkMain.solveArguments(good).size());
        var bad=good.clone();bad[2]="--solve-contract";assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.solveArguments(bad));
        var secret=good.clone();secret[2]="--api-key";assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.solveArguments(secret));
        assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.solveArguments(new String[0]));
    }

    static final String KEY_CANARY="SYNTHETIC_GLM_KEY_CANARY_0123456789";
    static String[] liveArgs(Fixture f) {
        return new String[]{"--solve-execute","live-pilot","--solve-contract",f.contractFile().toString(),"--solve-authorization",f.approvalFile().toString(),
                "--solve-image-audit",f.auditFile().toString(),"--solve-input",f.inputFile().toString(),"--solve-jar",f.jar().toString(),
                "--solve-source",f.source().toString(),"--task-dir",f.task().toString(),"--work-dir",f.work().toString()};
    }
    static Fixture liveFixture(Path area) throws Exception {
        var f=fixture(area);var a=(ObjectNode)PublicBenchmarkMain.smallJson(f.approvalFile());a.put("purpose","live-pilot");f.approval(a);return f;
    }
    /** Counting fakes: no real key file, provider, process or Docker is reachable from these dependencies. */
    static final class Fakes implements PublicBenchmarkModelBroker.Transport {
        int harness, keys, transports, executions, cancels; String receivedKey; PublicBenchmarkMain.SolvePlan plan;
        String runningHash; boolean executorFails;
        Fakes(String runningHash) {this.runningHash=runningHash;}
        @Override public PublicBenchmarkModelBroker.Reply call(PublicBenchmarkModelProtocol.Request request) {throw new AssertionError("no call");}
        @Override public void cancel() {cancels++;}
        PublicBenchmarkMain.LiveDependencies deps() {
            return new PublicBenchmarkMain.LiveDependencies(()->{harness++;return runningHash;},()->{keys++;return KEY_CANARY;},
                    key->{transports++;receivedKey=key;return this;},
                    (p,t)->{executions++;plan=p;assertSame(this,t);if(executorFails)throw new IllegalStateException(KEY_CANARY);
                        return new PublicBenchmarkAgentPipelineRunner.SolvePipelineResult(p.work(),"completed","fake",false,null,null,null,List.of(),null);});
        }
    }
    @Test void liveArgumentsRequireExplicitLivePilotAndExactKeys() throws Exception {
        var good=liveArgs(fixture(temp));assertEquals(9,PublicBenchmarkMain.liveArguments(good).size());
        var fake=good.clone();fake[1]="offline-fake";
        var duplicate=good.clone();duplicate[4]="--solve-contract";
        var credential=good.clone();credential[4]="--api-key";
        var withoutFlag=Arrays.copyOfRange(good,2,good.length);
        var extra=Arrays.copyOf(good,good.length+2);extra[good.length]="--glm-api-key";extra[good.length+1]=KEY_CANARY;
        for(var bad:List.of(fake,duplicate,credential,withoutFlag,extra,new String[0])) {
            var e=assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.liveArguments(bad));
            assertEquals(PublicBenchmarkMain.LIVE_REJECTED,e.getMessage());assertNull(e.getCause());
        }
    }
    @Test void everyFailedGateRejectsBeforeKeyTransportOrExecution() throws Exception {
        for(String gate:List.of("arguments","offline-purpose","preflight","harness-mismatch","harness-error","harness-null")) {
            var f=gate.equals("offline-purpose")?fixture(temp.resolve(gate)):liveFixture(temp.resolve(gate));
            String jarHash=PublicBenchmarkMain.hash(Files.readAllBytes(f.jar()));
            var fakes=new Fakes(switch(gate){case "harness-mismatch"->"0".repeat(64);case "harness-null"->null;default->jarHash;});
            var deps=fakes.deps();
            if(gate.equals("harness-error"))deps=new PublicBenchmarkMain.LiveDependencies(()->{throw new IllegalStateException(KEY_CANARY);},deps.keys(),deps.transports(),deps.executor());
            if(gate.equals("preflight"))Files.writeString(f.source().resolve(SOURCE),"tampered");
            var args=liveArgs(f);if(gate.equals("arguments"))args[1]="live";
            var finalDeps=deps;var finalArgs=args;
            var e=assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.executeLive(finalArgs,finalDeps));
            assertEquals(PublicBenchmarkMain.LIVE_REJECTED,e.getMessage(),gate);assertNull(e.getCause());
            assertEquals(0,fakes.keys,gate);assertEquals(0,fakes.transports,gate);assertEquals(0,fakes.executions,gate);
            assertFalse(Files.exists(f.work()),gate);
            if(gate.equals("arguments") || gate.equals("offline-purpose") || gate.equals("preflight"))assertEquals(0,fakes.harness,gate);
        }
    }
    @Test void approvedLivePilotReadsKeyOnceAfterGatesAndCancelsTransport() throws Exception {
        var f=liveFixture(temp);var fakes=new Fakes(PublicBenchmarkMain.hash(Files.readAllBytes(f.jar())));
        var result=PublicBenchmarkMain.executeLive(liveArgs(f),fakes.deps());
        assertEquals("completed",result.flowStatus());assertEquals(1,fakes.harness);assertEquals(1,fakes.keys);
        assertEquals(1,fakes.transports);assertEquals(1,fakes.executions);assertEquals(1,fakes.cancels);
        assertEquals(KEY_CANARY,fakes.receivedKey);assertEquals("live-pilot",fakes.plan.purpose());assertFalse(Files.exists(f.work()));
        assertFalse(fakes.plan.toString().contains(KEY_CANARY));
    }
    @Test void executionFailureIsFixedRedactedAndStillCancelsTransport() throws Exception {
        var f=liveFixture(temp);var fakes=new Fakes(PublicBenchmarkMain.hash(Files.readAllBytes(f.jar())));fakes.executorFails=true;
        var e=assertThrows(IllegalStateException.class,()->PublicBenchmarkMain.executeLive(liveArgs(f),fakes.deps()));
        assertEquals(PublicBenchmarkMain.LIVE_FAILED,e.getMessage());assertNull(e.getCause());assertEquals(1,fakes.cancels);
        var deps=fakes.deps();var keyFails=new PublicBenchmarkMain.LiveDependencies(deps.harness(),()->{throw new IllegalArgumentException(KEY_CANARY);},
                deps.transports(),deps.executor());
        var k=assertThrows(IllegalStateException.class,()->PublicBenchmarkMain.executeLive(liveArgs(f),keyFails));
        assertEquals(PublicBenchmarkMain.LIVE_FAILED,k.getMessage());assertNull(k.getCause());assertEquals(1,fakes.transports);
    }
    @Test void syntheticDotenvYieldsOnlyTheSingleGlmKey() throws Exception {
        Path env=temp.resolve("synthetic.env");
        Files.writeString(env,"# comment\nDEEPSEEK_API_KEY=other-key\nGLM_API_KEY_BACKUP=backup\nGLM_API_KEY = \""+KEY_CANARY+"\"\r\nSTEP_API_KEY=x\n");
        assertEquals(KEY_CANARY,PublicBenchmarkMain.readGlmKey(env));
        Files.writeString(env,"GLM_API_KEY='"+KEY_CANARY+"'");assertEquals(KEY_CANARY,PublicBenchmarkMain.readGlmKey(env));
    }
    @Test void syntheticDotenvRejectionsAreFixedAndNeverFallBack() throws Exception {
        var cases=new LinkedHashMap<String,byte[]>();
        cases.put("missing","DEEPSEEK_API_KEY=other\nGLM_KEY=x\n".getBytes());
        cases.put("duplicate",("GLM_API_KEY="+KEY_CANARY+"\nGLM_API_KEY="+KEY_CANARY+"\n").getBytes());
        cases.put("empty","GLM_API_KEY=\n".getBytes());
        cases.put("inner-space",("GLM_API_KEY="+KEY_CANARY+" extra\n").getBytes());
        cases.put("non-ascii",("GLM_API_KEY="+KEY_CANARY+"\u00e9\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        cases.put("malformed",new byte[]{'G','L','M','_','A','P','I','_','K','E','Y','=',(byte)0xC3});
        cases.put("oversize",("GLM_API_KEY="+KEY_CANARY+"\n"+"#".repeat(70*1024)).getBytes());
        for(var c:cases.entrySet()) {
            Path env=temp.resolve(c.getKey()+".env");Files.write(env,c.getValue());
            var e=assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.readGlmKey(env),c.getKey());
            assertEquals("public_solve_key_rejected",e.getMessage());assertNull(e.getCause());
        }
        Path directory=Files.createDirectory(temp.resolve("dir.env"));
        assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.readGlmKey(directory));
        assertThrows(IllegalArgumentException.class,()->PublicBenchmarkMain.readGlmKey(temp.resolve("absent.env")));
    }
    @Test void productionGateConstantsAreFixedAndClassDirectoryHarnessIsRejected() throws Exception {
        assertEquals("paicli.public.solve.env",PublicBenchmarkMain.LIVE_ENV_PROPERTY);
        String previous=System.getProperty(PublicBenchmarkMain.LIVE_ENV_PROPERTY);
        try {
            System.clearProperty(PublicBenchmarkMain.LIVE_ENV_PROPERTY);
            var missing=assertThrows(IllegalArgumentException.class,PublicBenchmarkMain::resolveLiveEnvFile);
            assertEquals("public_solve_key_rejected",missing.getMessage());assertNull(missing.getCause());
            System.setProperty(PublicBenchmarkMain.LIVE_ENV_PROPERTY,"   ");
            var blank=assertThrows(IllegalArgumentException.class,PublicBenchmarkMain::resolveLiveEnvFile);
            assertEquals("public_solve_key_rejected",blank.getMessage());assertNull(blank.getCause());
            System.setProperty(PublicBenchmarkMain.LIVE_ENV_PROPERTY,".env");
            var relative=assertThrows(IllegalArgumentException.class,PublicBenchmarkMain::resolveLiveEnvFile);
            assertEquals("public_solve_key_rejected",relative.getMessage());assertNull(relative.getCause());
            Path env=temp.resolve("explicit.env").toAbsolutePath();
            Files.writeString(env,"GLM_API_KEY="+KEY_CANARY+"\n");
            System.setProperty(PublicBenchmarkMain.LIVE_ENV_PROPERTY,env.toString());
            assertEquals(env,PublicBenchmarkMain.resolveLiveEnvFile());
            assertEquals(KEY_CANARY,PublicBenchmarkMain.readGlmKey(PublicBenchmarkMain.resolveLiveEnvFile()));
        } finally {
            if(previous==null)System.clearProperty(PublicBenchmarkMain.LIVE_ENV_PROPERTY);
            else System.setProperty(PublicBenchmarkMain.LIVE_ENV_PROPERTY,previous);
        }
        assertThrows(Exception.class,PublicBenchmarkMain::runningJarSha256);
    }
}
