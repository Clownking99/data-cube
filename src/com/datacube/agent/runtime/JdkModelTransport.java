package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService.RunSnapshot;
import com.datacube.agent.config.AgentSettings;
import com.datacube.agent.config.AgentSettings.Authentication;
import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolException;
import com.datacube.agent.protocol.ProtocolData.*;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/** One run owns this client and bounded executor. No stream is handed to unowned readers. */
final class JdkModelTransport {
    interface Control {
        void check(); void received(int bytes); void events(List<Event> events);void transportAttempted();void responseObserved();
        default <T> T submit(Supplier<T> send){return send.get();}
        default void transportSubmitted() {}
    }
    private static final String CLAUDE_VERSION="2026-10-21";
    private enum CredentialHeader {
        BEARER("Authorization","Bearer "), CLAUDE("Authorization","Bearer "), GEMINI("x-goog-api-key","");

        final String headerName;
        final String prefix;
        CredentialHeader(String headerName,String prefix){this.headerName=headerName;this.prefix=prefix;}
    }
    private static final ProxySelector DIRECT=new ProxySelector() {
        @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
        @Override public void connectFailed(URI uri,SocketAddress address,IOException failure) { }
    };
    private final ThreadPoolExecutor executor;
    private final HttpClient client;
    private final AtomicInteger callbacks=new AtomicInteger();
    private volatile CompletableFuture<?> pending;
    private volatile Body<?> body;
    private volatile RuntimeFailure abortReason;
    JdkModelTransport(int timeoutMs,UUID runId) { this(timeoutMs,runId,DIRECT); }
    JdkModelTransport(int timeoutMs,UUID runId,ProxySelector proxy) {
        executor=new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(64),r->{var t=new Thread(r,"agent-http-"+runId);t.setDaemon(true);return t;},new ThreadPoolExecutor.AbortPolicy());
        try {
            client=HttpClient.newBuilder().executor(executor).proxy(proxy==null?DIRECT:proxy).followRedirects(HttpClient.Redirect.NEVER)
                    .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofMillis(timeoutMs)).build();
            if(client.authenticator().isPresent() || client.cookieHandler().isPresent())throw new RuntimeFailure(AUTHORIZATION);
        }catch(RuntimeException failure){executor.shutdownNow();throw new RuntimeFailure(NETWORK);}
    }
    Response request(RunSnapshot snapshot,Request request,EncodedRequest encoded,long deadline,Control control) {
        if(snapshot==null)throw new RuntimeFailure(AUTHORIZATION);
        var settings=snapshot.settings().model();
        if(settings.protocol()!=request.protocol())throw new RuntimeFailure(AUTHORIZATION);
        if(request.protocol()==Protocol.GEMINI_TEXT) {
            validateGemini(snapshot,request,encoded);
            return exchange(encoded.endpoint(),encoded::body,false,request.limits().responseBytes(),deadline,control,
                    snapshot::copyKey,CredentialHeader.GEMINI,snapshot,ProtocolCodec.decoder(Protocol.GEMINI_TEXT,false,request.limits()));
        }
        if(request.protocol()==Protocol.OLLAMA_TEXT && (settings.authentication()!=Authentication.NONE || !directOllama(encoded.endpoint())
                || !ProtocolCodec.endpoint(settings.baseUri(),settings.protocol()).equals(encoded.endpoint())))throw new RuntimeFailure(AUTHORIZATION);
        boolean claude=request.protocol()==Protocol.CLAUDE_MESSAGES_TEXT;
        if(claude)validateClaude(snapshot,request,encoded);
        Supplier<char[]> keySource=settings.authentication()==Authentication.BEARER?snapshot::copyKey:null;
        return exchange(encoded.endpoint(),encoded::body,request.stream(),request.limits().responseBytes(),deadline,control,keySource,
                claude?CredentialHeader.CLAUDE:CredentialHeader.BEARER,claude?snapshot:null,
                ProtocolCodec.decoder(request.protocol(),request.stream(),request.limits()));
    }

    private void validateGemini(RunSnapshot snapshot,Request request,EncodedRequest encoded) {
        var settings=snapshot.settings().model();
        if(encoded==null || settings.authentication()!=Authentication.GEMINI_API_KEY || client.proxy().orElse(null)!=DIRECT
                || !AgentSettings.isNumericLoopbackRoot(settings.baseUri()) || !settings.baseUri().equals(request.baseUri())
                || !settings.modelName().equals(request.model())
                || !AgentRuntime.requestLimits(snapshot.settings().profile().budget()).equals(request.limits()))
            throw new RuntimeFailure(AUTHORIZATION);
        if(!snapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);
        EncodedRequest expected;
        try{expected=ProtocolCodec.encodeGemini(request);}
        catch(ProtocolException invalid){throw new RuntimeFailure(invalid.code()==ProtocolException.Code.LIMIT?REQUEST_LIMIT:AUTHORIZATION);}
        if(!expected.endpoint().equals(encoded.endpoint())||!Arrays.equals(expected.body(),encoded.body()))
            throw new RuntimeFailure(AUTHORIZATION);
    }

    private void validateClaude(RunSnapshot snapshot,Request request,EncodedRequest encoded) {
        var settings=snapshot.settings().model();
        if(encoded==null || settings.authentication()!=Authentication.BEARER || client.proxy().orElse(null)!=DIRECT
                || !AgentSettings.isClaudeLoopbackOrigin(settings.baseUri()) || !settings.baseUri().equals(request.baseUri())
                || !settings.modelName().equals(request.model())) throw new RuntimeFailure(AUTHORIZATION);
        if(!snapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);
        EncodedRequest expected;
        try{expected=ProtocolCodec.encodeClaude(request,settings.maxOutputTokens());}
        catch(ProtocolException invalid){throw new RuntimeFailure(invalid.code()==ProtocolException.Code.LIMIT?REQUEST_LIMIT:AUTHORIZATION);}
        if(!expected.endpoint().equals(encoded.endpoint())||!Arrays.equals(expected.body(),encoded.body()))
            throw new RuntimeFailure(AUTHORIZATION);
    }

    /** Synthetic native Claude exchange with no access to a saved credential or remote destination. */
    ClaudeMessagesTextProtocol.TextResponse requestClaudeLoopback(int port,String model,int maxTokens,UserInput input,
                                                                 char[] credential,Limits limits,long deadline,Control control) {
        control.check();checkAbort();
        if(port<1||port>65535||client.proxy().orElse(null)!=DIRECT)throw new RuntimeFailure(AUTHORIZATION);
        if(credential==null||credential.length==0||credential.length>8192)throw new RuntimeFailure(AUTHENTICATION);
        byte[] payload;
        try{payload=ClaudeMessagesTextProtocol.encode(model,maxTokens,input,limits);}
        catch(ProtocolException invalid){throw new RuntimeFailure(invalid.code()==ProtocolException.Code.LIMIT?REQUEST_LIMIT:ARGUMENTS);}
        URI endpoint=URI.create("http://127.0.0.1:"+port+"/v1/messages");
        var response=exchange(endpoint,()->payload,false,limits.responseBytes(),deadline,control,credential::clone,
                CredentialHeader.CLAUDE,null,ProtocolCodec.decoder(Protocol.CLAUDE_MESSAGES_TEXT,false,limits));
        return new ClaudeMessagesTextProtocol.TextResponse(response.modelText(),response.outcome());
    }

    /** Synthetic Gemini exchange with no access to saved configuration or a remote destination. */
    GeminiTextProtocol.TextResponse requestGeminiLoopback(int port,String model,UserInput input,char[] credential,
                                                          Limits limits,long deadline,Control control) {
        if(control==null)throw new RuntimeFailure(ARGUMENTS);
        control.check();checkAbort();
        if(port<1||port>65535||client.proxy().orElse(null)!=DIRECT)throw new RuntimeFailure(AUTHORIZATION);
        if(!AgentSettings.isGeminiModelPathSegment(model))throw new RuntimeFailure(ARGUMENTS);
        if(credential==null||credential.length==0||credential.length>8192)throw new RuntimeFailure(AUTHENTICATION);
        EncodedRequest encoded;
        try{
            var root=URI.create("http://127.0.0.1:"+port+"/");
            var request=new Request(Protocol.GEMINI_TEXT,root,model,input,List.of(),List.of(),
                    History.empty(Protocol.GEMINI_TEXT),false,limits);
            encoded=ProtocolCodec.encodeGemini(request);
        }
        catch(ProtocolException invalid){throw new RuntimeFailure(invalid.code()==ProtocolException.Code.LIMIT?REQUEST_LIMIT:ARGUMENTS);}
        return exchange(encoded.endpoint(),encoded::body,false,limits.responseBytes(),deadline,control,credential::clone,
                CredentialHeader.GEMINI,null,ProtocolCodec.geminiTextDecoder(limits));
    }

    private <T> T exchange(URI endpoint,Supplier<byte[]> payload,boolean stream,int limit,long deadline,Control control,
                           Supplier<char[]> keySource,CredentialHeader credentialHeader,RunSnapshot boundSnapshot,
                           ProtocolCodec.BodyDecoder<T> decoder) {
        control.check();checkAbort();char[] key=null;
        try {
            var builder=HttpRequest.newBuilder(endpoint).timeout(Duration.ofNanos(remaining(deadline)))
                    .header("Content-Type","application/json").header("Accept",stream?"text/event-stream":"application/json")
                    .header("Accept-Encoding","identity").POST(HttpRequest.BodyPublishers.ofByteArray(payload.get()));
            if(credentialHeader==CredentialHeader.CLAUDE)builder.header("anthropic-version",CLAUDE_VERSION);
            if(keySource!=null) {
                key=keySource.get();
                try{
                    if(key.length==0 || key.length>8192)throw new RuntimeFailure(AUTHENTICATION);
                    for(char c:key)if(c<33 || c>126)throw new RuntimeFailure(AUTHENTICATION);
                    builder.header(credentialHeader.headerName,credentialHeader.prefix+new String(key));
                }finally{Arrays.fill(key,'\0');key=null;}
            }
            var message=builder.build();control.check();
            CompletableFuture<HttpResponse<T>> future=control.submit(()->{
                checkAbort();remaining(deadline);
                if(boundSnapshot!=null&&!boundSnapshot.isCurrent())throw new RuntimeFailure(CONFIG_CHANGED);
                control.transportAttempted();
                return client.sendAsync(message,info->{
                    callbacks.incrementAndGet();try{
                        control.responseObserved();control.check();var subscriber=new Body<>(decoder,control,limit);body=subscriber;
                        var stopped=abortReason;if(stopped!=null)subscriber.abort(stopped);
                        try{headers(info,stream,limit);}catch(RuntimeFailure safe){subscriber.abort(safe);}
                        return subscriber;
                    }finally{callbacks.decrementAndGet();}
                });
            });
            pending=future;
            // Draft publication may take the conversation monitor, so run it after the submission fence.
            control.transportSubmitted();control.check();checkAbort();
            return future.get(remaining(deadline),TimeUnit.NANOSECONDS).body();
        }catch(RuntimeFailure safe){abort(safe);throw safe;}
        catch(TimeoutException failure){abort(new RuntimeFailure(TIMEOUT));throw new RuntimeFailure(TIMEOUT);}
        catch(InterruptedException failure){Thread.currentThread().interrupt();abort(new RuntimeFailure(CANCELLED));throw new RuntimeFailure(CANCELLED);}
        catch(CancellationException failure){checkAbort();throw new RuntimeFailure(CANCELLED);}
        catch(ExecutionException failure){Throwable cause=failure.getCause();while(cause instanceof CompletionException && cause.getCause()!=null)cause=cause.getCause();
            if(cause instanceof RuntimeFailure safe)throw safe;if(cause instanceof HttpTimeoutException)throw new RuntimeFailure(TIMEOUT);checkAbort();throw new RuntimeFailure(NETWORK);}
        catch(com.datacube.agent.config.AgentConfigurationException failure){throw new RuntimeFailure(switch(failure.code()){case CLOSED,STALE_RUN->CONFIG_CHANGED;default->AUTHENTICATION;});}
        catch(RuntimeException failure){throw new RuntimeFailure(NETWORK);}
        finally{if(key!=null)Arrays.fill(key,'\0');pending=null;body=null;}
    }

    private boolean directOllama(URI uri) { return AgentSettings.isOllamaLoopback(uri) && client.proxy().orElse(null)==DIRECT; }
    private static long remaining(long deadline) {
        long nanos=deadline-System.nanoTime();
        if(nanos<=0)throw new RuntimeFailure(TIMEOUT);
        return nanos;
    }
    private static void headers(HttpResponse.ResponseInfo info,boolean stream,int limit) {
        int status=info.statusCode();if(status<200 || status>=300)throw new RuntimeFailure(status==401||status==403?AUTHENTICATION:status==429?RATE_LIMIT:status>=500?SERVER:status>=300&&status<400?REDIRECT:HTTP_STATUS);
        var headers=info.headers();var encodings=headers.allValues("Content-Encoding");
        if(encodings.size()>1 || !encodings.isEmpty()&&!encodings.getFirst().trim().equalsIgnoreCase("identity"))throw new RuntimeFailure(CONTENT_ENCODING);
        var types=headers.allValues("Content-Type");if(types.size()!=1)throw new RuntimeFailure(CONTENT_TYPE);
        String[] parts=types.getFirst().toLowerCase(Locale.ROOT).split(";");if(!parts[0].trim().equals(stream?"text/event-stream":"application/json"))throw new RuntimeFailure(CONTENT_TYPE);
        for(int i=1;i<parts.length;i++)if(!parts[i].trim().matches("charset\\s*=\\s*\"?utf-8\"?"))throw new RuntimeFailure(CONTENT_TYPE);
        var lengths=headers.allValues("Content-Length");if(lengths.size()>1)throw new RuntimeFailure(RESPONSE_LIMIT);
        if(!lengths.isEmpty())try{long n=Long.parseLong(lengths.getFirst());if(n<0 || n>limit)throw new RuntimeFailure(RESPONSE_LIMIT);}catch(NumberFormatException invalid){throw new RuntimeFailure(RESPONSE_LIMIT);}
    }
    private final class Body<T> implements HttpResponse.BodySubscriber<T> {
        private final CompletableFuture<T> result=new CompletableFuture<>();private final ProtocolCodec.BodyDecoder<T> decoder;
        private final Control control;private final int limit;private int bytes;private volatile Flow.Subscription subscription;
        Body(ProtocolCodec.BodyDecoder<T> decoder,Control control,int limit){this.control=control;this.limit=limit;this.decoder=decoder;}
        @Override public CompletionStage<T> getBody(){return result;}
        @Override public void onSubscribe(Flow.Subscription value){subscription=value;if(result.isDone())value.cancel();else value.request(1);}
        @Override public void onNext(List<ByteBuffer> buffers){
            callbacks.incrementAndGet();try{
                if(result.isDone())return;control.check();byte[] chunk=new byte[8192];
                for(var buffer:buffers){int length=buffer.remaining();if(length>limit-bytes)throw new RuntimeFailure(RESPONSE_LIMIT);control.received(length);bytes+=length;
                    while(buffer.hasRemaining()){control.check();int n=Math.min(chunk.length,buffer.remaining());buffer.get(chunk,0,n);
                        var events=decoder.accept(chunk,0,n);if(!events.isEmpty())control.events(events);}}
                var value=subscription;if(value!=null&&!result.isDone())value.request(1);
            }catch(RuntimeFailure safe){abort(safe);}catch(ProtocolException invalid){abort(new RuntimeFailure(invalid.code()==ProtocolException.Code.LIMIT?RESPONSE_LIMIT:PROTOCOL));}
            catch(RuntimeException failure){abort(new RuntimeFailure(NETWORK));}finally{callbacks.decrementAndGet();}
        }
        @Override public void onError(Throwable ignored){result.completeExceptionally(new RuntimeFailure(NETWORK));}
        @Override public void onComplete(){callbacks.incrementAndGet();try{if(result.isDone())return;control.check();result.complete(decoder.finish());}
            catch(RuntimeFailure safe){result.completeExceptionally(safe);}catch(RuntimeException invalid){result.completeExceptionally(new RuntimeFailure(PROTOCOL));}finally{callbacks.decrementAndGet();}}
        void abort(RuntimeFailure failure){result.completeExceptionally(failure);var value=subscription;if(value!=null)value.cancel();}
    }
    private void checkAbort(){var stopped=abortReason;if(stopped!=null)throw stopped;}
    void abort(RuntimeFailure failure){abortReason=failure;var value=body;if(value!=null)value.abort(failure);var future=pending;if(future!=null)future.cancel(true);}
    void shutdown(){abort(new RuntimeFailure(CANCELLED));client.shutdownNow();executor.shutdown();}
    void settle(long deadline){
        shutdown();boolean interrupted=false;
        try{long left=deadline-System.nanoTime();if(left>0)client.awaitTermination(Duration.ofNanos(left));}
        catch(InterruptedException failure){interrupted=true;}
        finally{executor.shutdownNow();try{long left=deadline-System.nanoTime();if(left>0)executor.awaitTermination(left,TimeUnit.NANOSECONDS);}catch(InterruptedException failure){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
    }
    boolean clientTerminated(){return client.isTerminated()&&callbacks.get()==0;}
    boolean executorTerminated(){return executor.isTerminated();}
    @Override public String toString(){return "AgentTransport[owned]";}
}
