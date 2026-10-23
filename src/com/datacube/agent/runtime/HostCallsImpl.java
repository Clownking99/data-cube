package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.AgentProfile;
import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.runtime.RuntimeData.Binding;
import com.datacube.agent.runtime.RuntimeData.ToolOutput;

/** The only bridge from a tool transport back to authoritative host execution and envelope accounting. */
final class HostCallsImpl implements ToolRouter.HostCalls {
    private final HostTools tools;
    private final AgentProfile profile;
    private final Binding binding;
    private final Object lease;

    HostCallsImpl(HostTools tools, AgentProfile profile, Binding binding, Object lease) {
        this.tools = tools; this.profile = profile; this.binding = binding; this.lease = lease;
    }

    @Override public ToolRouter.Routed execute(SyntheticTool tool, HostTools.Invocation invocation) throws Exception {
        if (invocation == null) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        invocation.checkCurrent();
        ToolOutput output = tools.execute(tool, invocation, lease);
        if (output == null) throw new RuntimeFailure(RuntimeFailure.Code.TOOL_ERROR);
        HostTools.Prepared prepared = HostTools.result(output, binding, profile, tool,
                invocation.remainingRows(), invocation.remainingRowBytes());
        return new ToolRouter.Routed(output, prepared.value(), prepared.rowBytes(), prepared.envelopeBytes());
    }

    @Override public String toString() { return "HostCalls[authoritative]"; }
}
