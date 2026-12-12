package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.CatalogScope;
import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.Completeness;
import com.datacube.agent.protocol.ProtocolData.Sensitivity;
import com.datacube.agent.protocol.ProtocolData.Source;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.HostTools;
import com.datacube.agent.runtime.RuntimeData.FactStatus;
import com.datacube.agent.runtime.RuntimeData.Settlement;
import com.datacube.agent.runtime.RuntimeData.ToolOutput;
import com.datacube.agent.runtime.RuntimeFailure;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.regex.Pattern;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static com.datacube.service.StructureJdbcRows.simple;
import static org.junit.jupiter.api.Assertions.*;

class AgentModelScopeTest {
    @TempDir Path directory;
    private CatalogJdbcFixture fixture;
    private AgentCatalogService catalog;

    @BeforeEach void openCatalog() {
        fixture=new CatalogJdbcFixture(DbType.POSTGRESQL);
        fixture.structure=object->new ArrayList<>(simple(object));
        catalog=new AgentCatalogService(fixture.manager);
    }
    @AfterEach void closeCatalog() {
        if(catalog!=null)catalog.close();
        fixture.manager.closeAll();
    }

    private static AgentSettings settings(URI endpoint,boolean metadataTools,boolean sendMetadata) {
        var profile=new AgentProfile("scope",metadataTools?Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS):Set.of(),
                sendMetadata,false,new Budget(200,1048576,1048576,1048576,1048576,20,4,30000,32768));
        return new AgentSettings(new ModelConnection("synthetic","Synthetic",Protocol.CHAT_COMPLETIONS,endpoint,"synthetic-model",
                Authentication.NONE,4000),profile,KeyMode.NONE);
    }
    private AgentConfigurationService service(String name,URI endpoint,boolean metadataTools,boolean sendMetadata) {
        var service=new AgentConfigurationService(directory.resolve(name),new AgentModelConfigurationWindowTest.Protector());
        try(var keep=SecretChange.keep()){service.save(service.view().revision(),settings(endpoint,metadataTools,sendMetadata),keep);}
        return service;
    }
    private AgentModelSession session(AgentConfigurationService service,long settleMs) {
        return session(service,settleMs,()->List.of(fixture.config("synthetic")),new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(16),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy()));
    }
    private AgentModelSession session(AgentConfigurationService service,long settleMs,
                                      java.util.function.Supplier<List<ConnConfig>> connections,ExecutorService worker) {
        return session(service,settleMs,new HostTools(Map.of(),Set.of()),connections,worker);
    }
    private AgentModelSession session(AgentConfigurationService service,long settleMs,HostTools tools,
                                      java.util.function.Supplier<List<ConnConfig>> connections,ExecutorService worker) {
        return new AgentModelSession(()->service,tools,worker,()->{},null,catalog,connections,Duration.ofMillis(settleMs));
    }
    private static final AgentCatalogService.Limits LIMITS=new AgentCatalogService.Limits(200,1048576,1048576,30000);

    @Test void configuredClaudeAllowsTextConversationAndRejectsDesktopScopeWithoutToolWork() throws Exception {
        var endpoint=URI.create("http://127.0.0.1:1/");
        var profile=settings(endpoint,false,false).profile();
        var service=new AgentConfigurationService(directory.resolve("claude.properties"),new AgentModelConfigurationWindowTest.Protector());
        var nativeText=new AgentSettings(new ModelConnection("claude","Synthetic",Protocol.CLAUDE_MESSAGES_TEXT,endpoint,
                "synthetic:tag",Authentication.BEARER,4000,90),profile,KeyMode.SESSION);
        try(var key=SecretChange.replace("SYNTHETIC-CLAUDE-SCOPE".toCharArray())){
            service.save(service.view().revision(),nativeText,key);
        }
        var session=session(service,2000);
        try {
            var consent=session.updateScopeConsent(true,true,true,true);
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.beginScope("catalog","s",LIMITS,consent).get(10,TimeUnit.SECONDS).error());
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.beginPreviewScope("catalog","s",LIMITS,consent).get(10,TimeUnit.SECONDS).error());
            var opened=session.openConversation(service.view().revision()).get(10,TimeUnit.SECONDS);
            assertTrue(opened.succeeded());
            assertEquals(Protocol.CLAUDE_MESSAGES_TEXT,opened.value().protocol());
            assertTrue(opened.value().attempts().isEmpty());
            assertEquals(0,fixture.opens.get());assertEquals(0,fixture.prepares.get());assertEquals(0,fixture.executes.get());
            assertTrue(session.scopeView().isEmpty());
            assertTrue(session.previewProposalView().isEmpty());
        } finally {session.closeAndAwait();}
    }

    @Test void configuredGeminiAllowsTextConversationAndRejectsScopesBeforeJdbcAcquisition() throws Exception {
        var endpoint=URI.create("http://127.0.0.1:1/");
        var desired=new AgentSettings(new ModelConnection("gemini","Synthetic",Protocol.GEMINI_TEXT,endpoint,
                "fixture-gemini",Authentication.GEMINI_API_KEY,4000),settings(endpoint,false,false).profile(),KeyMode.SESSION);
        var service=new AgentConfigurationService(directory.resolve("gemini.properties"),new AgentModelConfigurationWindowTest.Protector());
        try(var key=SecretChange.replace("SYNTHETIC-GEMINI-SCOPE".toCharArray())) {
            service.save(service.view().revision(),desired,key);
        }
        var session=session(service,2000);
        try {
            var consent=session.updateScopeConsent(true,true,true,true);
            var opened=session.openConversation(service.view().revision()).get(10,TimeUnit.SECONDS);
            assertTrue(opened.succeeded());
            assertEquals(Protocol.GEMINI_TEXT,opened.value().protocol());
            assertTrue(opened.value().attempts().isEmpty());
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.beginScope("catalog","s",LIMITS,consent).get(10,TimeUnit.SECONDS).error());
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.beginPreviewScope("catalog","s",LIMITS,consent).get(10,TimeUnit.SECONDS).error());
            assertEquals(0,fixture.opens.get());assertEquals(0,fixture.prepares.get());assertEquals(0,fixture.executes.get());
            assertEquals(opened.value().conversationId(),session.conversationView().orElseThrow().conversationId());
            assertTrue(session.scopeView().isEmpty());
            assertTrue(session.previewProposalView().isEmpty());
        } finally {session.closeAndAwait();}
    }

    @Test void nativeOllamaRejectsScopeAndPreviewBeforeJdbcAcquisition() throws Exception {
        var endpoint=URI.create("http://127.0.0.1:1/");
        var existing=settings(endpoint,false,false);
        var service=new AgentConfigurationService(directory.resolve("ollama.properties"),new AgentModelConfigurationWindowTest.Protector());
        var nativeText=new AgentSettings(new ModelConnection("ollama","Synthetic",Protocol.OLLAMA_TEXT,endpoint,
                "synthetic:tag",Authentication.NONE,4000),existing.profile(),KeyMode.NONE);
        try(var keep=SecretChange.keep()){service.save(service.view().revision(),nativeText,keep);}
        var session=session(service,2000);
        try {
            var consent=session.updateScopeConsent(true,true,true,true);
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.beginScope("catalog","s",LIMITS,consent).get(10,TimeUnit.SECONDS).error());
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.beginPreviewScope("catalog","s",LIMITS,consent).get(10,TimeUnit.SECONDS).error());
            var opened=session.openConversation(service.view().revision()).get(10,TimeUnit.SECONDS);
            assertTrue(opened.succeeded());
            assertEquals(Protocol.OLLAMA_TEXT,opened.value().protocol());
            assertEquals(0,fixture.opens.get());
            assertEquals(0,fixture.prepares.get());
            assertEquals(0,fixture.executes.get());
            assertTrue(session.scopeView().isEmpty());
            assertEquals(0,session.conversationView().orElseThrow().acceptedHistoryBytes());
        } finally { session.closeAndAwait(); }
    }

    @Test void scopeConnectionsExposeOnlyRelationalDisplayFields() {
        var configs=List.of(
                new ConnConfig("pg","PG Display",DbType.POSTGRESQL,"private-host",5432,"private-db","private-user","private-pass",Map.of("private-key","private-value")),
                new ConnConfig("oracle","Oracle Display",DbType.ORACLE,"private-host",1521,"private-service","private-user","private-pass",Map.of()),
                new ConnConfig("redis","Redis Display",DbType.REDIS,"private-host",6379,"0","private-user","private-pass",Map.of()));
        var service=service("choices.properties",URI.create("http://127.0.0.1:1/"),true,true);
        var session=session(service,2000,()->configs,new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(8),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy()));
        try {
            var choices=session.scopeConnections();
            assertEquals(List.of("pg","oracle"),choices.stream().map(AgentModelSession.ConnectionChoice::id).toList());
            assertEquals(List.of("PG Display","Oracle Display"),choices.stream().map(AgentModelSession.ConnectionChoice::name).toList());
            for(var choice:choices)assertFalse(choice.toString().contains("private"));
            var plain=new AgentModelSession(()->service);
            try{assertTrue(plain.scopeConnections().isEmpty());}finally{plain.closeAndAwait();}
        } finally { session.closeAndAwait(); }
    }

    @Test void beginScopeKeepsExactSchemaAndCancellationClosesOnlyTheCandidate() throws Exception {
        var service=service("begin.properties",URI.create("http://127.0.0.1:1/"),true,true);
        var session=session(service,2000);
        try {
            var begin=session.beginScope("catalog","Exact.\"雪\"",LIMITS).get(10,TimeUnit.SECONDS);
            assertTrue(begin.succeeded(),()->String.valueOf(begin.error()));
            assertEquals(3,begin.value().objects().size());
            assertEquals("Exact.\"雪\"",fixture.boundSchema);
            assertEquals(service.view().revision(),begin.value().configurationRevision());
            assertEquals(AgentModelSession.ScopeFailure.ARGUMENTS,
                    session.beginScope("missing","s",LIMITS).get(10,TimeUnit.SECONDS).error());
            assertTrue(session.cancelScopeCandidate(begin.value().id()).get(10,TimeUnit.SECONDS).succeeded());
            assertTrue(session.scopeView().isEmpty());
            assertEquals(AgentModelSession.ScopeFailure.CHANGED,
                    session.cancelScopeCandidate(begin.value().id()).get(10,TimeUnit.SECONDS).error());
            var again=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS);
            assertTrue(again.succeeded());assertEquals(3,again.value().objects().size());
            session.cancelScopeCandidate(again.value().id()).get(10,TimeUnit.SECONDS);
        } finally { session.closeAndAwait(); }
    }

    @Test void applyOpensOneFreshConversationWithTheSameSealedContextsAndTools() throws Exception {
        var service=service("apply.properties",URI.create("http://127.0.0.1:1/"),true,true);
        var session=session(service,2000);
        try {
            var old=session.openConversation(service.view().revision()).get(10,TimeUnit.SECONDS);
            assertTrue(old.succeeded());
            var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            var selected=begin.objects().get(1);
            var applied=session.applyScope(begin.id(),List.of(selected.id())).get(10,TimeUnit.SECONDS);
            assertTrue(applied.succeeded(),()->String.valueOf(applied.error()));
            var view=applied.value();assertTrue(view.valid());assertEquals(List.of(selected.id()),view.objects().stream().map(CatalogScope.ScopeObject::id).toList());
            assertEquals(2,view.contexts().size());assertEquals(2,view.definitions().size());
            var conversation=session.conversationView().orElseThrow();
            assertEquals(view.conversationId(),conversation.conversationId());assertTrue(conversation.current());
            assertNotEquals(old.value().conversationId(),conversation.conversationId());
            assertFalse(session.conversationView().orElseThrow().conversationId().equals(old.value().conversationId()));
            var shown=session.scopeView().orElseThrow();assertTrue(shown.valid());
            assertEquals(view.contexts(),shown.contexts());assertEquals(view.definitions(),shown.definitions());
            assertThrows(UnsupportedOperationException.class,()->shown.contexts().clear());
            assertEquals(AgentModelSession.ScopeFailure.CHANGED,
                    session.applyScope(begin.id(),List.of(selected.id())).get(10,TimeUnit.SECONDS).error());
        } finally { session.closeAndAwait(); }
    }

    @Test void applyRejectsEmptyOversizeAndForeignSelectionsAndNeverOpensAConversation() throws Exception {
        fixture.rows=21;
        var service=service("selection.properties",URI.create("http://127.0.0.1:1/"),true,true);
        var session=session(service,2000);
        try {
            var empty=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            assertEquals(AgentModelSession.ScopeFailure.ARGUMENTS,
                    session.applyScope(empty.id(),List.of()).get(10,TimeUnit.SECONDS).error());
            assertTrue(session.scopeView().isEmpty());assertTrue(session.conversationView().isEmpty());

            var many=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            assertEquals(21,many.objects().size());
            var twentyOne=many.objects().stream().map(CatalogScope.ScopeObject::id).toList();
            assertEquals(AgentModelSession.ScopeFailure.ARGUMENTS,
                    session.applyScope(many.id(),twentyOne).get(10,TimeUnit.SECONDS).error());
            assertTrue(session.scopeView().isEmpty());

            var foreign=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.applyScope(foreign.id(),List.of(UUID.randomUUID().toString())).get(10,TimeUnit.SECONDS).error());
            assertTrue(session.scopeView().isEmpty());assertTrue(session.conversationView().isEmpty());
            assertEquals(AgentModelSession.ScopeFailure.CHANGED,
                    session.applyScope(foreign.id(),List.of(foreign.objects().getFirst().id())).get(10,TimeUnit.SECONDS).error());
        } finally { session.closeAndAwait(); }
    }

    @Test void profileWithoutMetadataToolsRejectsApplyBeforeAnyStructureRead() throws Exception {
        var service=service("profile.properties",URI.create("http://127.0.0.1:1/"),false,false);
        var session=session(service,2000);
        try {
            var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            int executes=fixture.executes.get();
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.applyScope(begin.id(),List.of(begin.objects().getFirst().id())).get(10,TimeUnit.SECONDS).error());
            assertEquals(executes,fixture.executes.get(),"no structure read before the profile gate");
            assertTrue(session.scopeView().isEmpty());assertTrue(session.conversationView().isEmpty());
        } finally { session.closeAndAwait(); }
    }

    @Test void scopedConversationSendsOnlyItsContextsAndRevokedContextNeverReachesTheNextConversation() throws Exception {
        try(var model=new CaptureModel(false)) {
            var service=service("wire.properties",model.endpoint(),true,true);
            var session=session(service,3000);
            try {
                var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
                var selected=begin.objects().get(1);
                var applied=session.applyScope(begin.id(),List.of(selected.id())).get(10,TimeUnit.SECONDS);
                assertTrue(applied.succeeded(),()->String.valueOf(applied.error()));
                var scoped=session.conversationView().orElseThrow();
                send(session,scoped.conversationId(),"scoped question");
                awaitRun(session,scoped.conversationId());
                String scopedBody=model.body.get();
                assertTrue(scopedBody.contains(selected.name()),"selected object is the only context object");
                assertFalse(scopedBody.contains(begin.objects().get(0).name()));
                assertFalse(scopedBody.contains(begin.objects().get(2).name()));
                assertTrue(scopedBody.contains("sensitivity"));

                assertTrue(session.revokeScope().get(10,TimeUnit.SECONDS).succeeded());
                assertTrue(session.scopeView().isEmpty());assertTrue(session.conversationView().isEmpty());
                var fresh=session.openConversation(service.view().revision()).get(10,TimeUnit.SECONDS);
                assertTrue(fresh.succeeded());
                send(session,fresh.value().conversationId(),"plain question");
                awaitRun(session,fresh.value().conversationId());
                String plainBody=model.body.get();
                assertFalse(plainBody.contains(selected.name()));
                assertFalse(plainBody.contains("sensitivity"));
            } finally { session.closeAndAwait(); }
        }
    }

    @Test void providerInvalidationExposesNoStaleScopeAndSendsAreRejected() throws Exception {
        var service=service("invalidate.properties",URI.create("http://127.0.0.1:1/"),true,true);
        var session=session(service,2000);
        try {
            var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            var applied=session.applyScope(begin.id(),List.of(begin.objects().getFirst().id())).get(10,TimeUnit.SECONDS);
            assertTrue(applied.succeeded());
            var conversation=applied.value().conversationId();
            session.draft(conversation,"after invalidation");
            fixture.manager.unregister("catalog");
            var shown=session.scopeView().orElseThrow();
            assertFalse(shown.valid());assertTrue(shown.contexts().isEmpty());assertTrue(shown.objects().isEmpty());assertTrue(shown.definitions().isEmpty());
            var view=session.conversationView().orElseThrow();
            assertEquals(RuntimeFailure.Code.SCOPE_CHANGED,
                    session.sendConversation(conversation,view.configurationRevision(),view.draftVersion(),false).get(10,TimeUnit.SECONDS).error());
            assertTrue(session.revokeScope().get(10,TimeUnit.SECONDS).succeeded());
            assertTrue(session.scopeView().isEmpty());assertTrue(session.conversationView().isEmpty());
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).error());
        } finally { session.closeAndAwait(); }
    }

    @Test void refreshReauthorizesSameSchemaAndRequiresExplicitReselection() throws Exception {
        var service=service("refresh.properties",URI.create("http://127.0.0.1:1/"),true,true);
        var session=session(service,2000);
        try {
            var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            var first=begin.objects().getFirst();
            var applied=session.applyScope(begin.id(),List.of(first.id())).get(10,TimeUnit.SECONDS);
            assertTrue(applied.succeeded());
            UUID oldConversation=applied.value().conversationId();
            var refreshed=session.refreshScope().get(10,TimeUnit.SECONDS);
            assertTrue(refreshed.succeeded(),()->String.valueOf(refreshed.error()));
            assertTrue(session.scopeView().isEmpty(),"refresh leaves no applied scope until reselection");
            assertTrue(session.conversationView().isEmpty(),"old conversation is retired by refresh");
            assertEquals(AgentModelSession.ScopeFailure.CHANGED,
                    session.applyScope(begin.id(),List.of(first.id())).get(10,TimeUnit.SECONDS).error());
            var last=refreshed.value().objects().getLast();
            var reapplied=session.applyScope(refreshed.value().id(),List.of(last.id())).get(10,TimeUnit.SECONDS);
            assertTrue(reapplied.succeeded(),()->String.valueOf(reapplied.error()));
            assertNotEquals(oldConversation,reapplied.value().conversationId());
            assertEquals(List.of(last.id()),reapplied.value().objects().stream().map(CatalogScope.ScopeObject::id).toList());
            fixture.manager.unregister("catalog");
            assertEquals(AgentModelSession.ScopeFailure.AUTHORIZATION,
                    session.refreshScope().get(10,TimeUnit.SECONDS).error());
            assertTrue(session.scopeView().isEmpty());
            assertTrue(session.conversationView().isEmpty());
        } finally { session.closeAndAwait(); }
    }

    @Test void configurationChangeInvalidatesTheCandidateAndRequiresReselection() throws Exception {
        var service=service("revision.properties",URI.create("http://127.0.0.1:1/"),true,true);
        var session=session(service,2000);
        try {
            var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).value();
            long revision=begin.configurationRevision();
            var saved=session.save(revision,settings(URI.create("http://127.0.0.1:1/"),true,true),SecretChange.keep()).get(10,TimeUnit.SECONDS);
            assertTrue(saved.succeeded());
            assertEquals(AgentModelSession.ScopeFailure.CONFIG_CHANGED,
                    session.applyScope(begin.id(),List.of(begin.objects().getFirst().id())).get(10,TimeUnit.SECONDS).error());
            assertTrue(session.scopeView().isEmpty());assertTrue(session.conversationView().isEmpty());
            var fresh=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS);
            assertTrue(fresh.succeeded());
            var applied=session.applyScope(fresh.value().id(),List.of(fresh.value().objects().getLast().id())).get(10,TimeUnit.SECONDS);
            assertTrue(applied.succeeded(),()->String.valueOf(applied.error()));
            assertEquals(List.of(fresh.value().objects().getLast().id()),applied.value().objects().stream().map(CatalogScope.ScopeObject::id).toList());
        } finally { session.closeAndAwait(); }
    }

    @Test void unsettledRunRefusesCandidateAuthorizationUntilItPhysicallySettles() throws Exception {
        try(var model=new CaptureModel(true)) {
            var service=service("busy.properties",model.endpoint(),true,true);
            var session=session(service,2000);
            try {
                var opened=session.openConversation(service.view().revision()).get(10,TimeUnit.SECONDS);
                assertTrue(opened.succeeded());
                send(session,opened.value().conversationId(),"blocked question");
                assertTrue(model.arrived.await(5,TimeUnit.SECONDS));
                assertEquals(AgentModelSession.ScopeFailure.BUSY,
                        session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS).error());
                assertTrue(session.scopeView().isEmpty());
                model.release.countDown();
                awaitRun(session,opened.value().conversationId());
                var begin=session.beginScope("catalog","s",LIMITS).get(10,TimeUnit.SECONDS);
                assertTrue(begin.succeeded(),()->String.valueOf(begin.error()));
                session.cancelScopeCandidate(begin.value().id()).get(10,TimeUnit.SECONDS);
            } finally { session.closeAndAwait(); }
        }
    }

    @Test void retireIsBoundedAndRetryableAfterPhysicalSettlement() throws Exception {
        try(var model=new ToolBlockedModel()) {
            var service=service("retire.properties",model.endpoint(),true,true);
            var toolReleased=new CountDownLatch(1);
            HostTools.Tool blocking=invocation->{
                model.toolArrived.countDown();
                while(true) {
                    try {
                        if(toolReleased.await(50,TimeUnit.MILLISECONDS))return new ToolOutput(
                                new Source(invocation.binding().scope(),invocation.binding().revision(),Instant.now(),Sensitivity.METADATA,Completeness.COMPLETE),
                                FactStatus.SUCCESS,StrictJson.parse("{}".getBytes(StandardCharsets.UTF_8),16),List.of());
                    } catch(InterruptedException ignored) { /* a cancelled run must still be waited out physically */ }
                }
            };
            var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,blocking),Set.of());
            var worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(16),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy());
            var session=session(service,300,tools,()->List.of(fixture.config("synthetic")),worker);
            try {
                var opened=session.openConversation(service.view().revision()).get(10,TimeUnit.SECONDS);
                assertTrue(opened.succeeded());
                UUID id=opened.value().conversationId();
                send(session,id,"blocked question");
                assertTrue(model.requestArrived.await(5,TimeUnit.SECONDS));
                if(!model.toolArrived.await(5,TimeUnit.SECONDS)) {
                    var attempt=session.conversationView().orElseThrow().attempts().getFirst().run();
                    fail("tool not reached; state="+attempt.state()+" settlement="+attempt.settlement()+" failure="+attempt.failure()+" body="+model.body);
                }
                long start=System.nanoTime();
                assertEquals(RuntimeFailure.Code.BUSY,assertThrows(RuntimeFailure.class,()->session.retireConversationAndAwait(id)).code());
                assertTrue(System.nanoTime()-start<TimeUnit.SECONDS.toNanos(2),"retire returned within its deadline");
                toolReleased.countDown();
                awaitNoAttempts(session);
                session.retireConversationAndAwait(id);
                assertTrue(session.conversationView().isEmpty());
            } finally { toolReleased.countDown();session.closeAndAwait(); }
        }
    }

    @Test void closeReportsFailureAndStaysClosingWhenTheWorkerDoesNotTerminate() throws Exception {
        var worker=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy());
        var session=session(null,300,List::of,worker);
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        worker.execute(()->{entered.countDown();try{release.await(5,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        assertTrue(entered.await(5,TimeUnit.SECONDS));
        try {
            var closing=session.closeAsync();
            var result=closing.get(3,TimeUnit.SECONDS);
            assertEquals(AgentConfigurationException.Code.CONFIG_IO,result.error());
            assertEquals(AgentModelSession.State.CLOSING,session.state());
            assertFalse(session.closedAndSettled());
            assertThrows(AgentConfigurationException.class,()->session.closeAndAwait());
        } finally { release.countDown(); }
    }

    private static UUID send(AgentModelSession session,UUID conversationId,String text) throws Exception {
        session.draft(conversationId,text);
        var view=session.conversationView().orElseThrow();
        var result=session.sendConversation(conversationId,view.configurationRevision(),view.draftVersion(),false).get(10,TimeUnit.SECONDS);
        assertTrue(result.succeeded(),()->String.valueOf(result.error()));
        return result.value();
    }
    private static void awaitRun(AgentModelSession session,UUID conversationId) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<deadline) {
            var view=session.conversationView().orElseThrow();
            if(view.conversationId().equals(conversationId)&&!view.attempts().isEmpty()
                    &&view.attempts().getLast().run().settlement()==Settlement.COMPLETE)return;
            Thread.sleep(10);
        }
        fail("synthetic run did not physically settle");
    }
    private static void awaitNoAttempts(AgentModelSession session) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<deadline) {
            var view=session.conversationView();
            if(view.isEmpty()||view.get().attempts().isEmpty())return;
            Thread.sleep(10);
        }
        fail("retired run did not physically settle");
    }

    private static final class CaptureModel implements AutoCloseable {
        final HttpServer server;final AtomicReference<String> body=new AtomicReference<>();final AtomicInteger requests=new AtomicInteger();
        final CountDownLatch arrived=new CountDownLatch(1);final CountDownLatch release=new CountDownLatch(1);
        CaptureModel(boolean block) throws Exception {
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
            server.createContext("/",exchange->{
                requests.incrementAndGet();body.set(new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));arrived.countDown();
                if(block)try{release.await(10,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                byte[] response="{\"id\":\"synthetic\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"synthetic\"},\"finish_reason\":\"stop\"}]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,response.length);
                try(var out=exchange.getResponseBody()){out.write(response);}finally{exchange.close();}
            });
            server.start();
        }
        URI endpoint(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/");}
        @Override public void close(){release.countDown();server.stop(0);}
    }

    /** First turn asks for the host tool using the binding constants from the wire schema. */
    private static final class ToolBlockedModel implements AutoCloseable {
        final HttpServer server;final AtomicInteger requests=new AtomicInteger();volatile String body="";
        final CountDownLatch requestArrived=new CountDownLatch(1);final CountDownLatch toolArrived=new CountDownLatch(1);
        ToolBlockedModel() throws Exception {
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
            server.createContext("/",exchange->{
                String requestBody=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);body=requestBody;requestArrived.countDown();
                byte[] response;
                if(requests.incrementAndGet()==1) {
                    String args="{\"scope\":\""+constant(requestBody,"scope")+"\",\"revision\":\""+constant(requestBody,"revision")+"\",\"query\":\"blocked\"}";
                    response=("{\"id\":\"chat\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"\","
                            +"\"tool_calls\":[{\"id\":\"call_blocked\",\"type\":\"function\",\"function\":{\"name\":\"search_catalog\",\"arguments\":"+quote(args)+"}}]},"
                            +"\"finish_reason\":\"tool_calls\"}]}").getBytes(StandardCharsets.UTF_8);
                } else {
                    response="{\"id\":\"chat\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"synthetic\"},\"finish_reason\":\"stop\"}]}".getBytes(StandardCharsets.UTF_8);
                }
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,response.length);
                try(var out=exchange.getResponseBody()){out.write(response);}finally{exchange.close();}
            });
            server.start();
        }
        private static String constant(String body,String field) {
            var matcher=Pattern.compile("\""+field+"\"\\s*:\\s*\\{[^{}]*?\"const\"\\s*:\\s*\"([^\"]+)\"").matcher(body);
            if(!matcher.find())throw new IllegalStateException("missing binding constant: "+field);
            return matcher.group(1);
        }
        private static String quote(String value) { return "\""+value.replace("\\","\\\\").replace("\"","\\\"")+"\""; }
        URI endpoint(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/");}
        @Override public void close(){server.stop(0);}
    }
}
