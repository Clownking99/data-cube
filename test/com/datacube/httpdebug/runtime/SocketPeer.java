package com.datacube.httpdebug.runtime;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.SSLContext;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** One synthetic RFC 6455 peer, bound to an ephemeral loopback port. No external traffic. */
public final class SocketPeer implements AutoCloseable {
    @FunctionalInterface public interface Script { void run(SocketPeer server) throws Exception; }
    public record Frame(int opcode,byte[] bytes) {}
    public final Map<String,String> headers=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    public final CountDownLatch requested=new CountDownLatch(1);
    public volatile String request;
    private final ServerSocket server;
    private volatile Socket accepted;
    private final CompletableFuture<Void> result=new CompletableFuture<>();
    private final Thread worker;

    public SocketPeer(Script script) throws Exception { this(null,script); }
    public SocketPeer(SSLContext context,Script script) throws Exception {
        server=context==null?new ServerSocket():context.getServerSocketFactory().createServerSocket();
        server.bind(new InetSocketAddress("127.0.0.1",0));
        worker=Thread.ofVirtual().start(() -> {
            try (var socket=server.accept()) {
                accepted=socket;
                socket.setSoTimeout(12000);
                var input=socket.getInputStream();
                request=line(input);
                for (String one;!(one=line(input)).isEmpty();) {
                    int colon=one.indexOf(':');
                    headers.put(one.substring(0,colon),one.substring(colon+1).strip());
                }
                requested.countDown();
                script.run(this);
                result.complete(null);
            } catch (Throwable error) { result.completeExceptionally(error); }
        });
    }

    public String url() { return "ws://127.0.0.1:"+port()+"/socket"; }
    public int port() { return server.getLocalPort(); }
    private static String line(InputStream input) throws IOException {
        StringBuilder line=new StringBuilder();
        while (line.length()<14000) {
            int next=input.read();
            if (next<0) throw new EOFException();
            if (next=='\n') return line.toString().strip();
            line.append((char)next);
        }
        throw new IOException("long line");
    }

    public void upgrade(String protocol) throws Exception {
        String seed=headers.get("Sec-WebSocket-Key")+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
        String accept=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(seed.getBytes(US_ASCII)));
        response("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                +"Sec-WebSocket-Accept: "+accept+"\r\n"+(protocol.isEmpty()?"":"Sec-WebSocket-Protocol: "+protocol+"\r\n")+"\r\n");
    }

    public void response(String raw) throws IOException {
        var out=accepted.getOutputStream();
        out.write(raw.getBytes(US_ASCII));
        out.flush();
    }

    public void frame(int opcode,boolean last,byte[] bytes) throws IOException {
        var out=new DataOutputStream(accepted.getOutputStream());
        out.writeByte(opcode|(last?128:0));
        if (bytes.length<126) out.writeByte(bytes.length);
        else if (bytes.length<=65535) { out.writeByte(126); out.writeShort(bytes.length); }
        else { out.writeByte(127); out.writeLong(bytes.length); }
        out.write(bytes);
        out.flush();
    }
    public void closeFrame() throws IOException { frame(8,true,ByteBuffer.allocate(2).putShort((short)1000).array()); }

    public Frame read() throws IOException {
        var input=new DataInputStream(accepted.getInputStream());
        int op=input.readUnsignedByte()&15, start=input.readUnsignedByte();
        if ((start&128)==0) throw new IOException("unmasked client frame");
        long count=start&127;
        if (count==126) count=input.readUnsignedShort();
        else if (count==127) count=input.readLong();
        if (count<0 || count>LiveFeed.MAX_MESSAGE) throw new IOException("message too long");
        byte[] mask=new byte[4],payload=new byte[(int)count];
        input.readFully(mask);
        input.readFully(payload);
        for (int i=0;i<count;i++) payload[i]^=mask[i%4];
        return new Frame(op,payload);
    }

    public void done() throws Exception { result.get(6,TimeUnit.SECONDS); }
    @Override public void close() throws Exception {
        server.close();
        if (accepted!=null) accepted.close();
        worker.interrupt();
        worker.join(2000);
    }
}
