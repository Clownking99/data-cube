package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.AgentProfile;
import com.datacube.agent.config.AgentSettings.Budget;
import com.datacube.agent.config.AgentSettings.Protocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static org.junit.jupiter.api.Assertions.*;

class McpGatewayTest {
    @TempDir Path directory;

    // A cold child JVM shares this run budget with all model and tool rounds.
    private static final AgentProfile GATEWAY_PROFILE = profile(new Budget(
            DEFAULT.maxRows(), DEFAULT.maxRowBytes(), DEFAULT.maxRequestBytes(), DEFAULT.maxResponseBytes(),
            DEFAULT.maxHistoryBytes(), DEFAULT.maxToolCalls(), DEFAULT.maxModelTurns(), 30_000, DEFAULT.maxEstimatedTokens()));

    private static View runGateway(RuntimeHarness harness) throws Exception {
        var handle = harness.runtime.start(harness.input(false));
        return complete(handle, Duration.ofMillis(GATEWAY_PROFILE.budget().runTimeoutMs()).plusSeconds(5));
    }

    @Test void abortBeforeStartSettlesWithoutChildOrScratch() throws Exception {
        var factory = new TestGatewayFactory();
        var binding = new Binding("scope1", "metadata1");
        var spec = factory.prepare(java.util.UUID.randomUUID(), binding);
        var harnessTools = search(invocation -> output());
        var profile = RuntimeHarness.profile(DEFAULT);
        var definitions = harnessTools.definitions(profile, binding);
        try (var router = new McpToolRouter(new ToolRouter.OpenRequest(java.util.UUID.randomUUID(), binding,
                definitions, (tool, invocation) -> { throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR); }, spec))) {
            router.abort();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (!router.view().settled() && System.nanoTime() < deadline) Thread.sleep(10);
            var view = router.view();
            assertTrue(view.settled(), view.toString());
            assertFalse(view.started());
            assertFalse(view.childExited() && view.childPid() > 0);
            assertTrue(view.exitEvidence().contains("nochild=1"));
            assertFalse(Files.exists(spec.workingDirectory()));
        } finally { factory.discard(spec); }
    }

    @Test void noToolCallNeverStartsGateway() throws Exception {
        var count = new AtomicInteger();
        var factory = new TestGatewayFactory();
        try (var model = LoopbackModels.open(false, (request, round) -> LoopbackModels.Reply.json(
                RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS, List.of(), "direct answer", false)));
             var harness = new RuntimeHarness(directory, model.base(), Protocol.CHAT_COMPLETIONS,
                     profile(DEFAULT), search(invocation -> { count.incrementAndGet(); return output(); }),
                     10000, Duration.ofSeconds(4), factory)) {
            var view = harness.run(false);
            assertEquals(State.COMPLETED, view.state());
            assertTrue(view.router().isEmpty());
            assertEquals(0, count.get());
            assertTrue(factory.directories().isEmpty());
        }
    }

    @Test void invalidToolCallNeverStartsGatewayAndNeverFallsBack()throws Exception {
        var count=new AtomicInteger();var factory=new TestGatewayFactory();
        var bad=new RuntimeFixtures.Call("bad","foreign_tool","{}");
        try(var model=LoopbackModels.open(false,(request,round)->LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,List.of(bad),"",false)));
            var harness=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,profile(DEFAULT),search(invocation->{count.incrementAndGet();return output();}),10000,Duration.ofSeconds(4),factory)) {
            var view=harness.run(false);assertEquals(State.FAILED,view.state());assertEquals(Optional.of(RuntimeFailure.Code.AUTHORIZATION),view.failure());
            assertEquals(0,count.get());assertTrue(factory.directories().isEmpty());assertTrue(view.router().isEmpty());assertEquals(1,model.requests().size());
        }
    }
    @Test void multipleToolRoundsReuseOnlyOneRunOwnedChild()throws Exception {
        var count=new AtomicInteger();var factory=new TestGatewayFactory();
        try(var model=LoopbackModels.open(false,(request,round)->LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,
                round<=2?List.of(RuntimeFixtures.search("call"+round)):List.of(),round<=2?"":"done",false)));
            var harness=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,GATEWAY_PROFILE,search(invocation->{count.incrementAndGet();return output();}),10000,Duration.ofSeconds(4),factory)) {
            var view=runGateway(harness);assertEquals(State.COMPLETED,view.state(),view.toString()+view.router());assertEquals(2,count.get());
            assertEquals(2,view.calls());assertEquals(3,model.requests().size());assertEquals(1,factory.directories().size());
            assertEquals(2,view.facts().stream().filter(f->f.state()==ToolState.SUCCESS).count());
            var router=view.router().orElseThrow();assertTrue(router.settled());assertFalse(ProcessHandle.of(router.childPid()).map(ProcessHandle::isAlive).orElse(false));
            assertFalse(Files.exists(factory.directories().getFirst()));
        }
    }

    @Test void factoryOpenFailureRetainsPreparedCleanupOwnerAndUnknownHistory()throws Exception {
        Path scratch=directory.resolve("synthetic-prepared-scratch");var released=new java.util.concurrent.atomic.AtomicBoolean();var discards=new AtomicInteger();
        ToolRouter.Factory factory=new ToolRouter.Factory(){
            public GatewayProcessSpec prepare(java.util.UUID id,Binding binding)throws Exception{Files.createDirectory(scratch);return GatewayProcessSpec.none();}
            public ToolRouter open(ToolRouter.OpenRequest request){throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);}
            public void discard(GatewayProcessSpec spec){discards.incrementAndGet();if(!released.get())throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);try{Files.deleteIfExists(scratch);}catch(Exception failure){throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);}}
        };
        try(var model=LoopbackModels.open(false,(request,round)->LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,List.of(RuntimeFixtures.search("one")),"",false)));
            var harness=new RuntimeHarness(directory,model.base(),Protocol.CHAT_COMPLETIONS,profile(DEFAULT),search(invocation->output()),10000,Duration.ofMillis(100),factory)) {
            var handle=harness.runtime.start(harness.input(false));
            try{
                var unknown=handle.await(Duration.ofSeconds(3));assertEquals(Settlement.UNKNOWN,unknown.settlement());assertTrue(unknown.settlementUnknownReported());
                assertFalse(unknown.taskEnded());assertTrue(Files.isDirectory(scratch));assertTrue(discards.get()>0);
                assertEquals(RuntimeFailure.Code.BUSY,assertThrows(RuntimeFailure.class,()->harness.runtime.start(harness.input(false))).code());
            }finally{released.set(true);}
            var done=complete(handle);assertEquals(State.FAILED,done.state());assertEquals(Optional.of(RuntimeFailure.Code.TOOL_ERROR),done.failure());
            assertTrue(done.settlementUnknownReported());assertTrue(done.taskEnded());assertFalse(Files.exists(scratch));assertEquals(1,model.requests().size());
        }
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> tamperModes() {
        return java.util.stream.Stream.of(
                org.junit.jupiter.params.provider.Arguments.of("text", 1, RuntimeFailure.Code.TOOL_ERROR),
                org.junit.jupiter.params.provider.Arguments.of("structured", 1, RuntimeFailure.Code.TOOL_ERROR),
                org.junit.jupiter.params.provider.Arguments.of("absent", 0, RuntimeFailure.Code.TOOL_ERROR),
                org.junit.jupiter.params.provider.Arguments.of("extra", 0, RuntimeFailure.Code.PROTOCOL));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("tamperModes")
    void tamperedOrExtraToolResultsAreNeverPublished(String mode, int expectedExecutions,
                                                      RuntimeFailure.Code expectedFailure) throws Exception {
        var count = new AtomicInteger();
        var factory = TestGatewayFactory.tampering(mode);
        try (var model = LoopbackModels.open(false, (request, round) -> round == 1
                ? LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,
                        List.of(RuntimeFixtures.search("one")), "", false))
                : LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,
                        List.of(), "should never be requested", false)));
             var harness = new RuntimeHarness(directory, model.base(), Protocol.CHAT_COMPLETIONS,
                     GATEWAY_PROFILE, search(invocation -> { count.incrementAndGet(); return output(); }),
                     10000, Duration.ofSeconds(4), factory)) {
            var view = runGateway(harness);
            assertEquals(expectedFailure, view.failure().orElseThrow(), String.valueOf(view.router()));
            assertEquals(State.FAILED, view.state());
            assertEquals(expectedExecutions, count.get());
            assertEquals(0, view.rows());
            assertEquals(1, model.requests().size(), "no continuation may carry a forged fact");
            assertEquals(1, view.facts().size());
            assertEquals(ToolState.ERROR, view.facts().getFirst().state());
            assertTrue(view.facts().getFirst().output().isEmpty());
            assertTrue(view.router().isPresent());
            assertEquals(expectedFailure, view.router().orElseThrow().failure().orElseThrow());
        }
    }

    @Test void cancelDuringRealChildCallPublishesNoFactAndPhysicallySettles() throws Exception {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var count = new AtomicInteger();
        var tools = search(invocation -> {
            count.incrementAndGet();
            entered.countDown();
            uninterruptible(release);
            invocation.checkCurrent();
            return output();
        });
        var factory = new TestGatewayFactory();
        try (var model = LoopbackModels.open(false, (request, round) -> round == 1
                ? LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,
                        List.of(RuntimeFixtures.search("one")), "", false))
                : LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,
                        List.of(), "must not continue", false)));
             var harness = new RuntimeHarness(directory, model.base(), Protocol.CHAT_COMPLETIONS,
                     GATEWAY_PROFILE, tools, 10000, Duration.ofSeconds(1), factory)) {
            var handle = harness.runtime.start(harness.input(false));
            try {
                assertTrue(entered.await(GATEWAY_PROFILE.budget().runTimeoutMs(), java.util.concurrent.TimeUnit.MILLISECONDS),
                        "child gateway must enter the host handler before cancellation");
                handle.cancel();
                var unknown = handle.await(Duration.ofSeconds(3));
                assertEquals(Settlement.UNKNOWN, unknown.settlement(), unknown.toString());
                assertTrue(unknown.settlementUnknownReported());
                assertFalse(unknown.router().orElseThrow().settled());
                assertEquals(RuntimeFailure.Code.BUSY,assertThrows(RuntimeFailure.class,()->harness.runtime.start(harness.input(false))).code());
                assertFalse(unknown.router().orElseThrow().handlerEnded(),
                        "blocked bridge handler must keep settlement open");
                assertEquals(1, count.get());
                assertEquals(ToolState.OUTCOME_UNKNOWN, unknown.facts().getFirst().state());
                assertTrue(unknown.facts().getFirst().output().isEmpty());
                var router = unknown.router().orElseThrow();
                assertTrue(router.started());
                assertTrue(router.childPid() > 0);
            } finally { release.countDown(); }
            var view = complete(handle);
            assertEquals(State.CANCELLED, view.state());
            assertEquals(Optional.of(RuntimeFailure.Code.CANCELLED), view.failure());
            assertEquals(1, count.get());
            assertEquals(1, model.requests().size(), "cancelled run must not continue");
            var router = view.router().orElseThrow();
            assertTrue(router.childExited());
            assertTrue(router.clientClosed());
            assertTrue(router.transportExited());
            assertTrue(router.bridgeStopped());
            assertTrue(router.handlerEnded());
            assertTrue(router.settled(), router.toString());
            System.out.println("RUNTIME_CHILD "+router);
            assertTrue(router.exitEvidence().contains("unknownReported=true"));
            assertTrue(view.settlementUnknownReported());
            var live = ProcessHandle.of(router.childPid());
            assertTrue(live.isEmpty() || !live.orElseThrow().isAlive(), "child must be physically gone");
            assertFalse(Files.exists(factory.directories().getFirst()), "scratch must be removed");
        }
    }

    @Test void realChildGatewayExecutesAuthoritativeCallAndPhysicallySettles() throws Exception {
        var thread = new AtomicReference<String>();
        var count = new AtomicInteger();
        var tools = search(invocation -> {
            thread.set(Thread.currentThread().getName());
            count.incrementAndGet();
            return output();
        });
        var factory = new TestGatewayFactory();
        try (var model = LoopbackModels.open(false, (request, round) -> round == 1
                ? LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,
                        List.of(RuntimeFixtures.search("one")), "", false))
                : LoopbackModels.Reply.json(RuntimeFixtures.full(Protocol.CHAT_COMPLETIONS,
                        List.of(), "done", false)));
             var harness = new RuntimeHarness(directory, model.base(), Protocol.CHAT_COMPLETIONS,
                     GATEWAY_PROFILE, tools, 10000, Duration.ofSeconds(4), factory)) {
            var view = runGateway(harness);
            assertEquals(State.COMPLETED, view.state(), () -> "failure=" + view.failure() + " router=" + view.router());
            assertEquals(1, count.get());
            assertEquals(1, view.calls());
            assertTrue(thread.get().startsWith("a24-bridge-"), thread.get());
            var router = view.router().orElseThrow();
            assertTrue(router.requested());
            assertTrue(router.started());
            assertTrue(router.childPid() > 0);
            assertTrue(router.childExited());
            assertTrue(router.clientClosed());
            assertTrue(router.transportExited());
            assertTrue(router.settled());
            System.out.println("RUNTIME_CHILD "+router);
            assertTrue(router.exitEvidence().contains("pid="));
            assertTrue(router.exitEvidence().contains("ready=1"));
            var handle = ProcessHandle.of(router.childPid());
            assertTrue(handle.isEmpty() || !handle.orElseThrow().isAlive(), "child must be physically gone");
            assertEquals(1, factory.directories().size());
            assertFalse(Files.exists(factory.directories().getFirst()), "scratch must be removed");
        }
    }
}
