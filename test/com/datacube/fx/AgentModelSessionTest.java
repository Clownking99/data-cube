package com.datacube.fx;

import com.datacube.agent.config.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AgentModelSessionTest {
    @TempDir Path directory;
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
}
