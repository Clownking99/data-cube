package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.protocol.ProtocolData.ToolCall;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** In-process router for explicitly non-production use. Never selected by a gateway failure path. */
final class DirectToolRouter implements ToolRouter {
    static final Factory FACTORY = new Factory() {
        @Override public ToolRouter open(OpenRequest request) { return new DirectToolRouter(request.host()); }
    };

    private final HostCalls host;
    private final AtomicInteger inFlight = new AtomicInteger();
    private volatile boolean aborted;

    private DirectToolRouter(HostCalls host) { this.host = host; }

    @Override public Routed call(SyntheticTool tool, ToolCall call, HostTools.Invocation invocation) throws Exception {
        if (aborted) throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);
        inFlight.incrementAndGet();
        try { return host.execute(tool, invocation); }
        finally { inFlight.decrementAndGet(); }
    }

    @Override public View view() {
        return new View(true, false, inFlight.get() == 0, true, true, false, true, true,
                true, false, true, aborted, 0, "in-process", "DIRECT", Optional.empty());
    }

    @Override public void abort() { aborted = true; }
    @Override public void close() { abort(); }
    @Override public String toString() { return "DirectToolRouter[test-only]"; }
}
