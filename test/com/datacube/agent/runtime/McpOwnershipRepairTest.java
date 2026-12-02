package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.runtime.RuntimeData.Binding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.junit.jupiter.api.Assertions.*;

/** Physical owners, real children and bounded pipes; no SDK reflection or global-thread discovery. */
class McpOwnershipRepairTest {
    @org.junit.jupiter.api.io.TempDir Path directory;
    public static final class Helper {
        public static void main(String[] args)throws Exception{
            String mode=System.getProperty("repair.mode","signal");
            switch(mode){
                case "hold" -> {Thread.sleep(60000);return;}
                case "eof" -> {while(System.in.read()!=-1){};return;}
                case "bad-ready" -> System.err.println("A24_READY {broken");
                case "stderr-line" -> {System.err.write(new byte[RetainedStdioClientTransport.STDERR_LINE_BYTES+1]);System.err.flush();Thread.sleep(60000);return;}
                case "stderr-flood" -> {for(int i=0;i<1000;i++){System.err.println("x".repeat(1000));System.err.flush();}Thread.sleep(60000);return;}
                case "stdout-frame" -> {byte[] chunk=new byte[8192];Arrays.fill(chunk,(byte)'x');for(int i=0;i<=RetainedStdioClientTransport.STDOUT_FRAME_BYTES/chunk.length;i++)System.out.write(chunk);System.out.flush();Thread.sleep(60000);return;}
                case "descendant" -> {
                    var cmd=List.of(TestGatewayFactory.javaExecutable().toString(),"-Drepair.mode=hold","-cp",System.getProperty("java.class.path"),Helper.class.getName());
                    new ProcessBuilder(cmd).inheritIO().start();System.err.println("DESCENDANT_STARTED");Thread.sleep(60000);return;
                }
                default -> {}
            }
            Path signal=Path.of(System.getProperty("java.io.tmpdir")).resolve("diagnostic-signal");
            Thread.ofPlatform().daemon(true).start(()->{try{while(!Files.exists(signal))Thread.sleep(5);System.err.println("REPAIR_BLOCK");}catch(Exception ignored){}});
            com.datacube.agent.gateway.GatewayMain.main(args);
        }
    }
    static void until(BooleanSupplier test)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(!test.getAsBoolean()){if(System.nanoTime()>=end)fail("owner deadline");Thread.sleep(5);}}
    static void block(CountDownLatch release){boolean interrupt=false;for(;;)try{release.await();break;}catch(InterruptedException ignored){interrupt=true;}if(interrupt)Thread.currentThread().interrupt();}
    static final class Fixture implements AutoCloseable {
        final TestGatewayFactory factory;
        final GatewayProcessSpec spec;
        final McpToolRouter router;
        Fixture(String mode)throws Exception{
            factory=new TestGatewayFactory(List.of("-Drepair.mode="+mode),Helper.class.getName());
            UUID run=UUID.randomUUID();var binding=new Binding("repair","v1");
            var tools=new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,i->{throw new AssertionError("no host call");}),Set.of());
            var profile=new AgentProfile("repair",Set.of(SyntheticTool.SEARCH_CATALOG),true,false,new Budget(200,1048576,1048576,1048576,1048576,20,4,30000,32768));
            spec=factory.prepare(run,binding);
            router=new McpToolRouter(new ToolRouter.OpenRequest(run,binding,tools.definitions(profile,binding),(t,i)->{throw new AssertionError();},spec));
        }
        Process child(){var transport=router.ownedTransport();return transport==null?null:transport.retainedProcess();}
        void assertEnded()throws Exception{
            until(()->router.view().settled());
            var child=child();assertNotNull(child);assertFalse(child.isAlive());assertTrue(child.waitFor(1,TimeUnit.SECONDS));
            assertTrue(router.ownedTransport().ownedTasks().stream().noneMatch(Thread::isAlive));assertFalse(router.cleanupOwner().isAlive());
            assertFalse(Files.exists(spec.workingDirectory()));assertTrue(router.view().exitEvidence().contains("exit="+child.exitValue()));
            System.out.println("OWNED_CHILD pid="+child.pid()+" actualExit="+child.exitValue()+" alive="+child.isAlive()+" ownersAlive="+router.ownedTransport().ownedTasks().stream().filter(Thread::isAlive).count()+" cleanupAlive="+router.cleanupOwner().isAlive()+" "+router.view());
        }
        public void close()throws Exception{router.abort();until(()->router.view().settled());}
    }
    @Test void neverStartedRouterCannotSettleWhileCleanupOwnerIsStillExecuting()throws Exception {
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        try(var f=new Fixture("signal")) {
            f.router.beforeClientClose(()->{entered.countDown();block(release);});
            try{
                f.router.abort();assertTrue(entered.await(3,TimeUnit.SECONDS));
                assertFalse(f.router.view().started());assertNull(f.child());assertTrue(f.router.cleanupOwner().isAlive());
                assertFalse(f.router.view().settled());assertTrue(Files.exists(f.spec.workingDirectory()));
            }finally{release.countDown();}
            until(()->f.router.view().settled());assertFalse(f.router.cleanupOwner().isAlive());assertFalse(Files.exists(f.spec.workingDirectory()));
        }
    }

    @Test void blockedStderrConsumerCannotBeSettledByProcessExit()throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var stderrOwner=new AtomicReference<Thread>();
        try(var f=new Fixture("signal")){
            try{
                f.router.start();f.router.ownedTransport().setStdErrorHandler(line->{if(line.strip().equals("REPAIR_BLOCK")){stderrOwner.set(Thread.currentThread());entered.countDown();block(release);}});
                Files.writeString(f.spec.workingDirectory().resolve("diagnostic-signal"),"synthetic");
                assertTrue(entered.await(5,TimeUnit.SECONDS));long begin=System.nanoTime();f.router.abort();
                assertTrue(System.nanoTime()-begin<TimeUnit.MILLISECONDS.toNanos(200));assertTrue(f.child().waitFor(5,TimeUnit.SECONDS));
                assertTrue(stderrOwner.get().isAlive());assertFalse(f.router.view().settled());assertFalse(f.router.view().transportExited());
                var closer=f.router.cleanupOwner();for(int i=0;i<1000;i++)f.router.abort();assertSame(closer,f.router.cleanupOwner());
                f.router.settlementUnknown();
            }finally{release.countDown();}
            f.assertEnded();assertFalse(stderrOwner.get().isAlive());assertTrue(f.router.view().exitEvidence().contains("unknownReported=true"));
        }
    }
    @Test void blockedStderrKeepsActualRuntimeUnknownAndRejectsNextRunUntilRelease()throws Exception {
        var stderrEntered=new CountDownLatch(1);var stderrRelease=new CountDownLatch(1);
        var secondRound=new CountDownLatch(1);var modelRelease=new CountDownLatch(1);
        var routerRef=new AtomicReference<McpToolRouter>();var stderrOwner=new AtomicReference<Thread>();
        var delegate=new TestGatewayFactory(List.of("-Drepair.mode=signal"),Helper.class.getName());
        ToolRouter.Factory factory=new ToolRouter.Factory(){
            public GatewayProcessSpec prepare(UUID id,Binding binding)throws Exception{return delegate.prepare(id,binding);}
            public ToolRouter open(ToolRouter.OpenRequest request)throws Exception{var router=new McpToolRouter(request);routerRef.set(router);return router;}
            public void discard(GatewayProcessSpec spec){delegate.discard(spec);}
        };
        var tools=RuntimeHarness.search(invocation->{
            var router=routerRef.get();router.ownedTransport().setStdErrorHandler(line->{if(line.strip().equals("REPAIR_BLOCK")){
                stderrOwner.set(Thread.currentThread());stderrEntered.countDown();block(stderrRelease);
            }});
            Files.writeString(delegate.directories().getFirst().resolve("diagnostic-signal"),"synthetic");
            assertTrue(stderrEntered.await(5,TimeUnit.SECONDS));return RuntimeHarness.output();
        });
        try(var model=LoopbackModels.open(false,(request,round)->{
                if(round==1)return LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,List.of(RuntimeFixtures.search("one")),"",false));
                secondRound.countDown();block(modelRelease);
                return LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,List.of(),"withheld",false));
            });
            var harness=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,RuntimeHarness.profile(RuntimeHarness.DEFAULT),tools,10000,java.time.Duration.ofMillis(100),factory)) {
            var handle=harness.runtime.start(harness.input(false));
            try{
                assertTrue(secondRound.await(8,TimeUnit.SECONDS));long begin=System.nanoTime();handle.cancel();
                assertTrue(System.nanoTime()-begin<TimeUnit.MILLISECONDS.toNanos(200));
                var unknown=handle.await(java.time.Duration.ofSeconds(3));assertEquals(RuntimeData.Settlement.UNKNOWN,unknown.settlement());
                var router=routerRef.get();assertTrue(router.ownedTransport().retainedProcess().waitFor(5,TimeUnit.SECONDS));
                assertFalse(router.view().settled());assertTrue(stderrOwner.get().isAlive());assertTrue(unknown.settlementUnknownReported());
                assertEquals(RuntimeFailure.Code.BUSY,assertThrows(RuntimeFailure.class,()->harness.runtime.start(harness.input(false))).code());
                System.out.println("STDERR_UNKNOWN childPid="+router.ownedTransport().retainedProcess().pid()+" actualExit="+router.ownedTransport().retainedProcess().exitValue()+" stderrAlive="+stderrOwner.get().isAlive()+" "+handle.view());
            }finally{stderrRelease.countDown();modelRelease.countDown();}
            var done=RuntimeHarness.complete(handle);assertEquals(RuntimeData.State.CANCELLED,done.state());assertTrue(done.settlementUnknownReported());
            assertTrue(done.router().orElseThrow().settled());assertFalse(stderrOwner.get().isAlive());assertEquals(2,model.requests().size());
            assertTrue(routerRef.get().ownedTransport().ownedTasks().stream().noneMatch(Thread::isAlive));assertFalse(routerRef.get().cleanupOwner().isAlive());
            assertFalse(Files.exists(delegate.directories().getFirst()));System.out.println("STDERR_RELEASED "+done.router().orElseThrow());
        }
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void failedOrBlockedClientCloseRetainsSameCleanupOwnerUntilReleased(boolean blocking)throws Exception{
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var attempts=new AtomicInteger();
        try(var f=new Fixture("signal")){
            f.router.start();f.router.beforeClientClose(()->{attempts.incrementAndGet();entered.countDown();if(blocking)block(release);else if(release.getCount()>0)throw new IllegalStateException("synthetic");});
            try{
                f.router.abort();assertTrue(entered.await(5,TimeUnit.SECONDS));assertTrue(f.child().waitFor(5,TimeUnit.SECONDS));
                assertFalse(f.router.view().clientClosed());assertFalse(f.router.view().settled());assertTrue(f.router.cleanupOwner().isAlive());
                var owner=f.router.cleanupOwner();for(int i=0;i<100;i++)f.router.abort();assertSame(owner,f.router.cleanupOwner());
            }finally{release.countDown();}
            f.assertEnded();assertTrue(attempts.get()>0);assertTrue(f.router.view().clientClosed());
        }
    }
    @ParameterizedTest @ValueSource(strings={"hold","bad-ready","stderr-line","stderr-flood","stdout-frame","descendant"})
    void missingReadyAndPipeAbuseAlwaysRetainRealProcessAndTasks(String mode)throws Exception{
        try(var f=new Fixture(mode)){
            var result=new AtomicReference<Throwable>();var startup=Thread.ofPlatform().start(()->{try{f.router.start();}catch(Throwable t){result.set(t);}});
            List<ProcessHandle> descendants=new ArrayList<>();
            try{
                until(()->f.child()!=null);var process=f.child();assertTrue(process.pid()>0);
                if(mode.equals("descendant")){
                    Path javaName = TestGatewayFactory.javaExecutable().getFileName();
                    until(() -> process.descendants().filter(h -> h.info().command()
                            .map(c -> Path.of(c).getFileName().equals(javaName)).orElse(false))
                            .findFirst().map(descendants::add).orElse(false));
                }else if(!mode.equals("hold")&&!mode.equals("bad-ready"))until(()->f.router.ownedTransport().failed());
                else if(mode.equals("bad-ready"))until(()->!startup.isAlive());
                f.router.abort();startup.interrupt();startup.join(5000);assertFalse(startup.isAlive());
                assertNotNull(result.get());assertEquals(process.pid(),f.router.view().childPid());f.assertEnded();
                assertTrue(descendants.stream().noneMatch(ProcessHandle::isAlive));
                var transport=f.router.ownedTransport();assertTrue(transport.stderrBytes()<=RetainedStdioClientTransport.STDERR_TOTAL_BYTES);
                assertTrue(transport.longestStderr()<=RetainedStdioClientTransport.STDERR_LINE_BYTES);assertTrue(transport.largestFrame()<=RetainedStdioClientTransport.STDOUT_FRAME_BYTES);
                assertEquals(0,transport.queuedWrites());
                if(mode.equals("hold")||mode.equals("descendant"))assertTrue(f.router.view().childForced(),"force evidence comes from actual supervisor action");
                if(mode.startsWith("stderr")||mode.startsWith("stdout"))assertTrue(transport.failed());
            }finally{f.router.abort();startup.interrupt();startup.join(5000);}
        }
    }
    @Test void actualStdinEofEndsChildWithZeroOsExitAndAllOwnedTasks()throws Exception {
        var directory=Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")),"datacube-a24-");
        var command=io.modelcontextprotocol.client.transport.ServerParameters.builder(TestGatewayFactory.javaExecutable().toString())
                .args(List.of("-Drepair.mode=eof","-cp",System.getProperty("java.class.path"),Helper.class.getName())).env(Map.of()).build();
        var transport=new RetainedStdioClientTransport(command,new io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapperSupplier().get(),directory,Map.of(),()->{});
        try{
            transport.connect(message->message).block(java.time.Duration.ofSeconds(3));transport.requestStop();
            until(transport::terminateAndClose);
            System.out.println("EOF_CHILD pid="+transport.retainedProcess().pid()+" actualExit="+transport.retainedProcess().exitValue());
            assertEquals(0,transport.retainedProcess().exitValue());assertFalse(transport.forced());assertTrue(transport.streamsClosed());
            assertTrue(transport.ownedTasks().stream().noneMatch(Thread::isAlive));
        }finally{transport.requestStop();until(transport::terminateAndClose);Files.delete(directory);}
    }

    @Test void cancellationBeforeProcessStartStillOwnsAndKillsLateChild()throws Exception {
        var directory=Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")),"datacube-a24-");
        var command=io.modelcontextprotocol.client.transport.ServerParameters.builder(TestGatewayFactory.javaExecutable().toString())
                .args(List.of("-Drepair.mode=hold","-cp",System.getProperty("java.class.path"),Helper.class.getName())).env(Map.of()).build();
        var transport=new RetainedStdioClientTransport(command,new io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapperSupplier().get(),directory,Map.of(),()->{});
        var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var complete=new CountDownLatch(1);
        transport.beforeProcessStart(()->{entered.countDown();block(release);});
        try{
            transport.connect(message->message).subscribe(v->{},e->complete.countDown(),complete::countDown);
            assertTrue(entered.await(3,TimeUnit.SECONDS));transport.requestStop();
            assertNull(transport.retainedProcess());assertFalse(transport.tasksEnded());assertFalse(transport.childExited());
            release.countDown();assertTrue(complete.await(3,TimeUnit.SECONDS));until(transport::terminateAndClose);
            assertNotNull(transport.retainedProcess());System.out.println("LATE_CHILD pid="+transport.retainedProcess().pid()+" actualExit="+transport.retainedProcess().exitValue());assertFalse(transport.retainedProcess().isAlive());assertTrue(transport.streamsClosed());
            assertTrue(transport.ownedTasks().stream().noneMatch(Thread::isAlive));
        }finally{release.countDown();transport.requestStop();until(transport::terminateAndClose);Files.delete(directory);}
    }
    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void realWindowsDeleteSharingFailureRetainsCleanupOwnerUntilFileLeaseCloses()throws Exception {
        try(var f=new Fixture("signal")) {
            f.router.start();Path locked=f.spec.workingDirectory().resolve("owned-lock");Files.writeString(locked,"synthetic");
            try(var lease=java.nio.channels.FileChannel.open(locked,java.nio.file.StandardOpenOption.READ,com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)) {
                f.router.abort();until(()->!f.child().isAlive()&&f.router.ownedTransport().tasksEnded());
                assertTrue(Files.exists(locked));assertFalse(f.router.view().settled());assertTrue(f.router.cleanupOwner().isAlive());
                assertTrue(lease.isOpen());
            }
            f.assertEnded();assertFalse(Files.exists(locked));
        }
    }

    @Test void actualProcessStartFailureSettlesWithoutPretendingReadyChild()throws Exception{
        var dir=Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")),"datacube-a24-");
        try{
            var transport=new RetainedStdioClientTransport(io.modelcontextprotocol.client.transport.ServerParameters.builder(dir.resolve("absent.exe").toString()).build(),
                    new io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapperSupplier().get(),dir,Map.of(),()->{});
            assertThrows(RuntimeException.class,()->transport.connect(input->input).block(java.time.Duration.ofSeconds(3)));
            until(transport::tasksEnded);assertNull(transport.retainedProcess());assertTrue(transport.childExited());assertTrue(transport.streamsClosed());
        }finally{Files.delete(dir);}
    }
}
