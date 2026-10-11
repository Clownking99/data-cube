package com.datacube.fx;

import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.URI;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AgentModelSessionTest {
    @TempDir Path directory;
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
}
