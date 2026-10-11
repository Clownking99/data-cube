package com.datacube.service;

import com.datacube.spi.model.DbType;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class ConnectionManagerAgentTargetTest {
    @ParameterizedTest @ValueSource(strings={"register","unregister","release","closeAll"})
    void invalidationPrecedesBlockedSharedCloseAndNeverNeedsManagerMonitor(String operation)throws Exception {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);f.manager.acquire("catalog");
        var target=f.manager.captureAgentRead("catalog");var export=f.manager.captureExport("catalog");
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        f.beforeClose=()->{entered.countDown();uninterruptible(release);};
        var close=new FutureTask<Void>(()->{switch(operation) {
            case "register"->f.manager.register(f.config("changed"));case "unregister"->f.manager.unregister("catalog");
            case "release"->f.manager.release("catalog");default->f.manager.closeAll();
        }return null;});var thread=Thread.ofVirtual().start(close);
        try {
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            var current=new FutureTask<Boolean>(target::current);var check=Thread.ofVirtual().start(current);
            assertFalse(current.get(5,TimeUnit.SECONDS));check.join();
            assertFalse(close.isDone());assertEquals(1,f.opens.get());assertEquals(0,f.prepares.get());
        } finally { release.countDown();close.get(5,TimeUnit.SECONDS);thread.join(); }
        if(operation.equals("release")||operation.equals("closeAll"))assertTrue(export.current(),"Existing export disconnect semantics unchanged");
    }
    @Test void observedProviderReplacementAndConfigAbaNeverReviveOldTarget() {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);var first=f.manager.captureAgentRead("catalog");
        var original=f.provider;f.provider=f.newProvider();assertFalse(first.current());f.provider=original;assertFalse(first.current());
        var second=f.manager.captureAgentRead("catalog");f.manager.register(f.config("changed"));f.manager.register(f.config("original"));assertFalse(second.current());
        var third=f.manager.captureAgentRead("catalog");f.manager.release("catalog");assertFalse(third.current());assertTrue(f.manager.captureAgentRead("catalog").current());
        assertEquals(0,f.opens.get());assertEquals("AgentReadTarget[host-owned]",first.toString());
    }
    @Test void equalRegistrationRetainsIdentityWhileLateCaptureCannotReuseRevokedEpoch() {
        var f=new CatalogJdbcFixture(DbType.ORACLE);var first=f.manager.captureAgentRead("catalog");
        f.manager.register(f.config("original"));assertTrue(first.current());f.manager.closeAll();
        assertFalse(first.current());assertTrue(f.manager.captureAgentRead("catalog").current());assertFalse(first.current());
    }
    @Test void lateSubscriptionObservesRevocationAndThrowingIntentCannotVetoOtherIntentsOrClose()throws Exception {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);f.manager.acquire("catalog");
        var target=f.manager.captureAgentRead("catalog");var notified=new java.util.concurrent.atomic.AtomicInteger();
        target.whenInvalidated(()->{throw new IllegalStateException("Synthetic listener failure");});
        target.whenInvalidated(notified::incrementAndGet);
        f.manager.release("catalog");assertEquals(1,notified.get());assertTrue(f.owners.getFirst().closed);
        try(var late=target.whenInvalidated(notified::incrementAndGet)){assertEquals(2,notified.get());}
        assertFalse(target.current());assertTrue(f.manager.captureAgentRead("catalog").current());
    }
    public static void uninterruptible(CountDownLatch release) {
        boolean interrupted=false;for(;;)try{assertTrue(release.await(5,TimeUnit.SECONDS));break;}catch(InterruptedException ignored){interrupted=true;}
        if(interrupted)Thread.currentThread().interrupt();
    }
}
