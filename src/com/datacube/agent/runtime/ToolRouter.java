package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.protocol.ProtocolData.ToolCall;
import com.datacube.agent.protocol.ProtocolData.ToolDefinition;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.RuntimeData.Binding;
import com.datacube.agent.runtime.RuntimeData.ToolOutput;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Narrow host-owned transport for validated tool calls. Implementations never validate model arguments. */
public interface ToolRouter extends AutoCloseable {
    Routed call(SyntheticTool tool, ToolCall call, HostTools.Invocation invocation) throws Exception;
    View view();
    /** Nonblocking: refuse new calls, close bridge/client/child. Physical settlement is observed by View. */
    void abort();
    /** Retain the historical fact even if physical cleanup finishes later. */
    default void settlementUnknown() {}
    @Override void close();

    interface Factory {
        ToolRouter open(OpenRequest request) throws Exception;
        /** Host-only run-scoped preparation; concrete launchers resolve the command and secrets. */
        default GatewayProcessSpec prepare(UUID runId, Binding binding) throws Exception { return GatewayProcessSpec.none(); }
        default void discard(GatewayProcessSpec process) { }
    }

    interface HostCalls {
        Routed execute(SyntheticTool tool, HostTools.Invocation invocation) throws Exception;
    }

    record OpenRequest(UUID runId, Binding binding, List<ToolDefinition> definitions, HostCalls host, GatewayProcessSpec process) {
        public OpenRequest {
            if (runId == null || binding == null || definitions == null || host == null || process == null) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
            definitions = List.copyOf(definitions);
        }
    }

    record Routed(ToolOutput output, StrictJson.Value fact, int rowBytes, int envelopeBytes) {
        public Routed {
            if (output == null || fact == null || rowBytes < 0 || envelopeBytes < 1) throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);
        }
    }

    record View(boolean requested, boolean started, boolean callThreadEnded, boolean clientClosed,
                boolean transportExited, boolean bridgeStarted, boolean bridgeStopped, boolean handlerEnded,
                boolean childExited, boolean childForced, boolean streamsClosed, boolean aborted,
                long childPid, String exitEvidence, String commandKind, Optional<RuntimeFailure.Code> failure) {
        public View {
            if (exitEvidence == null || commandKind == null || failure == null) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
            failure = failure.isPresent() ? Optional.of(failure.orElseThrow()) : Optional.empty();
        }
        /** Even a never-started gateway must release its retained cleanup, bridge and scratch owners. */
        public boolean settled() {
            if (!requested) return true;
            return callThreadEnded && clientClosed && transportExited && bridgeStopped && handlerEnded
                    && childExited && streamsClosed;
        }
        @Override public String toString() { return "ToolRouterView[" + (aborted ? "aborted" : "active") + "," + (settled() ? "settled" : "pending")
                + ",pid=" + childPid + "," + exitEvidence + ",failure=" + failure.map(Enum::name).orElse("none") + "]"; }
    }
}
