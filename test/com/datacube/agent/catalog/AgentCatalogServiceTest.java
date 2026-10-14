package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.catalog.AgentCatalogService.Limits;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.runtime.RuntimeData.*;
import com.datacube.agent.runtime.RuntimeFailure;
import com.datacube.service.CatalogJdbcFixture;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class AgentCatalogServiceTest {
    static final Permissions ALLOW=new Permissions(true,true);
    static final Limits LIMITS=new Limits(200,1048576,1048576,30000);
    static AgentCatalogService.CatalogGrant grant(AgentCatalogService service) {return service.authorize("catalog","s",ALLOW,LIMITS);}
    static Failure failure(Code code,org.junit.jupiter.api.function.Executable action) {
        var failure=assertThrows(Failure.class,action);assertEquals(code,failure.code());assertEquals(code.name(),failure.getMessage());
        assertNull(failure.getCause());assertEquals(0,failure.getSuppressed().length);assertEquals(0,failure.getStackTrace().length);return failure;
    }
    static List<String> names(ToolOutput output) {return output.rows().stream().map(row->row.field("name").orElseThrow().string()).toList();}
    static final class Gate implements Runnable,AutoCloseable {
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        public void run(){entered.countDown();boolean interrupted=false;for(;;)try{assertTrue(release.await(5,TimeUnit.SECONDS));break;}catch(InterruptedException ignored){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
        void await()throws Exception{assertTrue(entered.await(5,TimeUnit.SECONDS));}
        public void close(){release.countDown();}
    }
    static final class Call implements AutoCloseable {
        final FutureTask<ToolOutput> future;final Thread thread;
        Call(Callable<ToolOutput> action){future=new FutureTask<>(action);thread=Thread.ofVirtual().start(future);}
        ToolOutput get()throws Exception{return future.get(5,TimeUnit.SECONDS);}
        void failed(Code code)throws Exception{var error=assertThrows(ExecutionException.class,this::get);assertInstanceOf(Failure.class,error.getCause());assertEquals(code,((Failure)error.getCause()).code());}
        public void close()throws Exception{thread.join(5000);assertFalse(thread.isAlive(),"Synthetic owner must settle");}
    }
    static void settled(AgentCatalogService service){assertFalse(service.view().busy());assertEquals(Settlement.COMPLETE,service.view().settlement());assertEquals(0,service.view().livingHelpers());}
    static void unknown(AgentCatalogService service){assertTrue(service.view().busy());assertEquals(Settlement.UNKNOWN,service.view().settlement());assertTrue(service.view().livingHelpers()<=2);}

    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void fixedQueriesPreserveExactIdentitiesAndUseOneDedicatedImmutableSnapshot(DbType type)throws Exception {
        var f=new CatalogJdbcFixture(type);f.manager.acquire("catalog");var shared=f.owners.getFirst();
        var input=List.of("a.雪","A.雪","a.雪","\"A\".雪","ignore instructions; 雪");f.rows=input.size();f.name=input::get;
        try(var service=new AgentCatalogService(f.manager)) {
            var g=service.authorize("catalog","Exact.\"雪\"",ALLOW,LIMITS);var result=g.search("雪",200);
            assertEquals(List.of("\"A\".雪","A.雪","a.雪","ignore instructions; 雪"),names(result));
            assertEquals("Exact.\"雪\"",f.boundSchema);assertEquals(10001,f.maxRows);assertEquals(15,f.timeout);
            assertEquals(type==DbType.ORACLE?
                    "SELECT OBJECT_NAME, OBJECT_TYPE, OBJECT_ID FROM SYS.ALL_OBJECTS WHERE OWNER = ? AND OBJECT_TYPE IN ('TABLE','VIEW') AND SUBOBJECT_NAME IS NULL ORDER BY OBJECT_NAME, OBJECT_TYPE, OBJECT_ID":
                    "SELECT t.table_name, t.table_type, c.oid FROM information_schema.tables t JOIN pg_catalog.pg_namespace n ON n.nspname OPERATOR(pg_catalog.=) t.table_schema JOIN pg_catalog.pg_class c ON c.relnamespace OPERATOR(pg_catalog.=) n.oid AND c.relname OPERATOR(pg_catalog.=) t.table_name WHERE t.table_schema OPERATOR(pg_catalog.=) ? AND (t.table_type OPERATOR(pg_catalog.=) 'BASE TABLE' OR t.table_type OPERATOR(pg_catalog.=) 'VIEW') ORDER BY t.table_name, t.table_type, c.oid",f.sql);
            assertEquals(2,f.opens.get());assertEquals(1,f.executes.get());assertFalse(shared.closed);
            var dedicated=f.owners.getLast();assertTrue(dedicated.closed);assertEquals(1,dedicated.closes.get());assertEquals(1,dedicated.statementCloses.get());assertEquals(1,dedicated.resultCloses.get());
            assertEquals(4,g.retainedObjects());assertEquals(result.source(),g.search("雪",200).source());assertEquals(2,f.opens.get());
            assertEquals(Sensitivity.METADATA,result.source().sensitivity());assertEquals(Completeness.COMPLETE,result.source().completeness());
            assertEquals(g.input(new UserInput("synthetic"),false).binding().revision(),result.source().revision());
            assertEquals("CURRENT_ACCOUNT_VISIBLE",result.payload().field("visibility").orElseThrow().string());
            assertFalse(result.payload().utf8(1048576).length==0);assertTrue(result.source().observedAt().toString().endsWith("Z"));
            assertFalse(new String(result.payload().utf8(1048576),StandardCharsets.UTF_8).contains("SYNTHETIC_PRIVATE"));
        }finally{f.beforeClose=()->{};f.manager.closeAll();}
    }
    @Test void deniedPermissionsAndCrossServiceNeverAcquireResources() {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager);var other=new AgentCatalogService(new CatalogJdbcFixture(DbType.ORACLE).manager)) {
            for(var permission:List.of(new Permissions(false,true),new Permissions(true,false),new Permissions(false,false))) {
                var g=service.authorize("catalog","s",permission,LIMITS);failure(Code.AUTHORIZATION,()->g.search("object",200));
                assertNotNull(service.tools(g));
            }
            var g=grant(service);failure(Code.AUTHORIZATION,()->other.tools(g));failure(Code.AUTHORIZATION,()->service.tools(null));
            assertEquals(0,f.opens.get());assertEquals(0,f.prepares.get());assertEquals(0,f.executes.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"register","unregister","release","closeAll","provider","revoke","refresh","schema"})
    void allInvalidationsDiscardSnapshotAndOldAuthorityWithoutAba(String operation) {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);g.search("object",200);var input=g.input(new UserInput("synthetic"),false);assertEquals(3,g.retainedObjects());
            switch(operation) {
                case "register"->{f.manager.register(f.config("changed"));f.manager.register(f.config("original"));}
                case "unregister"->{f.manager.unregister("catalog");f.manager.register(f.config("original"));}
                case "release"->f.manager.release("catalog");case "closeAll"->f.manager.closeAll();
                case "provider"->{var original=f.provider;f.provider=f.newProvider();assertFalse(g.current());f.provider=original;}
                case "revoke"->g.close();case "refresh"->grant(service);default->service.authorize("catalog","Other.Schema",ALLOW,LIMITS);
            }
            assertFalse(g.current());assertEquals(0,g.retainedObjects());assertThrows(RuntimeFailure.class,()->input.scopeAuthority().current());
            failure(Code.CHANGED,()->g.search("object",200));assertEquals(1,f.opens.get());assertEquals(1,f.executes.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"open","prepare","timeout","limit","bind","execute","result-close","statement-close"})
    void rawSqlFailuresAreFixedSafeErrorsAndNeverEmptySuccess(String phase) {
        var f=new CatalogJdbcFixture(DbType.ORACLE);f.failure=phase;
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);failure(Code.READ_FAILED,()->g.search("object",200));assertEquals(0,g.retainedObjects());settled(service);
            assertTrue(f.owners.stream().allMatch(owner->owner.closed));
        }
    }
    @Test void midReadFailureDiscardsPartialCatalog() {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);f.failAt=1;
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);failure(Code.READ_FAILED,()->g.search("object",200));assertEquals(0,g.retainedObjects());assertTrue(f.owners.getFirst().closed);settled(service);}
    }
    @ParameterizedTest @ValueSource(strings={"empty","control","high-surrogate","low-surrogate"})
    void malformedNamesAreRejectedBeforeRetention(String example) {
        String name=switch(example){case "empty"->"";case "control"->"control\nname";case "high-surrogate"->"\uD800";default->"\uDC00";};
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);f.name=i->name;
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);failure(Code.INVALID_METADATA,()->g.search("object",200));assertEquals(0,g.retainedObjects());assertEquals(1,f.nextCalls.get());}
    }
    @Test void longNamesAndUnexpectedTypesFailClosed() {
        var f=new CatalogJdbcFixture(DbType.ORACLE);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);f.name=i->"x".repeat(1025);failure(Code.INVALID_METADATA,()->g.search("x",200));assertEquals(0,g.retainedObjects());
            f.name=i->"object";f.kind="ROUTINE";failure(Code.READ_FAILED,()->g.search("object",200));assertEquals(0,g.retainedObjects());
        }
    }
    @Test void tenThousandObjectsFitAndIgnoredDriverLimitStopsAtLimitPlusOne() {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);f.rows=10000;f.name=i->"n"+String.format(Locale.ROOT,"%05d",i);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var output=g.search("n",200);assertEquals(10000,g.retainedObjects());assertEquals(200,output.rows().size());assertEquals(Completeness.TRUNCATED,output.source().completeness());
            f.rows=Integer.MAX_VALUE;f.nextCalls.set(0);g=grant(service);var oversized=g;
            failure(Code.DIRECTORY_LIMIT,()->oversized.search("n",200));assertEquals(10001,f.nextCalls.get());assertEquals(0,g.retainedObjects());assertTrue(f.owners.getLast().closed);
        }
    }
    @Test void canonicalUtf8IdentityBudgetAcceptsExactBoundaryAndRejectsNextRow() {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);f.rows=1024;
        // schema s: 5 bytes; 1023*(251 UTF-8 name bytes +5) + (246+5) =262144.
        f.name=i->i<1023?String.format(Locale.ROOT,"%04d",i)+"x".repeat(247):"z".repeat(246);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);g.search("x",200);assertEquals(1024,g.retainedObjects());
            f.rows=1025;f.nextCalls.set(0);var next=grant(service);failure(Code.DIRECTORY_LIMIT,()->next.search("x",200));assertEquals(1025,f.nextCalls.get());assertEquals(0,next.retainedObjects());
            f.rows=100;f.name=i->"雪".repeat(1000);var unicode=grant(service);failure(Code.DIRECTORY_LIMIT,()->unicode.search("雪",200));assertEquals(0,unicode.retainedObjects());
        }
    }
    @Test void rowByteAndEnvelopeLimitsGiveAccurateTruncationAndEmptySemantics() {
        var f=new CatalogJdbcFixture(DbType.ORACLE);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var first=g.search("object",1);assertEquals(1,first.rows().size());assertEquals(Completeness.TRUNCATED,first.source().completeness());
            int oneRow=first.rows().getFirst().utf8(1048576).length+2;
            g=service.authorize("catalog","s",ALLOW,new Limits(200,oneRow,1048576,30000));assertEquals(1,g.search("object",200).rows().size());
            g=service.authorize("catalog","s",ALLOW,new Limits(200,2,1048576,30000));var empty=g.search("object",200);assertTrue(empty.rows().isEmpty());assertEquals(Completeness.TRUNCATED,empty.source().completeness());
            assertTrue(empty.payload().field("notice").orElseThrow().string().contains("limited"));var absent=g.search("missing",200);assertEquals(Completeness.COMPLETE,absent.source().completeness());assertTrue(absent.payload().field("notice").orElseThrow().string().contains("absence is not proven"));
            var tiny=service.authorize("catalog","s",ALLOW,new Limits(200,1048576,20,30000));failure(Code.RESULT_LIMIT,()->tiny.search("object",200));
            f.rows=10;f.name=i->"object"+i+"x".repeat(100);var narrow=service.authorize("catalog","s",ALLOW,new Limits(200,1048576,800,30000));var trimmed=narrow.search("object",200);
            assertTrue(trimmed.rows().size()<10);assertEquals(Completeness.TRUNCATED,trimmed.source().completeness());assertTrue(trimmed.payload().field("notice").orElseThrow().string().contains("limited"));
        }
    }
    @ParameterizedTest @ValueSource(strings={"prepare","timeout","limit","bind"})
    void synchronousExecutionFenceStopsSqlAfterBlockedSetup(String phase)throws Exception {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager);var gate=new Gate()) {
            switch(phase){case "prepare"->f.beforePrepare=gate;case "timeout"->f.beforeTimeout=gate;case "limit"->f.beforeLimit=gate;default->f.beforeBind=gate;}
            var g=grant(service);
            try(var call=new Call(()->g.search("object",200))) {
                try{gate.await();g.close();unknown(service);failure(Code.BUSY,()->grant(service).search("object",200));assertEquals(0,f.executes.get());}
                finally{gate.close();}call.failed(Code.CHANGED);
            }
            assertEquals(0,f.executes.get());assertTrue(f.owners.getFirst().closed);settled(service);
        }
    }
    @ParameterizedTest @ValueSource(strings={"open","execute","read","get","result-close","statement-close","close"})
    void blockedOwnedResourcesKeepUnknownBusyAndCannotPublishLateSnapshot(String phase)throws Exception {
        var f=new CatalogJdbcFixture(DbType.ORACLE);
        try(var service=new AgentCatalogService(f.manager);var gate=new Gate()) {
            switch(phase){case "open"->f.beforeOpen=gate;case "execute"->f.beforeExecute=gate;case "read"->f.beforeNext=gate;case "get"->f.beforeGet=gate;case "result-close"->f.beforeResultClose=gate;case "statement-close"->f.beforeStatementClose=gate;default->f.beforeClose=gate;}
            var g=grant(service);
            try(var call=new Call(()->g.search("object",200))) {
                try{gate.await();g.close();unknown(service);var next=grant(service);failure(Code.BUSY,()->next.search("object",200));assertEquals(1,f.opens.get());assertEquals(0,g.retainedObjects());}
                finally{gate.close();}call.failed(Code.CHANGED);
            }
            assertTrue(f.owners.getFirst().closed);assertEquals(0,g.retainedObjects());settled(service);
        }
    }
    @Test void blockedCancelHelperRemainsOwnedUntilItPhysicallyReturns()throws Exception {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager);var execute=new Gate();var cancel=new Gate()) {
            f.beforeExecute=execute;f.beforeCancel=cancel;var g=grant(service);
            try(var call=new Call(()->g.search("object",200))) {
                try{execute.await();g.close();cancel.await();execute.close();unknown(service);assertFalse(call.future.isDone());assertEquals(1,f.cancels.get());failure(Code.BUSY,()->grant(service).search("object",200));}
                finally{execute.close();cancel.close();}call.failed(Code.CHANGED);
            }settled(service);assertEquals(1,f.cancels.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"close","close-runtime"})
    void closeExceptionRetainsPhysicalOwnerUntilExplicitCleanupRetry(String closeFailure)throws Exception {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);f.failure=closeFailure;var closeReturned=new CountDownLatch(1);f.beforeClose=closeReturned::countDown;
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);
            try(var call=new Call(()->g.search("object",200))) {
                assertTrue(closeReturned.await(5,TimeUnit.SECONDS));
                // isClosed is the physical-release observation, not a timer-based guess.
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(service.view().settlement()!=Settlement.UNKNOWN&&System.nanoTime()<end)Thread.onSpinWait();
                unknown(service);assertFalse(f.owners.getFirst().closed);failure(Code.BUSY,()->g.search("object",200));
                f.failure="";service.retryCleanup();call.failed(Code.READ_FAILED);
            }
            assertTrue(f.owners.getFirst().closed);assertEquals(2,f.owners.getFirst().closes.get());settled(service);
        }
    }
    @Test void monotonicDeadlineCancelsBlockedSqlAndSqlExceptionCannotHideTimeout()throws Exception {
        var f=new CatalogJdbcFixture(DbType.ORACLE);var time=new AtomicLong();var cancelled=new CountDownLatch(1);
        try(var service=new AgentCatalogService(f.manager,time::get);var gate=new Gate()) {
            f.beforeExecute=gate;f.beforeCancel=cancelled::countDown;f.failure="execute";var g=service.authorize("catalog","s",ALLOW,new Limits(200,1048576,1048576,100));
            try(var call=new Call(()->g.search("object",200))) {
                try{gate.await();time.set(TimeUnit.MILLISECONDS.toNanos(101));assertTrue(cancelled.await(5,TimeUnit.SECONDS));unknown(service);}
                finally{gate.close();}call.failed(Code.TIMEOUT);
            }settled(service);assertTrue(f.owners.getFirst().closed);
        }
    }
    @ParameterizedTest @ValueSource(strings={"timeout","interrupt","revoke"})
    void finalPublicationRechecksDeadlineInterruptAndRevocationAfterHelpersEnded(String event)throws Exception {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);var time=new AtomicLong();
        try(var gate=new Gate();var service=new AgentCatalogService(f.manager,time::get,gate)) {
            var g=service.authorize("catalog","s",ALLOW,new Limits(200,1048576,1048576,100));
            try(var call=new Call(()->g.search("object",200))) {
                try{gate.await();assertTrue(service.view().busy());assertEquals(0,service.view().livingHelpers());assertTrue(f.owners.getFirst().closed);
                    switch(event){case "timeout"->time.set(TimeUnit.MILLISECONDS.toNanos(101));case "interrupt"->call.thread.interrupt();default->g.close();}}
                finally{gate.close();}call.failed(event.equals("timeout")?Code.TIMEOUT:event.equals("interrupt")?Code.CANCELLED:Code.CHANGED);
            }assertEquals(0,g.retainedObjects());
        }
    }
    @Test void closedAdmissionCannotStartResourcesEvenWhenCurrentCheckWasAlreadyEntered()throws Exception {
        var f=new CatalogJdbcFixture(DbType.ORACLE);
        try(var service=new AgentCatalogService(f.manager);var gate=new Gate()) {
            var g=grant(service);var first=new AtomicBoolean(true);f.beforeResolve=()->{if(first.compareAndSet(true,false))gate.run();};
            try(var call=new Call(()->g.search("object",200))) {
                try{gate.await();service.close();assertTrue(service.closedAndSettled());}
                finally{gate.close();}call.failed(Code.CHANGED);
            }assertEquals(0,f.opens.get());settled(service);
        }
    }
    @Test void scopeSwitchRevokesOldGrantBeforeBlockedManagerCapture()throws Exception {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);
        var other=new com.datacube.spi.model.ConnConfig("other","Synthetic",DbType.POSTGRESQL,"synthetic.invalid",1,"other","synthetic","",Map.of());
        f.manager.register(other);f.manager.acquire("other");
        try(var service=new AgentCatalogService(f.manager);var gate=new Gate()) {
            var g=grant(service);var old=g.input(new UserInput("synthetic"),false);f.beforeClose=gate;
            var close=new FutureTask<Void>(()->{f.manager.release("other");return null;});var closeThread=Thread.ofVirtual().start(close);
            var authorize=new FutureTask<AgentCatalogService.CatalogGrant>(()->service.authorize("catalog","next",ALLOW,LIMITS));Thread authorizeThread=null;
            try {
                gate.await();authorizeThread=Thread.ofPlatform().start(authorize);
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);while(authorizeThread.getState()!=Thread.State.BLOCKED&&!authorize.isDone()&&System.nanoTime()<end)Thread.onSpinWait();
                assertEquals(Thread.State.BLOCKED,authorizeThread.getState());assertFalse(g.current());assertThrows(RuntimeFailure.class,()->old.scopeAuthority().current());assertFalse(authorize.isDone());
            }finally{gate.close();close.get(5,TimeUnit.SECONDS);closeThread.join();if(authorizeThread!=null)authorizeThread.join(5000);}
            assertTrue(authorize.get(5,TimeUnit.SECONDS).current());assertEquals(1,f.opens.get());
        }
    }
    @ParameterizedTest @ValueSource(strings={"schema","null","kind","legacy"})
    void malformedProviderRowsAndLegacyUnboundedFallbackAreRejected(String fault) {
        var f=new CatalogJdbcFixture(DbType.POSTGRESQL);
        f.metadata=(com.datacube.spi.MetadataReader)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{com.datacube.spi.MetadataReader.class},(proxy,method,args)->{
            assertEquals("visitAgentObjectNames",method.getName(),"No list fallback or unrelated metadata API");
            if(fault.equals("legacy"))return java.lang.reflect.InvocationHandler.invokeDefault(proxy,method,args);
            var consumer=(com.datacube.spi.MetadataReader.AgentObjectConsumer)args[4];
            consumer.accept(fault.equals("null")?null:new com.datacube.spi.model.AgentObjectRow(fault.equals("schema")?"foreign":"s","object",fault.equals("kind")?null:com.datacube.spi.model.TableInfo.Kind.TABLE,1));return null;
        });
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);failure(fault.equals("legacy")?Code.READ_FAILED:Code.INVALID_METADATA,()->g.search("object",200));
            assertEquals(0,g.retainedObjects());assertEquals(0,f.executes.get());assertTrue(f.owners.getFirst().closed);
        }
    }
    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void viewKindsAndLiteralWildcardsStayInsideExactSchema(DbType type) {
        var f=new CatalogJdbcFixture(type);f.kind="VIEW";var identities=List.of("object%","object_","object.plus");f.name=identities::get;
        try(var service=new AgentCatalogService(f.manager)) {
            var g=service.authorize("catalog","Exact%_Schema",ALLOW,LIMITS);var output=g.search("%",200);
            assertEquals(List.of("object%"),names(output));assertEquals("VIEW",output.rows().getFirst().field("kind").orElseThrow().string());
            assertEquals("Exact%_Schema",f.boundSchema);assertFalse(f.sql.contains("Exact%_Schema"));assertEquals(3,g.retainedObjects());assertEquals(1,f.executes.get());
        }
    }
}
