package com.datacube.agent.runtime;

import com.datacube.agent.catalog.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.spi.model.DbType;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.PreviewRuntimeTest.*;
import static com.datacube.service.PreviewTestFixtures.field;
import static org.junit.jupiter.api.Assertions.*;

/** New host approval -> official MCP child -> bridge -> actual in-flight mock JDBC. */
class PreviewApprovalMcpCancellationTest {
    @TempDir Path directory;
    static Stream<Arguments> phases(){return Stream.of("business-execute","business-next","business-result-close","business-statement-close","rollback","connection-close","cancel").flatMap(phase->Stream.of(false,true).map(revoke->Arguments.of(phase,revoke)));}
    @ParameterizedTest @MethodSource("phases")
    void cancelOrRevokeKeepsPhysicalJdbcAndBridgeOwnerUntilReleased(String phase,boolean revoke)throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var cancelEntered=new CountDownLatch(1);var cancelRelease=new CountDownLatch(1);
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var delegate=new TestGatewayFactory();var routerRef=new AtomicReference<McpToolRouter>();
        ToolRouter.Factory factory=new ToolRouter.Factory(){
            public GatewayProcessSpec prepare(UUID run,Binding binding)throws Exception{return delegate.prepare(run,binding);}
            public ToolRouter open(ToolRouter.OpenRequest request)throws Exception{var router=new McpToolRouter(request);routerRef.set(router);return router;}
            public void discard(GatewayProcessSpec spec){delegate.discard(spec);}
        };
        var budget=new Budget(200,1048576,1048576,1048576,4194304,32,8,30000,32768);
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var grant=service.authorize("catalog","Exact.雪",new AgentCatalogService.Permissions(true,true,true,true),new AgentCatalogService.Limits(200,1048576,1048576,30000));
            String id=grant.listObjects().getFirst().id();var binding=new CatalogPreview.HostBinding(new Object(),1,1,"Synthetic display",RuntimeHarness.profile(budget),()->true);
            var prepared=grant.preparePreview(List.of(id),"synthetic approval","v1",binding);var columns=field(prepared.objects().at(0),"columns");var ids=new ArrayList<String>();for(int i=0;i<columns.size();i++)ids.add(field(columns.at(i),"column_id").string());
            var ticket=grant.reviewPreview(prepared,new CatalogPreview.Draft(id,ids,List.of(),List.of(),3),binding);var bundle=grant.approvePreview(ticket,binding);assertEquals(0,f.business.get());
            var input=grant.input(new UserInput("synthetic approved raw preview"),false);
            f.hooks.put(phase.equals("cancel")?"business-execute":phase,()->{entered.countDown();RuntimeHarness.uninterruptible(release);});
            if(phase.equals("cancel"))f.hooks.put("cancel",()->{cancelEntered.countDown();RuntimeHarness.uninterruptible(cancelRelease);});
            try(var model=LoopbackModels.open(false,(request,n)->{assertEquals(1,n,"cancelled preview cannot produce another model round");return reply(Protocol.CHAT_COMPLETIONS,false,List.of(call(input.binding(),"approved-preview","preview_query","query_id",ticket.queryId())));});
                var harness=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,RuntimeHarness.profile(budget),bundle.tools(),10000,Duration.ofMillis(100),factory)) {
                var handle=harness.runtime.start(input);
                try {
                    assertTrue(entered.await(10,TimeUnit.SECONDS),phase+" must enter actual JDBC phase");var router=routerRef.get();assertNotNull(router);assertTrue(router.view().started());assertEquals(1,f.business.get());
                    if(revoke)grant.close();else handle.cancel();
                    if(phase.equals("cancel"))assertTrue(cancelEntered.await(5,TimeUnit.SECONDS));
                    var unknown=handle.await(Duration.ofSeconds(3));assertEquals(Settlement.UNKNOWN,unknown.settlement());assertTrue(service.view().busy());
                    assertFalse(router.view().handlerEnded());assertFalse(router.view().settled());assertTrue(router.cleanupOwner().isAlive());
                    assertEquals(1,model.requests().size());assertEquals(0,grant.retainedPreviewResults());
                    if(!revoke)assertEquals(RuntimeFailure.Code.BUSY,assertThrows(RuntimeFailure.class,()->harness.runtime.start(input)).code());
                    assertTrue(router.ownedTransport().retainedProcess().waitFor(5,TimeUnit.SECONDS));assertFalse(router.view().settled(),"child exit is not JDBC/bridge settlement");
                    release.countDown();
                    if(phase.equals("cancel")){assertFalse(router.view().handlerEnded(),"blocked Statement.cancel retains physical owner");cancelRelease.countDown();}
                    var complete=RuntimeHarness.complete(handle);assertEquals(Settlement.COMPLETE,complete.settlement());assertTrue(complete.settlementUnknownReported());
                    assertEquals(1,f.business.get(),"no automatic SQL retry");assertEquals(1,f.rollbacks.get());assertEquals(0,f.commits.get());assertEquals(1,model.requests().size());
                    assertTrue(service.view().busy()==false);assertEquals(0,grant.reservedPreviewResults());assertTrue(f.catalog.owners.stream().allMatch(owner->owner.closed));
                    assertTrue(router.view().settled());assertTrue(router.view().handlerEnded());assertFalse(router.cleanupOwner().isAlive());assertTrue(router.ownedTransport().ownedTasks().stream().noneMatch(Thread::isAlive));
                    assertTrue(delegate.directories().stream().noneMatch(Files::exists));var child=router.ownedTransport().retainedProcess();assertFalse(child.isAlive());
                    System.out.println("A31_APPROVED_MCP phase="+phase+" revoke="+revoke+" pid="+child.pid()+" actualExit="+child.exitValue()+" business="+f.business.get()+" rollback="+f.rollbacks.get()+" handlerEnded="+router.view().handlerEnded()+" settled="+router.view().settled());
                }finally{release.countDown();cancelRelease.countDown();handle.cancel();}
            }
        }finally{release.countDown();cancelRelease.countDown();f.catalog.manager.closeAll();}
    }
}
