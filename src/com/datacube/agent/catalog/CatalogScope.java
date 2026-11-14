package com.datacube.agent.catalog;

import com.datacube.agent.protocol.ProtocolData.Context;
import com.datacube.agent.protocol.ProtocolData.ToolDefinition;
import com.datacube.agent.runtime.HostTools;
import com.datacube.agent.runtime.RuntimeData.Binding;
import com.datacube.agent.runtime.RuntimeData.ScopeAuthority;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Immutable host-consumable scope bundle: one grant, one sealed snapshot, one context and tool instance. */
public final class CatalogScope implements AutoCloseable {
    public record ScopeObject(String id, String name, String kind) {
        public ScopeObject {
            if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                    || name == null || name.isBlank() || name.length() > 1024
                    || name.codePoints().anyMatch(c -> Character.isISOControl(c) || c >= 0xD800 && c <= 0xDFFF)
                    || !Set.of("TABLE", "VIEW").contains(kind)) throw AgentCatalogService.fail(AgentCatalogService.Code.INVALID_METADATA);
        }
        @Override public String toString() { return "ScopeObject[" + kind + "]"; }
    }

    private final AgentCatalogService.CatalogGrant grant;
    private final Binding binding;
    private final ScopeAuthority authority;
    private final List<Context> contexts;
    private final HostTools tools;
    private final List<ToolDefinition> definitions;
    private final List<ScopeObject> objects;
    private final Instant observedAt;
    private final String provenanceLabel, provenanceVersion;
    private final AtomicBoolean closed = new AtomicBoolean();

    CatalogScope(AgentCatalogService.CatalogGrant grant, Binding binding, ScopeAuthority authority,
                 List<Context> contexts, HostTools tools, List<ToolDefinition> definitions,
                 List<ScopeObject> objects, Instant observedAt, String provenanceLabel, String provenanceVersion) {
        this.grant = Objects.requireNonNull(grant);
        this.binding = Objects.requireNonNull(binding);
        this.authority = Objects.requireNonNull(authority);
        this.contexts = List.copyOf(contexts);
        this.tools = Objects.requireNonNull(tools);
        this.definitions = List.copyOf(definitions);
        this.objects = List.copyOf(objects);
        this.observedAt = Objects.requireNonNull(observedAt);
        this.provenanceLabel = Objects.requireNonNull(provenanceLabel);
        this.provenanceVersion = Objects.requireNonNull(provenanceVersion);
    }

    public Binding binding() { return binding; }
    public ScopeAuthority authority() { return authority; }
    public List<Context> contexts() { return contexts; }
    public HostTools tools() { return tools; }
    public List<ToolDefinition> definitions() { return definitions; }
    public List<ScopeObject> objects() { return objects; }
    public Instant observedAt() { return observedAt; }
    public String provenanceLabel() { return provenanceLabel; }
    public String provenanceVersion() { return provenanceVersion; }
    public boolean valid() { return !closed.get() && grant.current(); }

    /** Latest host-validated pending proposal, if this scope is still current. Never a capability. */
    public Optional<CatalogPreview.Proposal> previewProposal() {
        var proposal = grant.previewProposal.get();
        return valid() && proposal != null ? Optional.of(proposal) : Optional.empty();
    }
    public boolean dismissPreviewProposal(CatalogPreview.Proposal expected) {
        return expected!=null&&valid()&&grant.previewProposal.compareAndSet(expected,null);
    }

    @Override public void close() {
        if (closed.compareAndSet(false, true)) grant.close();
    }
    @Override public String toString() { return "CatalogScope[host-bound," + (valid() ? "current" : "invalid") + "]"; }
}
