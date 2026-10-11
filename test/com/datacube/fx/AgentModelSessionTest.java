package com.datacube.fx;

import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AgentModelSessionTest {
    @TempDir Path directory;
    private static ThreadPoolExecutor worker(int capacity) {
        return new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(capacity),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy());
    }
    private static void awaitGate(CountDownLatch latch) {
        try { if(!latch.await(5,TimeUnit.SECONDS))throw new AssertionError("synthetic gate timeout"); }
        catch(InterruptedException e){Thread.currentThread().interrupt();throw new AssertionError(e);}
    }
    private static void holdWorker(ExecutorService worker,CountDownLatch entered,CountDownLatch release) {
        worker.execute(()->{entered.countDown();awaitGate(release);});awaitGate(entered);
    }
    private static AgentSettings settings(URI endpoint) {
        return new AgentSettings(new ModelConnection("synthetic","Synthetic",Protocol.CHAT_COMPLETIONS,endpoint,"synthetic-model",Authentication.BEARER,1000),
                new AgentProfile("synthetic",Set.of(),false,false,new Budget(10,1024,8192,8192,8192,2,2,5000,4096)),KeyMode.SESSION);
    }
    private AgentConfigurationService configuredService(String path,URI endpoint) {
        var service=new AgentConfigurationService(directory.resolve(path),new AgentModelConfigurationWindowTest.Protector());
        try(var key=SecretChange.replace("SYNTHETIC-session-key".toCharArray())){service.save(service.view().revision(),settings(endpoint),key);}
        return service;
    }
    private static final class Loopback implements AutoCloseable {
        final HttpServer server;final AtomicInteger requests=new AtomicInteger();
        Loopback() throws Exception {
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
            server.createContext("/",exchange->{requests.incrementAndGet();exchange.getRequestBody().readAllBytes();byte[] body="{\"id\":\"synthetic\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\"synthetic\"},\"finish_reason\":\"stop\"}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.sendResponseHeaders(200,body.length);try(var response=exchange.getResponseBody()){response.write(body);}finally{exchange.close();}});
            server.start();
        }
        URI endpoint(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/");}
        public void close(){server.stop(0);}
    }
    private AgentConfigurationService configuredService(String path) {
        var service=new AgentConfigurationService(directory.resolve(path),new AgentModelConfigurationWindowTest.Protector());
        var settings=new AgentSettings(new ModelConnection("synthetic","Synthetic",Protocol.CHAT_COMPLETIONS,URI.create("http://127.0.0.1:1/"),"synthetic-model",Authentication.NONE,1000),
                new AgentProfile("synthetic",Set.of(),false,false,new Budget(10,1024,8192,8192,8192,2,2,5000,4096)),KeyMode.NONE);
        try(var keep=SecretChange.keep()){service.save(service.view().revision(),settings,keep);}
        return service;
    }

    private Runnable blockSecondAdmission(AtomicInteger count,CountDownLatch entered,CountDownLatch release) {
        return () -> { if(count.incrementAndGet()==2){entered.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("gate timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}} };
    }

    @Test void cancellingObserverDoesNotCancelPhysicalInitializationOrClose() throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1); var created=new AtomicInteger();
        var session=new AgentModelSession(() -> {
            entered.countDown(); try { if(!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException(); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(); }
            created.incrementAndGet(); return new AgentConfigurationService(directory.resolve("synthetic.properties"),new AgentModelConfigurationWindowTest.Protector());
        });
        try {
            var observer=session.read(false); assertTrue(entered.await(5,TimeUnit.SECONDS)); observer.cancel(true);
            var closing=session.closeAsync(); assertThrows(TimeoutException.class,() -> closing.get(100,TimeUnit.MILLISECONDS));
            closing.cancel(true); release.countDown(); session.closeAndAwait();
            assertEquals(1,created.get()); assertEquals(AgentModelSession.State.CLOSED,session.state());
            assertEquals(AgentConfigurationException.Code.CLOSED,session.read(false).get(5,TimeUnit.SECONDS).error());
        } finally { release.countDown(); session.closeAndAwait(); }
    }
    @Test void lateClosingNotificationCannotReopenClosedAdmission() throws Exception {
        for(int i=0;i<50;i++) {
            var session=new AgentModelSession(() -> { throw new AssertionError("NOT_LAZY"); });
            var observed=new java.util.concurrent.CopyOnWriteArrayList<AgentModelSession.State>();
            session.listen(ignored -> observed.add(session.state())); session.closeAndAwait();
            assertEquals(AgentModelSession.State.CLOSED,session.state());
            assertEquals(AgentModelSession.State.CLOSED,observed.getLast());
            session.resume(); assertEquals(AgentModelSession.State.CLOSED,session.state());
        }
    }

    @Test void closeLinearizesAheadOfQueuedConversationSend() throws Exception {
        var service=configuredService("close-admission.properties");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var count=new AtomicInteger();
        var session=new AgentModelSession(()->service,new com.datacube.agent.runtime.HostTools(java.util.Map.of(),Set.of()),
                new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy()),blockSecondAdmission(count,entered,release));
        try {
            var opened=session.openConversation(service.view().revision()).get(5,TimeUnit.SECONDS);assertTrue(opened.succeeded());var id=opened.value().conversationId();
            session.draft(id,"synthetic draft");var draftVersion=session.conversationView().orElseThrow().draftVersion();var sending=session.sendConversation(id,opened.value().configurationRevision(),draftVersion,false);
            assertTrue(entered.await(5,TimeUnit.SECONDS));var closing=session.closeAsync();release.countDown();
            assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.CLOSED,sending.get(5,TimeUnit.SECONDS).error());assertTrue(closing.get(5,TimeUnit.SECONDS).succeeded());session.closeAndAwait();
            assertEquals(AgentModelSession.State.CLOSED,session.state());assertThrows(AgentConfigurationException.class,service::view);
        } finally {release.countDown();session.closeAndAwait();}
    }

    @Test void suspendInvalidatesSendThatHasNotCrossedAdmissionBarrier() throws Exception {
        var service=configuredService("suspend-admission.properties");var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var count=new AtomicInteger();
        var session=new AgentModelSession(()->service,new com.datacube.agent.runtime.HostTools(java.util.Map.of(),Set.of()),
                new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(8),Thread.ofVirtual().factory(),new ThreadPoolExecutor.AbortPolicy()),blockSecondAdmission(count,entered,release));
        try {
            var opened=session.openConversation(service.view().revision()).get(5,TimeUnit.SECONDS);assertTrue(opened.succeeded());var id=opened.value().conversationId();
            session.draft(id,"synthetic draft");var draftVersion=session.conversationView().orElseThrow().draftVersion();var sending=session.sendConversation(id,opened.value().configurationRevision(),draftVersion,false);
            assertTrue(entered.await(5,TimeUnit.SECONDS));session.suspend();release.countDown();
            assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.CLOSED,sending.get(5,TimeUnit.SECONDS).error());assertTrue(session.conversationView().isPresent());
            session.resume();assertEquals(AgentModelSession.State.ACTIVE,session.state());session.closeAndAwait();
        } finally {release.countDown();session.closeAndAwait();}
    }

    @Test void saturatedQueueCleansRejectedSecretAndCloseWaitsForPhysicalWorker() throws Exception {
        try(var model=new Loopback()) {
            var path=directory.resolve("queue.properties");var service=configuredService("queue.properties",model.endpoint());var worker=worker(1);
            var session=new AgentModelSession(()->service,new com.datacube.agent.runtime.HostTools(java.util.Map.of(),Set.of()),worker);
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
            try {
                var before=service.view();byte[] saved=Files.readAllBytes(path);var opened=session.openConversation(before.revision()).get(5,TimeUnit.SECONDS);assertTrue(opened.succeeded());
                var id=opened.value().conversationId();session.draft(id,"never sent");long version=session.conversationView().orElseThrow().draftVersion();
                holdWorker(worker,entered,release);var queued=session.read(false);assertEquals(1,worker.getQueue().size());
                var secret=SecretChange.replace("SYNTHETIC-rejected-key".toCharArray());var denied=session.save(before.revision(),settings(model.endpoint()),secret).get(5,TimeUnit.SECONDS);
                assertEquals(AgentConfigurationException.Code.CONFIG_IO,denied.error());assertEquals(denied,session.lastSaveResult());
                assertEquals(AgentConfigurationException.Code.CLOSED,assertThrows(AgentConfigurationException.class,()->service.save(before.revision(),settings(model.endpoint()),secret)).code());
                assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.BUSY,session.sendConversation(id,before.revision(),version,false).get(5,TimeUnit.SECONDS).error());
                assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.BUSY,session.openConversation(before.revision()).get(5,TimeUnit.SECONDS).error());
                assertEquals(before,service.view());assertArrayEquals(saved,Files.readAllBytes(path));assertTrue(session.conversationView().orElseThrow().attempts().isEmpty());assertEquals(0,model.requests.get());
                var closing=session.closeAsync();assertEquals(AgentModelSession.State.CLOSING,session.state());assertFalse(closing.isDone());assertFalse(session.closedAndSettled());
                release.countDown();assertTrue(queued.get(5,TimeUnit.SECONDS).succeeded());assertTrue(closing.get(5,TimeUnit.SECONDS).succeeded());session.closeAndAwait();assertTrue(session.closedAndSettled());assertEquals(0,model.requests.get());
            } finally {release.countDown();session.closeAndAwait();}
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void queuedSaveRejectsOldRevisionOpenAndSendWithoutRetargetingDraft(boolean send) throws Exception {
        try(var oldModel=new Loopback();var newModel=new Loopback()) {
            var service=configuredService("revision-"+send+".properties",oldModel.endpoint());var worker=worker(2);
            var session=new AgentModelSession(()->service,new com.datacube.agent.runtime.HostTools(java.util.Map.of(),Set.of()),worker);
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
            try {
                long revision=service.view().revision();var opened=session.openConversation(revision).get(5,TimeUnit.SECONDS);assertTrue(opened.succeeded());var id=opened.value().conversationId();session.draft(id,"old target draft");long version=session.conversationView().orElseThrow().draftVersion();
                holdWorker(worker,entered,release);var saving=session.save(revision,settings(newModel.endpoint()),SecretChange.replace("SYNTHETIC-new-target-key".toCharArray()));
                CompletableFuture<? extends AgentModelSession.ConversationResult<?>> stale=send?session.sendConversation(id,revision,version,false):session.openConversation(revision);assertEquals(2,worker.getQueue().size());release.countDown();
                var updated=saving.get(5,TimeUnit.SECONDS);assertTrue(updated.succeeded());assertTrue(updated.view().revision()>revision);assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.CONFIG_CHANGED,stale.get(5,TimeUnit.SECONDS).error());
                var old=session.conversationView().orElseThrow();assertEquals(id,old.conversationId());assertEquals("old target draft",old.draft());assertFalse(old.current());assertTrue(old.attempts().isEmpty());
                var fresh=session.openConversation(updated.view().revision()).get(5,TimeUnit.SECONDS);assertTrue(fresh.succeeded());assertEquals("",fresh.value().draft());assertTrue(fresh.value().current());assertEquals(0,oldModel.requests.get());assertEquals(0,newModel.requests.get());
            } finally {release.countDown();session.closeAndAwait();}
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void firstOpenBarrierCannotPublishAfterSuspendOrClose(boolean close) throws Exception {
        try(var model=new Loopback()) {
            var service=configuredService("first-open-"+close+".properties",model.endpoint());var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var calls=new AtomicInteger();
            var session=new AgentModelSession(()->service,new com.datacube.agent.runtime.HostTools(java.util.Map.of(),Set.of()),worker(1),()->{if(calls.incrementAndGet()==1){entered.countDown();awaitGate(release);}});
            try {
                var opening=session.openConversation(service.view().revision());awaitGate(entered);CompletableFuture<AgentModelSession.Result> closing=null;
                if(close){closing=session.closeAsync();assertFalse(closing.isDone());assertFalse(session.closedAndSettled());}else session.suspend();
                assertTrue(session.conversationView().isEmpty());release.countDown();assertEquals(com.datacube.agent.runtime.RuntimeFailure.Code.CLOSED,opening.get(5,TimeUnit.SECONDS).error());assertTrue(session.conversationView().isEmpty());
                if(close){assertTrue(closing.get(5,TimeUnit.SECONDS).succeeded());session.closeAndAwait();assertTrue(session.closedAndSettled());}
                else{session.resume();var fresh=session.openConversation(service.view().revision()).get(5,TimeUnit.SECONDS);assertTrue(fresh.succeeded());assertTrue(fresh.value().current());}
                assertEquals(0,model.requests.get());
            } finally {release.countDown();session.closeAndAwait();}
        }
    }
}
