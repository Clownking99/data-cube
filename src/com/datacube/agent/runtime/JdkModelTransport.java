package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentConfigurationService.RunSnapshot;
import com.datacube.agent.config.AgentSettings.Authentication;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolException;
import com.datacube.agent.protocol.ProtocolData.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/** One run owns this client and bounded executor. No stream is handed to unowned readers. */
final class JdkModelTransport {
    interface Control { void check(); void received(int bytes); void events(List<Event> events);void transportAttempted();void responseObserved(); }
    private interface BodyDecoder<T> {
        void accept(byte[] bytes, int length);
        T finish();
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
        var decoder=ProtocolCodec.decoder(request.protocol(),request.stream(),request.limits());
        return exchange(snapshot,encoded,request.stream(),request.limits().responseBytes(),deadline,control,new BodyDecoder<Response>() {
            @Override public void accept(byte[] bytes,int length){control.events(decoder.accept(bytes,0,length));}
            @Override public Response finish(){return decoder.finish();}
        });
    }

    /** Exercises native text transport through a numeric IPv4 loopback endpoint. */
    OllamaTextProtocol.TextResponse requestOllamaText(URI base,String model,UserInput input,Limits limits,long deadline,Control control) {
        control.check();
        if(base==null || !"http".equalsIgnoreCase(base.getScheme()) || !"127.0.0.1".equals(base.getHost())
                || client.proxy().orElse(null)!=DIRECT)throw new RuntimeFailure(AUTHORIZATION);
        EncodedRequest encoded;
        try{encoded=OllamaTextProtocol.encode(base,model,input,limits);}
        catch(ProtocolException failure){throw new RuntimeFailure(failure.code()==ProtocolException.Code.LIMIT?REQUEST_LIMIT:PROTOCOL);}

        return exchange(null,encoded,false,limits.responseBytes(),deadline,control,new BodyDecoder<OllamaTextProtocol.TextResponse>() {
            private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
            @Override public void accept(byte[] chunk,int length){bytes.write(chunk,0,length);}
            @Override public OllamaTextProtocol.TextResponse finish(){return OllamaTextProtocol.decode(bytes.toByteArray(),limits);}
        });
    }

    private <T> T exchange(RunSnapshot snapshot,EncodedRequest encoded,boolean stream,int limit,long deadline,Control control,BodyDecoder<T> decoder) {
        control.check();checkAbort();char[] key=null;
        try {
            var builder=HttpRequest.newBuilder(encoded.endpoint()).timeout(Duration.ofNanos(Math.max(1,deadline-System.nanoTime())))
                    .header("Content-Type","application/json").header("Accept",stream?"text/event-stream":"application/json")
                    .header("Accept-Encoding","identity").POST(HttpRequest.BodyPublishers.ofByteArray(encoded.body()));
            if(snapshot!=null && snapshot.settings().model().authentication()==Authentication.BEARER) {
                key=snapshot.copyKey();
                try{
                    if(key.length==0 || key.length>8192)throw new RuntimeFailure(AUTHENTICATION);
                    for(char c:key)if(c<33 || c>126)throw new RuntimeFailure(AUTHENTICATION);
                    builder.header("Authorization","Bearer "+new String(key));
                }finally{Arrays.fill(key,'\0');key=null;}
            }
            control.check();var message=builder.build();
            control.transportAttempted();
            CompletableFuture<HttpResponse<T>> future=client.sendAsync(message,info->{
                callbacks.incrementAndGet();try{
                    control.responseObserved();control.check();var subscriber=new Body<>(decoder,control,limit);body=subscriber;
                    var stopped=abortReason;if(stopped!=null)subscriber.abort(stopped);
                    try{headers(info,stream,limit);}catch(RuntimeFailure safe){subscriber.abort(safe);}
                    return subscriber;
                }finally{callbacks.decrementAndGet();}
            });
            pending=future;control.check();checkAbort();long remaining=deadline-System.nanoTime();if(remaining<=0)throw new RuntimeFailure(TIMEOUT);
            return future.get(remaining,TimeUnit.NANOSECONDS).body();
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
        private final CompletableFuture<T> result=new CompletableFuture<>();private final BodyDecoder<T> decoder;
        private final Control control;private final int limit;private int bytes;private volatile Flow.Subscription subscription;
        Body(BodyDecoder<T> decoder,Control control,int limit){this.control=control;this.limit=limit;this.decoder=decoder;}
        @Override public CompletionStage<T> getBody(){return result;}
        @Override public void onSubscribe(Flow.Subscription value){subscription=value;if(result.isDone())value.cancel();else value.request(1);}
        @Override public void onNext(List<ByteBuffer> buffers){
            callbacks.incrementAndGet();try{
                if(result.isDone())return;control.check();byte[] chunk=new byte[8192];
                for(var buffer:buffers){int length=buffer.remaining();if(length>limit-bytes)throw new RuntimeFailure(RESPONSE_LIMIT);control.received(length);bytes+=length;
                    while(buffer.hasRemaining()){control.check();int n=Math.min(chunk.length,buffer.remaining());buffer.get(chunk,0,n);decoder.accept(chunk,n);}}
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
