package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.agent.protocol.StrictJson;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.nio.file.Files;

/** Test-only official child launcher/provider replies for the actual FX product chain. */
public final class PreviewProductFixtures implements ToolRouter.Factory {
    private final TestGatewayFactory delegate=new TestGatewayFactory();
    private final List<McpToolRouter> routers=new CopyOnWriteArrayList<>();
    public GatewayProcessSpec prepare(UUID run,RuntimeData.Binding binding)throws Exception{return delegate.prepare(run,binding);}
    public ToolRouter open(ToolRouter.OpenRequest request)throws Exception{var router=(McpToolRouter)delegate.open(request);routers.add(router);return router;}
    public void discard(GatewayProcessSpec spec){delegate.discard(spec);}
    public List<ToolRouter.View> views(){return routers.stream().map(McpToolRouter::view).toList();}
    public List<Process> children(){return routers.stream().filter(r->r.ownedTransport()!=null&&r.ownedTransport().retainedProcess()!=null).map(r->r.ownedTransport().retainedProcess()).toList();}
    public boolean ownersEnded(){return routers.stream().allMatch(r->r.view().settled()&&(r.cleanupOwner()==null||!r.cleanupOwner().isAlive())&&(r.ownedTransport()==null||r.ownedTransport().ownedTasks().stream().noneMatch(Thread::isAlive)))&&delegate.directories().stream().noneMatch(Files::exists);}
    public static String proposeReply(Protocol protocol,boolean stream,byte[] request,int round){
        var calls=new ArrayList<RuntimeFixtures.Call>();
        if(round==1){
            var body=RuntimeFixtures.JSON.readTree(request);String scope=null,revision=null;
            for(var tool:body.get("tools")){var definition=protocol==Protocol.CHAT_COMPLETIONS?tool.get("function"):tool;
                if(definition.get("name").asString().equals("propose_preview")){var fields=definition.get("parameters").get("properties");scope=fields.get("scope").get("const").asString();revision=fields.get("revision").get("const").asString();}}
            if(scope==null)throw new AssertionError("propose definition missing");
            String object=null,amount=null,note=null;
            for(var item:body.get(protocol==Protocol.RESPONSES?"input":"messages")){
                var content=item.get("content");if(content==null||!content.isString())continue;
                tools.jackson.databind.JsonNode envelope;try{envelope=RuntimeFixtures.JSON.readTree(content.asString());}catch(RuntimeException notJson){continue;}
                var fact=envelope.get("fact");if(fact==null||!fact.has("columns")||!fact.get("name").asString().equals("object0"))continue;
                object=fact.get("object_id").asString();
                for(var column:fact.get("columns")){var name=column.get("name").asString();if(name.equals("amount"))amount=column.get("column_id").asString();if(name.equals("note"))note=column.get("column_id").asString();}
            }
            if(object==null||amount==null||note==null)throw new AssertionError("object0 metadata context missing");
            String draft="{\"scope\":"+RuntimeFixtures.quoted(scope)+",\"revision\":"+RuntimeFixtures.quoted(revision)+",\"draft\":{\"object_id\":"+RuntimeFixtures.quoted(object)+
                    ",\"projection\":["+RuntimeFixtures.quoted(note)+","+RuntimeFixtures.quoted(amount)+"],\"conditions\":[{\"column_id\":"+RuntimeFixtures.quoted(amount)+
                    ",\"operator\":\"GT\",\"value\":\"0.75\"}],\"order\":[{\"column_id\":"+RuntimeFixtures.quoted(amount)+",\"direction\":\"DESC\"}],\"max_rows\":3}}";
            calls.add(new RuntimeFixtures.Call("propose","propose_preview",draft));
        }
        return stream?RuntimeFixtures.stream(protocol,calls,"synthetic proposal answer",true):RuntimeFixtures.full(protocol,calls,"synthetic proposal answer",true);
    }
    public static String reply(Protocol protocol,boolean stream,byte[] request,int round){
        var calls=new ArrayList<RuntimeFixtures.Call>();
        if(round==1){var body=RuntimeFixtures.JSON.readTree(request);var all=body.get("tools");
            for(var tool:all){var definition=protocol==Protocol.CHAT_COMPLETIONS?tool.get("function"):tool;
                if(definition.get("name").asString().equals("preview_query")){
                    var fields=definition.get("parameters").get("properties");String scope=fields.get("scope").get("const").asString(),revision=fields.get("revision").get("const").asString();
                    String query=fields.get("query_id").get("enum").get(0).asString();
                    calls.add(new RuntimeFixtures.Call("preview","preview_query","{\"scope\":"+RuntimeFixtures.quoted(scope)+",\"revision\":"+RuntimeFixtures.quoted(revision)+",\"query_id\":"+RuntimeFixtures.quoted(query)+"}"));
                }
            }
            if(calls.size()!=1)throw new AssertionError("approved preview definition missing");
        }else if(round==2){
            var output=outputs(protocol,request).getFirst();var payload=output.field("fact").orElseThrow().field("payload").orElseThrow();var source=output.field("source").orElseThrow();
            calls.add(new RuntimeFixtures.Call("status","get_job_status","{\"scope\":"+RuntimeFixtures.quoted(source.field("scope").orElseThrow().string())+",\"revision\":"+RuntimeFixtures.quoted(source.field("revision").orElseThrow().string())+",\"job_id\":"+RuntimeFixtures.quoted(payload.field("result_ref").orElseThrow().string())+"}"));
        }
        return stream?RuntimeFixtures.stream(protocol,calls,"模型声称这是完整报表；宿主事实不受此文字影响",true):RuntimeFixtures.full(protocol,calls,"模型声称这是完整报表；宿主事实不受此文字影响",true);
    }
    public static List<StrictJson.Value> outputs(Protocol protocol,byte[] request){return PreviewRuntimeTest.results(protocol,request);}
}
