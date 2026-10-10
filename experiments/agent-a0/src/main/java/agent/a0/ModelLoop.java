package agent.a0;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.nio.ByteBuffer;
import java.io.*;

/** Two fixed loopback protocol shapes; this is not a provider compatibility adapter. */
final class ModelLoop implements AutoCloseable {
    final HttpServer server;final Path output;final String style,scenario;int turns;
    final CountDownLatch stop=new CountDownLatch(1);final ExecutorService executor=Executors.newCachedThreadPool();
    final CountDownLatch terminalEntered=new CountDownLatch(1),terminalRelease=new CountDownLatch(1);
    ModelLoop(Path output,String style,String scenario)throws Exception{
        this.output=output;this.style=style;this.scenario=scenario;Files.createDirectories(output);
        server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
        server.setExecutor(executor);
        server.createContext("/model",exchange->{try{
            byte[] input=exchange.getRequestBody().readNBytes(16385);
            if(input.length>16384){exchange.sendResponseHeaders(413,-1);exchange.close();return;}
            int turn=++turns;Files.write(output.resolve("http-"+turn+"-request.json"),input);
            validateRequest(Json.object(new String(input,StandardCharsets.UTF_8)),turn);
            if(scenario.equals("terminal-block")&&turn==3){terminalEntered.countDown();if(!terminalRelease.await(5,TimeUnit.SECONDS))throw new IllegalStateException("TERMINAL_GATE_TIMEOUT");}
            if(scenario.equals("stall-body")){exchange.getResponseHeaders().add("Content-Type","application/json");exchange.sendResponseHeaders(200,0);exchange.getResponseBody().write('{');exchange.getResponseBody().flush();Files.writeString(output.resolve("body-stalled"),"entered");stop.await();exchange.close();return;}
            String raw;
            if(scenario.equals("half"))raw="{\"output\":[{\"arguments\":\"{\\\"schema\\\"";
            else if(scenario.equals("sse-half"))raw="event: response.function_call_arguments.delta\ndata: {\"delta\":\"{\"}\n\n";
            else if(scenario.equals("huge"))raw="x".repeat(17000);
            else if(turn<=2 && !(scenario.equals("clarify")&&turn==2)){
                String name=turn==1?"get_metric_definition":"preview_query";
                Map<String,Object> args=new LinkedHashMap<>(Experiment.args());
                if(turn==1)args.put("metricId",scenario.equals("clarify")?"missing":"net-sales-1");else {args.put("queryId","monthly_sales_v1");args.put("bindings",Map.of());}
                String id="call-"+turn;
                raw=style.equals("responses")?Json.text(Map.of("id","response-"+turn,"output",List.of(Map.of("type","function_call","name",name,"call_id",id,"arguments",Json.text(args))))):Json.text(Map.of("id","chat-"+turn,"choices",List.of(Map.of("message",Map.of("tool_calls",List.of(Map.of("id",id,"type","function","function",Map.of("name",name,"arguments",Json.text(args)))))))));
                if(scenario.equals("multi")){var response=Json.object(raw);if(style.equals("responses")){var calls=Json.rows(response.get("output"));response.put("output",List.of(calls.getFirst(),calls.getFirst()));}else{var message=Json.map(Json.rows(response.get("choices")).getFirst().get("message"));var calls=Json.rows(message.get("tool_calls"));message.put("tool_calls",List.of(calls.getFirst(),calls.getFirst()));}raw=Json.text(response);}
            }else raw=style.equals("responses")?Json.text(Map.of("id","response-"+turn,"output",List.of(Map.of("type","message","role","assistant","content",List.of(Map.of("type","output_text","text","synthetic final")))))):Json.text(Map.of("id","chat-"+turn,"choices",List.of(Map.of("message",Map.of("content","synthetic final")))));
            byte[] body=raw.getBytes(StandardCharsets.UTF_8);Files.write(output.resolve("http-"+turn+"-response.json"),body);exchange.getResponseHeaders().add("Content-Type",scenario.equals("sse-half")?"text/event-stream":"application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
            }catch(Exception error){Files.writeString(output.resolve("mock-validation-error.txt"),error.toString());try{exchange.sendResponseHeaders(400,-1);}finally{exchange.close();}}
        });server.start();
    }
    URI uri(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/model");}
    void validateRequest(Map<String,Object> request,int turn){
        Host.check("synthetic-only".equals(request.get("model")),"MODEL_REQUIRED");Set<String> names=new HashSet<>();
        for(var entry:Json.rows(request.get("tools"))){var function=style.equals("responses")?entry:Json.map(entry.get("function"));String name=function.get("name").toString();names.add(name);Host.check(ToolGate.schema(name).equals(function.get("parameters")),"DISCOVERED_SCHEMA_REQUIRED");}
        Host.check(names.equals(new HashSet<>(ToolGate.TOOLS)),"FIVE_TOOLS_REQUIRED");var messages=Json.rows(request.get(style.equals("responses")?"input":"messages"));
        if(turn==1)Host.check("user".equals(messages.getFirst().get("role")),"USER_REQUIRED");
        else{var message=messages.getLast();String id="call-"+(turn-1);
            if(style.equals("responses")){Host.check(("response-"+(turn-1)).equals(request.get("previous_response_id")),"CONTINUATION_REQUIRED");Host.check(id.equals(message.get("call_id")),"CALL_ID_MISMATCH");}
            else{Host.check("user".equals(messages.getFirst().get("role"))&&messages.size()==1+2*(turn-1),"CHAT_HISTORY_REQUIRED");var assistant=messages.get(messages.size()-2);Host.check("assistant".equals(assistant.get("role"))&&id.equals(Json.rows(assistant.get("tool_calls")).getFirst().get("id")),"ASSISTANT_CALL_REQUIRED");Host.check(id.equals(message.get("tool_call_id")),"TOOL_ID_MISMATCH");}
            var result=Json.object(message.get(style.equals("responses")?"output":"content").toString());Host.check(id.equals(result.get("requestId"))&&"SUCCESS".equals(result.get("status")),"MATCHED_RESULT_REQUIRED");
        }
    }
    @Override public void close(){stop.countDown();terminalRelease.countDown();server.stop(0);executor.shutdownNow();try{if(!executor.awaitTermination(2,TimeUnit.SECONDS))throw new IllegalStateException("MOCK_NOT_SETTLED");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}}

    static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        final CompletableFuture<byte[]> result=new CompletableFuture<>();final ByteArrayOutputStream bytes=new ByteArrayOutputStream();java.util.concurrent.Flow.Subscription subscription;
        public CompletionStage<byte[]> getBody(){return result;}
        public void onSubscribe(java.util.concurrent.Flow.Subscription s){subscription=s;s.request(1);}
        public void onNext(List<ByteBuffer> buffers){for(var buffer:buffers){if(bytes.size()+buffer.remaining()>16384){subscription.cancel();result.completeExceptionally(new IOException("MODEL_BYTES"));return;}byte[] part=new byte[buffer.remaining()];buffer.get(part);bytes.writeBytes(part);}subscription.request(1);}
        public void onError(Throwable error){result.completeExceptionally(error);}
        public void onComplete(){result.complete(bytes.toByteArray());}
    }

    static final class Host {
        final McpFixture mcp;final URI endpoint;final String style;boolean metadataSend,previewSend;
        final Map<String,String> seen=new HashMap<>();final Map<String,Map<String,Object>> cache=new HashMap<>();
        volatile boolean valid=true;volatile boolean cancelled;int calls,executions;boolean complete=true;Map<String,Object> last=Map.of();
        Host(McpFixture mcp,URI endpoint,String style,boolean metadata,boolean preview){this.mcp=mcp;this.endpoint=endpoint;this.style=style;metadataSend=metadata;previewSend=preview;}
        void require(boolean condition,String reason){if(!condition)throw new IllegalArgumentException(reason);}
        static void check(boolean condition,String reason){if(!condition)throw new IllegalArgumentException(reason);}
        void current(){require(!cancelled,"CANCELLED");require(valid,"STALE_SCOPE");}
        void sendAllowed(String tool){current();require(metadataSend,"METADATA_SEND_DISABLED");if(tool.equals("preview_query")||tool.equals("get_job_status"))require(previewSend,"PREVIEW_SEND_DISABLED");}
        Map<String,Object> invoke(String id,String name,String raw){
            require(!cancelled,"CANCELLED");require(valid,"STALE_SCOPE");require(++calls<=8,"CALL_BUDGET");require(raw.getBytes(StandardCharsets.UTF_8).length<=2048,"ARGUMENT_BYTES");
            var args=Json.object(raw);require("run-demo".equals(args.get("runId"))&&"cfg-v1".equals(args.get("configRevision"))&&"demo-1".equals(args.get("metadataRevision")),"STALE_SCOPE");
            require(ToolGate.TOOLS.contains(name),"UNKNOWN_TOOL");sendAllowed(name);
            String key=name+":"+Json.text(args);if(seen.containsKey(id)){require(seen.get(id).equals(key),"CALL_ID_CONFLICT");return cache.get(id);}
            executions++;var result=new LinkedHashMap<>(mcp.call(name,args));result.put("requestId",id);result.put("dataClass",name.equals("preview_query")||name.equals("get_job_status")?"PREVIEW":"METADATA");seen.put(id,key);cache.put(id,result);last=result;
            if(Boolean.FALSE.equals(result.get("complete")))complete=false;
            return result;
        }
        Map<String,Object> run()throws Exception{
            require(metadataSend,"METADATA_SEND_DISABLED"); // initial context, before even first HTTP request
            require(endpoint.getHost().equals("127.0.0.1"),"LOOPBACK_ONLY");
            long deadline=System.nanoTime()+Duration.ofSeconds(10).toNanos();String previous=null;List<Object> messages=new ArrayList<>();
            messages.add(Map.of("role","user","content","Synthetic report-v1 DEMO net-sales-1 only"));
            var tools=new ArrayList<>();for(var tool:mcp.client.listTools().tools()){var function=Map.of("name",tool.name(),"description",tool.description(),"parameters",tool.inputSchema());tools.add(style.equals("responses")?Map.of("type","function","name",tool.name(),"description",tool.description(),"parameters",tool.inputSchema()):Map.of("type","function","function",function));}
            var http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).proxy(new java.net.ProxySelector(){public List<Proxy> select(URI u){return List.of(Proxy.NO_PROXY);}public void connectFailed(URI u,SocketAddress a,java.io.IOException e){}}).build();try{
                for(int turn=0;turn<4;turn++){
                    require(!cancelled,"CANCELLED");require(System.nanoTime()<deadline,"RUN_DEADLINE");
                    current();require(metadataSend,"METADATA_SEND_DISABLED");if("PREVIEW".equals(last.get("dataClass")))require(previewSend,"PREVIEW_SEND_DISABLED");Map<String,Object> body=new LinkedHashMap<>();body.put("model","synthetic-only");body.put("tools",tools);body.put(style.equals("responses")?"input":"messages",messages);if(previous!=null&&style.equals("responses"))body.put("previous_response_id",previous);
                    byte[] request=Json.text(body).getBytes(StandardCharsets.UTF_8);require(request.length<=16384,"MODEL_BYTES");
                    var pending=http.sendAsync(HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(2)).header("Authorization","Bearer A0_FAKE_SECRET_MARKER").POST(HttpRequest.BodyPublishers.ofByteArray(request)).build(),info->new BoundedBody());
                    HttpResponse<byte[]> response;try{response=pending.get(Math.min(2000,Math.max(1,TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime()))),TimeUnit.MILLISECONDS);}catch(Exception failure){pending.cancel(true);throw failure;}
                    byte[] bytes=response.body();require(response.statusCode()==200,"HTTP_FAILURE");require(response.headers().firstValue("Content-Type").orElse("").startsWith("application/json"),"STREAMING_NOT_SUPPORTED");require(bytes.length<=16384,"MODEL_BYTES");
                    String raw=new String(bytes,StandardCharsets.UTF_8);require(raw.codePointCount(0,raw.length())/4<=512,"ESTIMATED_TOKEN_BUDGET");var reply=Json.object(raw);previous=reply.get("id").toString();
                    Map<String,Object> call=null,assistant=null;int callCount=0;
                    if(style.equals("responses")){for(var item:Json.rows(reply.get("output")))if("function_call".equals(item.get("type"))){call=item;callCount++;}}
                    else{var message=Json.map(Json.rows(reply.get("choices")).getFirst().get("message"));assistant=new LinkedHashMap<>(message);assistant.put("role","assistant");if(message.get("tool_calls") instanceof List<?> items&&!items.isEmpty()){callCount=items.size();var c=Json.map(items.getFirst());call=new LinkedHashMap<>(Json.map(c.get("function")));call.put("call_id",c.get("id"));}}
                    require(callCount<=1,"MULTIPLE_CALLS_NOT_SUPPORTED");
                    if(call==null){current();if("PREVIEW".equals(last.get("dataClass")))require(previewSend,"PREVIEW_SEND_DISABLED");require(metadataSend,"METADATA_SEND_DISABLED");return Map.of("status","COMPLETED","complete",complete,"lastResult",last,"calls",calls);}
                    String id=call.get("call_id").toString(),name=call.get("name").toString();var result=invoke(id,name,call.get("arguments").toString());
                    require("SUCCESS".equals(result.get("status")),"TOOL_REJECTED");
                    if("NEEDS_CLARIFICATION".equals(Json.map(result.getOrDefault("data",Map.of())).get("state"))){sendAllowed(name);return Map.of("status","WAITING_USER","queries",0,"calls",calls,"lastResult",result);}
                    sendAllowed(name);
                    if(style.equals("responses")){messages=new ArrayList<>();messages.add(Map.of("type","function_call_output","call_id",id,"output",Json.text(result)));}else{messages.add(assistant);messages.add(Map.of("role","tool","tool_call_id",id,"content",Json.text(result)));}
                }
            }finally{http.shutdownNow();require(http.awaitTermination(Duration.ofSeconds(2)),"HTTP_NOT_SETTLED");}
            throw new IllegalArgumentException("TURN_BUDGET");
        }
        void cancel()throws Exception{cancelled=true;mcp.close();}
    }
}
