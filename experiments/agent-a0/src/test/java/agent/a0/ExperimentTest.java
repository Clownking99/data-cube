package agent.a0;

import org.junit.jupiter.api.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ExperimentTest {
    final Path fixture=Path.of("fixtures/report-v1.json").toAbsolutePath();
    Path output(String name)throws Exception{Path p=Path.of(System.getProperty("a0.output"),name);Files.createDirectories(p);return p;}
    Map<String,Object> arguments(String key,Object value){var args=new LinkedHashMap<>(Experiment.args());args.put(key,value);return args;}
    ToolGate gate()throws Exception{return new ToolGate("run-demo",Json.object(Files.readString(fixture)),8,4096,8);}

    @Test void rootDefinedArithmeticMatchesWithoutExpectedInputConsumption()throws Exception{
        var fixtureData=Json.object(Files.readString(fixture));var result=ReportFixture.monthly(fixtureData);
        assertEquals(fixtureData.get("expectedRows"),result.get("rows"));assertEquals(fixtureData.get("expectedUnallocated"),result.get("unallocated"));assertEquals(fixtureData.get("expectedWarnings"),result.get("warnings"));
        fixtureData.put("expectedRows",List.of());assertEquals(4,Json.rows(ReportFixture.monthly(fixtureData).get("rows")).size());
    }
    @Test void responsesAndChatRoundTripsUseRealSdkProcessAndPreserveToolIds()throws Exception{
        for(String style:List.of("responses","chat")){
            Path out=output(style);
            try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),style,"normal")){
                assertEquals(new HashSet<>(ToolGate.TOOLS),new HashSet<>(mcp.client.listTools().tools().stream().map(t->t.name()).toList()));
                for(var tool:mcp.client.listTools().tools()){assertEquals(false,tool.inputSchema().get("additionalProperties"));assertEquals(ToolGate.schema(tool.name()),tool.inputSchema());}
                var result=new ModelLoop.Host(mcp,model.uri(),style,true,true).run();assertEquals("COMPLETED",result.get("status"));assertEquals(true,result.get("complete"));assertEquals(4,Json.rows(Json.map(Json.map(result.get("lastResult")).get("data")).get("rows")).size());
                String second=Files.readString(out.resolve("http/http-2-request.json"));assertTrue(second.contains("call-1"));if(style.equals("responses"))assertTrue(second.contains("previous_response_id"));
                Json.write(out.resolve("result.json"),result);
            }
            var exit=Json.object(Files.readString(out.resolve("mcp/process-exit.json")));assertEquals(true,exit.get("actualExited"));assertEquals(0,exit.get("actualExit"));assertEquals(true,exit.get("naturalExitBeforeSdkClose"));assertEquals(false,exit.get("harnessForced"));assertTrue(Files.size(out.resolve("mcp/stdio-in.bin"))>0);assertTrue(Files.size(out.resolve("mcp/stdio-out.bin"))>0);
        }
    }
    @Test void missingMetricStopsBeforeAnyPreviewQuery()throws Exception{
        Path out=output("clarify");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","clarify")){
            var result=new ModelLoop.Host(mcp,model.uri(),"responses",true,true).run();assertEquals("WAITING_USER",result.get("status"));assertEquals(0,result.get("queries"));assertFalse(Files.readString(out.resolve("mcp/stdio-in.bin")).contains("preview_query"));Json.write(out.resolve("result.json"),result);
        }
    }
    @Test void truncatedPreviewRemainsIncompleteThroughStatusAndFinalAnswer()throws Exception{
        Path out=output("truncated");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),2,512,"normal");var model=new ModelLoop(out.resolve("http"),"responses","normal")){
            var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);var result=host.run();assertEquals(false,result.get("complete"));var last=Json.map(result.get("lastResult"));assertEquals(2,last.get("rowCount"));assertEquals(true,last.get("truncated"));
            var status=mcp.call("get_job_status",arguments("resultRef",last.get("resultRef")));assertEquals(false,status.get("complete"));assertEquals(true,status.get("truncated"));assertEquals(false,Json.map(status.get("data")).get("complete"));Json.write(out.resolve("result.json"),result);Json.write(out.resolve("status.json"),status);
        }
    }
    @Test void malformedHalfAndOversizedModelResponsesExecuteZeroTools()throws Exception{
        for(String scenario:List.of("half","huge","sse-half")){
            Path out=output(scenario);try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses",scenario)){
                var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);assertThrows(Exception.class,host::run);assertEquals(0,host.executions);assertFalse(Files.readString(out.resolve("mcp/stdio-in.bin")).contains("tools/call"));
            }
        }
    }
    @Test void multipleCallsAreRejectedForBothShapesBeforeAnyExecution()throws Exception{
        for(String style:List.of("responses","chat")){Path out=output("multi-"+style);try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),style,"multi")){
            var host=new ModelLoop.Host(mcp,model.uri(),style,true,true);var error=assertThrows(IllegalArgumentException.class,host::run);assertEquals("MULTIPLE_CALLS_NOT_SUPPORTED",error.getMessage());assertEquals(0,host.executions);
        }}
    }
    @Test void stalledHttpBodyTimesOutAndSettlesWithoutToolExecution()throws Exception{
        Path out=output("stall-body");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","stall-body")){
            var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);long start=System.nanoTime();assertThrows(Exception.class,host::run);assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime()-start)<5);assertTrue(Files.exists(out.resolve("http/body-stalled")));assertEquals(0,host.executions);
        }
    }
    @Test void serviceRejectsUnknownFieldsToolsScopeAndHandles()throws Exception{
        var gate=gate();assertEquals("UNKNOWN_TOOL",gate.invoke("shell",Experiment.args()).get("reason"));assertEquals("UNKNOWN_FIELD",gate.invoke("search_catalog",arguments("approval",true)).get("reason"));
        var denied=arguments("query","ignored");denied.put("schema","SECRET");assertEquals("SCHEMA_DENIED",gate.invoke("search_catalog",denied).get("reason"));
        var stale=arguments("query","ignored");stale.put("configRevision","cfg-old");assertEquals("STALE_SCOPE",gate.invoke("search_catalog",stale).get("reason"));
        assertEquals("UNKNOWN_HANDLE",gate.invoke("get_job_status",arguments("resultRef","opaque:other-run:1")).get("reason"));
        assertEquals("ARGUMENT_BYTES",gate.invoke("search_catalog",arguments("query","x".repeat(3000))).get("reason"));assertEquals(0,gate.queries);
        assertEquals("METRIC_ID_REQUIRED",gate.invoke("get_metric_definition",Experiment.args()).get("reason"));
    }
    @Test void repeatIdIsReplayedButInvalidScopePolicyAndCallBudgetsStillReject()throws Exception{
        Path out=output("replay");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","normal")){
            var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);String raw=Json.text(arguments("query","Orders"));var first=host.invoke("same","search_catalog",raw);var again=host.invoke("same","search_catalog",raw);assertEquals(first.get("data"),again.get("data"));assertEquals(1,host.executions);assertEquals(2,host.calls);
            assertEquals("same",again.get("requestId"));host.metadataSend=false;assertThrows(IllegalArgumentException.class,()->host.invoke("same","search_catalog",raw));host.metadataSend=true;
            assertThrows(IllegalArgumentException.class,()->host.invoke("same","search_catalog",Json.text(arguments("query","Lines"))));host.valid=false;assertThrows(IllegalArgumentException.class,()->host.invoke("same","search_catalog",raw));host.valid=true;
            while(host.calls<8)host.invoke("same","search_catalog",raw);assertThrows(IllegalArgumentException.class,()->host.invoke("same","search_catalog",raw));assertEquals(1,host.executions);
        }
    }
    @Test void independentSendPoliciesPreventInitialMetadataAndPreviewResultSending()throws Exception{
        Path out=output("policy");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","normal")){
            var off=new ModelLoop.Host(mcp,model.uri(),"responses",false,true);assertThrows(IllegalArgumentException.class,off::run);assertEquals(0,model.turns);
            var previewOff=new ModelLoop.Host(mcp,model.uri(),"responses",true,false);assertThrows(IllegalArgumentException.class,previewOff::run);assertEquals(1,previewOff.executions);assertFalse(Files.readString(out.resolve("mcp/stdio-in.bin")).contains("preview_query"));
        }
    }
    @Test void actualPreviewHandleCannotLeakViaStatusAfterPolicyRevocation()throws Exception{
        Path out=output("status-policy");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),2,512,"normal");var model=new ModelLoop(out.resolve("http"),"responses","normal")){
            var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);var args=arguments("queryId","monthly_sales_v1");args.put("bindings",Map.of());var preview=host.invoke("preview","preview_query",Json.text(args));host.previewSend=false;
            assertThrows(IllegalArgumentException.class,()->host.invoke("status","get_job_status",Json.text(arguments("resultRef",preview.get("resultRef")))));assertEquals(1,host.executions);
        }
    }
    @Test void rowByteBudgetAndPhysicalServerHandleIsolationAreEnforced()throws Exception{
        Path out=output("bytes-handles");try(var first=new McpFixture(fixture,out.resolve("first"),8,2,"normal");var second=new McpFixture(fixture,out.resolve("second"),8,4096,"normal")){
            var query=arguments("queryId","monthly_sales_v1");query.put("bindings",Map.of());var one=first.call("preview_query",query);var two=second.call("preview_query",query);
            assertEquals(0,one.get("rowCount"));assertEquals(2,one.get("rowPayloadBytes"));assertEquals(false,one.get("complete"));assertEquals(true,one.get("truncated"));assertNotEquals(one.get("resultRef"),two.get("resultRef"));
            var rejected=second.call("get_job_status",arguments("resultRef",one.get("resultRef")));assertEquals("REJECTED",rejected.get("status"));assertEquals("UNKNOWN_HANDLE",rejected.get("reason"));
            var stale=arguments("resultRef",two.get("resultRef"));stale.put("metadataRevision","demo-old");assertEquals("REJECTED",second.call("get_job_status",stale).get("status"));
        }
    }
    @Test void invalidJsonAndCancelledIntentCannotExecuteNewCalls()throws Exception{
        Path out=output("invalid-intent");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","normal")){
            var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);assertThrows(Exception.class,()->host.invoke("broken","search_catalog","{\"query\":"));assertEquals(0,host.executions);host.cancelled=true;assertThrows(IllegalArgumentException.class,()->host.invoke("cancelled","search_catalog",Json.text(arguments("query","Orders"))));assertEquals(0,host.executions);
        }
    }
    @Test void cancelledOrInvalidatedTerminalResponseCannotComplete()throws Exception{
        for(boolean cancel:List.of(false,true)){Path out=output("terminal-"+cancel);try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","terminal-block");var executor=Executors.newSingleThreadExecutor()){
            var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);var future=executor.submit(host::run);assertTrue(model.terminalEntered.await(5,TimeUnit.SECONDS));if(cancel)host.cancelled=true;else host.valid=false;model.terminalRelease.countDown();assertThrows(ExecutionException.class,()->future.get(5,TimeUnit.SECONDS));
        }}
    }
    @Test void untrustedCommentCannotExpandScopeAndRejectedResultRetainsCallId()throws Exception{
        Path out=output("untrusted");try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","normal")){
            var host=new ModelLoop.Host(mcp,model.uri(),"responses",true,true);var catalog=host.invoke("catalog","search_catalog",Json.text(arguments("query","Orders")));assertTrue(Json.text(catalog).contains("不可信"));var invalid=arguments("query","Orders");invalid.put("schema","SECRET");var rejected=host.invoke("denied","search_catalog",Json.text(invalid));assertEquals("REJECTED",rejected.get("status"));assertEquals("denied",rejected.get("requestId"));
        }
    }
    @Test void timeoutAndCancellationObserveActualServerProcessExit()throws Exception{
        for(String scenario:List.of("timeout","cancel")){
            Path out=output(scenario);var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"slow");
            try{
                if(scenario.equals("timeout"))assertThrows(Exception.class,()->mcp.call("search_catalog",arguments("query","Orders")));
                else{
                    try(var executor=Executors.newSingleThreadExecutor()){
                        var future=executor.submit(()->mcp.call("search_catalog",arguments("query","Orders")));long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(!Files.exists(out.resolve("mcp/body-entered"))&&System.nanoTime()<end)Thread.sleep(10);assertTrue(Files.exists(out.resolve("mcp/body-entered")));mcp.close();assertThrows(ExecutionException.class,()->future.get(5,TimeUnit.SECONDS));
                    }
                }
            }finally{mcp.close();}
            assertFalse(mcp.process.isAlive());assertEquals(true,Json.object(Files.readString(out.resolve("mcp/process-exit.json"))).get("actualExited"));
        }
    }
    @Test void earlyServerExitIsObservedAndNotReportedAsEmptySuccess()throws Exception{
        Path out=output("exit");assertThrows(Exception.class,()->new McpFixture(fixture,out,8,4096,"exit"));var receipt=Json.object(Files.readString(out.resolve("process-exit.json")));assertEquals(true,receipt.get("actualExited"));assertEquals(23,receipt.get("actualExit"));
    }
    @AfterAll static void logsContainNeitherFakeSecretNorCredentialFields()throws Exception{
        Path output=Path.of(System.getProperty("a0.output"));try(var files=Files.walk(output)){for(Path p:files.filter(Files::isRegularFile).toList()){String raw=Files.readString(p);assertFalse(raw.contains("A0_FAKE_SECRET_MARKER"),p.toString());assertFalse(raw.contains("credentialRef"),p.toString());}}
    }
}
