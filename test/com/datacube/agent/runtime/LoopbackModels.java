package com.datacube.agent.runtime;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Two independent HTTP implementations. Only random numeric loopback ports are accepted. */
final class LoopbackModels {
    record Request(String method,String path,Map<String,String> headers,byte[] body) {
        @Override public String toString(){return "SyntheticRequest[redacted]";}
    }
    record Reply(int status,String type,byte[] body,Map<String,String> extra,int chunk,Runnable afterHeaders,Runnable afterFirstChunk,boolean chunked) {
        Reply(int status,String type,byte[] body,Map<String,String> extra,int chunk,Runnable afterHeaders,Runnable afterFirstChunk){this(status,type,body,extra,chunk,afterHeaders,afterFirstChunk,false);}
        Reply(int status,String type,byte[] body,Map<String,String> extra,int chunk){this(status,type,body,extra,chunk,()->{},()->{});}
        static Reply json(String body){return new Reply(200,"application/json",RuntimeFixtures.bytes(body),Map.of(),8192);}
        static Reply sse(String body){return new Reply(200,"text/event-stream; charset=utf-8",RuntimeFixtures.bytes(body),Map.of(),3);}
        @Override public String toString(){return "SyntheticReply[redacted]";}
    }
    @FunctionalInterface interface Handler { Reply answer(Request request,int ordinal) throws Exception; }
    interface Model extends AutoCloseable { URI base();List<Request> requests();boolean settled();@Override void close() throws Exception; }
    static Model open(boolean raw,Handler handler)throws Exception{return raw?new Raw(handler):new Jdk(handler);}
    static final class Raw implements Model {
        private final ServerSocket server=new ServerSocket();private final List<Request> requests=new CopyOnWriteArrayList<>();
        private final Set<Socket> sockets=ConcurrentHashMap.newKeySet();private final Thread thread;private volatile boolean closed;
        Raw(Handler handler)throws Exception{
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0));
            thread=new Thread(()->{while(!closed)try(var socket=server.accept()){
                sockets.add(socket);if(closed)break;socket.setSoTimeout(5000);var input=socket.getInputStream();String start=line(input);var headers=new HashMap<String,String>();
                for(String s;(s=line(input))!=null&&!s.isEmpty();){int split=s.indexOf(':');if(split<1)throw new IOException("SYNTHETIC_HTTP_HEADER");headers.put(s.substring(0,split).toLowerCase(Locale.ROOT),s.substring(split+1).trim());}
                int length=Integer.parseInt(headers.getOrDefault("content-length","0"));if(length<0||length>1048576)throw new IOException("SYNTHETIC_HTTP_LENGTH");byte[] body=input.readNBytes(length);if(body.length!=length)throw new EOFException();
                String[] requestLine=start.split(" ");var request=new Request(requestLine[0],requestLine[1],Map.copyOf(headers),body);requests.add(request);var reply=handler.answer(request,requests.size());var output=socket.getOutputStream();writeHeaders(output,reply);writeBody(output,reply);sockets.remove(socket);
            }catch(Exception ignored){if(closed)break;}},"synthetic-raw-model");thread.start();
        }
        static String line(InputStream input)throws IOException{var out=new ByteArrayOutputStream();int previous=-1;while(true){int b=input.read();if(b<0)throw new EOFException();if(previous==13&&b==10)break;if(out.size()>=16384)throw new IOException("SYNTHETIC_HEADER_LIMIT");out.write(b);previous=b;}byte[] b=out.toByteArray();return new String(b,0,b.length-1,StandardCharsets.US_ASCII);}
        static void writeHeaders(OutputStream output,Reply reply)throws IOException{
            if(reply.chunked())throw new IOException("SYNTHETIC_RAW_FIXED_LENGTH_ONLY");
            StringBuilder text=new StringBuilder("HTTP/1.1 "+reply.status()+" Synthetic\r\nContent-Type: "+reply.type()+"\r\nContent-Length: "+reply.body().length+"\r\nConnection: close\r\n");reply.extra().forEach((k,v)->text.append(k).append(": ").append(v).append("\r\n"));text.append("\r\n");output.write(text.toString().getBytes(StandardCharsets.US_ASCII));output.flush();}
        static void writeBody(OutputStream output,Reply reply)throws IOException{reply.afterHeaders().run();for(int i=0;i<reply.body().length;i+=reply.chunk()){output.write(reply.body(),i,Math.min(reply.chunk(),reply.body().length-i));output.flush();if(i==0)reply.afterFirstChunk().run();}}
        public URI base(){return URI.create("http://127.0.0.1:"+server.getLocalPort()+"/custom/");}
        public List<Request> requests(){return List.copyOf(requests);}
        public boolean settled(){return !thread.isAlive()&&sockets.stream().allMatch(Socket::isClosed);}
        public void close()throws Exception{closed=true;server.close();for(var socket:sockets)socket.close();thread.interrupt();thread.join(2000);assertTrue(settled(),"Raw simulator must exit");}
    }
    static final class Jdk implements Model {
        private final HttpServer server;private final ExecutorService executor;private final List<Request> requests=new CopyOnWriteArrayList<>();private final AtomicInteger active=new AtomicInteger();
        Jdk(Handler handler)throws Exception{
            server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),8);executor=Executors.newSingleThreadExecutor();server.setExecutor(executor);
            server.createContext("/",exchange->{active.incrementAndGet();try(exchange){
                var headers=new HashMap<String,String>();exchange.getRequestHeaders().forEach((k,v)->headers.put(k.toLowerCase(Locale.ROOT),String.join(",",v)));byte[] body=exchange.getRequestBody().readNBytes(1048577);if(body.length>1048576)throw new IOException("SYNTHETIC_LENGTH");
                var request=new Request(exchange.getRequestMethod(),exchange.getRequestURI().toString(),Map.copyOf(headers),body);requests.add(request);var reply=handler.answer(request,requests.size());exchange.getResponseHeaders().set("Content-Type",reply.type());reply.extra().forEach((k,v)->exchange.getResponseHeaders().set(k,v));exchange.sendResponseHeaders(reply.status(),reply.chunked()?0:reply.body().length);Raw.writeBody(exchange.getResponseBody(),reply);
            }catch(Exception ignored){}finally{active.decrementAndGet();}});server.start();
        }
        public URI base(){return URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/custom/");}
        public List<Request> requests(){return List.copyOf(requests);}
        public boolean settled(){return executor.isTerminated()&&active.get()==0;}
        public void close()throws Exception{server.stop(0);executor.shutdownNow();assertTrue(executor.awaitTermination(2,TimeUnit.SECONDS));assertTrue(settled(),"JDK simulator must exit");}
    }
}
