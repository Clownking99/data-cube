package com.datacube.agent.runtime;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.datacube.agent.runtime.RuntimeData.*;

/** In-process host contract probe. Real HTTP/runtime cases are separate PreviewRuntimeTest cases. */
public final class PreviewToolProbe {
    public final UUID run=UUID.randomUUID();
    public final AtomicBoolean cancelled=new AtomicBoolean();
    public Runnable afterExecute=()->{};
    public boolean autoAccept=true;
    private final HostTools tools;private final Input input;private final Object lease=new Object();
    private final AgentProfile profile;private final Set<String> issued=new HashSet<>();private final List<HostTools.Invocation> calls=new ArrayList<>();
    public PreviewToolProbe(AgentCatalogService service,AgentCatalogService.CatalogGrant grant) {this(service,grant,new Budget(200,1048576,1048576,1048576,4194304,32,8,30000,32768));}
    public PreviewToolProbe(AgentCatalogService service,AgentCatalogService.CatalogGrant grant,Budget budget) {
        tools=service.tools(grant);input=grant.input(new UserInput("synthetic preview"),false);profile=new AgentProfile("synthetic-preview-probe",Set.of(SyntheticTool.values()),true,true,budget);
    }
    public ToolOutput preview(String query)throws Exception{return invoke(SyntheticTool.PREVIEW_QUERY,"query_id",query);}
    public ToolOutput status(String handle)throws Exception{return invoke(SyntheticTool.GET_JOB_STATUS,"job_id",handle);}
    public ToolOutput propose(StrictJson.Value draft)throws Exception{return invoke(SyntheticTool.PROPOSE_PREVIEW,"draft",draft);}
    public void acceptLast(){calls.getLast().acceptPublication();}
    public void settleLastSuccessfully(){calls.getLast().publishSettled();}
    public void rejectLast(){calls.getLast().rejectPublication();}
    public void trustIssuedForServiceNegativeTest(String handle){issued.add(handle);}
    public void discardRun(){cancelled.set(true);calls.forEach(HostTools.Invocation::rejectPublication);}
    private void check(){if(cancelled.get())throw new RuntimeFailure(RuntimeFailure.Code.CANCELLED);input.scopeAuthority().current();}
    private ToolOutput invoke(SyntheticTool tool,String field,String value)throws Exception{return invoke(tool,field,StrictJson.text(value));}
    private ToolOutput invoke(SyntheticTool tool,String field,StrictJson.Value value)throws Exception {
        var args=StrictJson.object(Map.of("scope",StrictJson.text(input.binding().scope()),"revision",StrictJson.text(input.binding().revision()),field,value));
        var call=new ToolCall(0,"probe-item","probe-"+UUID.randomUUID(),HostTools.name(tool),args);var contract=tools.validate(call,profile,input.binding(),issued);var budget=profile.budget();
        var invocation=new HostTools.Invocation(run,1,input.binding(),call,lease,this::check,cancelled::get,input.scopeAuthority(),budget.maxRows(),budget.maxRowBytes(),budget.maxResponseBytes(),budget.maxHistoryBytes());calls.add(invocation);
        try {var output=tools.execute(contract,invocation,lease);afterExecute.run();check();HostTools.result(output,input.binding(),profile,contract,budget.maxRows(),budget.maxRowBytes());if(autoAccept){invocation.acceptPublication();invocation.publishSettled();}issued.addAll(output.resultHandles());return output;}
        catch(Exception|Error failure){invocation.rejectPublication();throw failure;}
    }
}
