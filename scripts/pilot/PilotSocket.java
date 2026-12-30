package datacube.pilot;

import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Consumer;
import javax.net.ssl.SSLContext;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only in the optional pilot. One loopback TLS client, fixed messages, no echo, storage or service access. */
final class PilotSocket implements AutoCloseable {
    private final ServerSocket server;
    private final Consumer<String> observe;
    private final Thread listener;
    private volatile Socket active;

    PilotSocket(SSLContext context,Consumer<String> observe) throws IOException {
        this.observe=observe;
        server=context.getServerSocketFactory().createServerSocket(0,2,InetAddress.getByName("127.0.0.1"));
        listener=Thread.ofVirtual().name("pilot-wss").start(this::accept);
    }

    int port() { return server.getLocalPort(); }
    boolean closed() { return server.isClosed() && !listener.isAlive(); }

    private void accept() {
        while (!server.isClosed()) {
            try (Socket socket=server.accept()) {
                active=socket;
                if (server.isClosed() || !socket.getInetAddress().isLoopbackAddress()) return;
                socket.setSoTimeout(6000);
                var in=new DataInputStream(new BufferedInputStream(socket.getInputStream()));
                var out=new DataOutputStream(socket.getOutputStream());
                if (!upgrade(in,out)) continue;
                observe.accept("ws-open");
                frame(out,1,"{\"event\":\"ready\",\"channel\":\"orders\"}".getBytes(UTF_8));
                socket.setSoTimeout(90000);
                for (int i=0;i<32;i++) if (!message(in,out)) break;
            } catch (Exception ignored) {
                // An incomplete exercise is not retried. Never print bytes supplied by a client.
            } finally { active=null; }
        }
    }

    private static String line(InputStream in) throws IOException {
        var out=new StringBuilder();
        while (out.length()<1024) {
            int b=in.read();
            if (b=='\r' && in.read()=='\n') return out.toString();
            if (b<32 || b>=127) break;
            out.append((char)b);
        }
        throw new IOException();
    }

    private boolean upgrade(InputStream input,OutputStream out) throws Exception {
        if (!line(input).equals("GET /lab/orders HTTP/1.1")) return false;
        var headers=new TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER);
        for (String s;!(s=line(input)).isEmpty();) {
            int colon=s.indexOf(':');
            if (headers.size()>=20 || colon<1 || headers.put(s.substring(0,colon),s.substring(colon+1).strip())!=null) return false;
        }
        String key=headers.getOrDefault("Sec-WebSocket-Key","");
        String protocol=headers.getOrDefault("Sec-WebSocket-Protocol","");
        if (!("127.0.0.1:"+port()).equals(headers.get("Host")) || !"websocket".equalsIgnoreCase(headers.get("Upgrade"))
                || !"upgrade".equalsIgnoreCase(headers.get("Connection")) || !"13".equals(headers.get("Sec-WebSocket-Version"))
                || !key.matches("[A-Za-z0-9+/]{22}==") || !(protocol.isEmpty() || protocol.equals("orders.v1"))
                || headers.containsKey("Origin") || headers.containsKey("Authorization") || headers.containsKey("Cookie")) return false;
        // RFC 6455 section 4.2.2 handshake field. TLS provides server authentication.
        byte[] seed=(key+"258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(US_ASCII);
        String accept=Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(seed));
        out.write(("HTTP/1.1 101 Switching Protocols\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n"
                +"Sec-WebSocket-Accept: "+accept+"\r\n"+(protocol.isEmpty()?"":"Sec-WebSocket-Protocol: orders.v1\r\n")+"\r\n")
                .getBytes(US_ASCII));
        out.flush();
        return true;
    }

    private static void frame(DataOutputStream output,int opcode,byte[] bytes) throws IOException {
        if (bytes.length>125) throw new IOException();
        output.writeByte(128|opcode);
        output.writeByte(bytes.length);
        output.write(bytes);
        output.flush();
    }

    private boolean message(DataInputStream in,DataOutputStream out) throws IOException {
        int first=in.readUnsignedByte(),size=in.readUnsignedByte();
        if ((first&240)!=128 || size<128 || size>253) return false;
        byte[] mask=new byte[4],data=new byte[size&127];
        in.readFully(mask);
        in.readFully(data);
        for (int i=0;i<data.length;i++) data[i]^=mask[i%4];
        switch (first&15) {
            case 8 -> {
                observe.accept("ws-close");
                frame(out,8,new byte[]{3,-24});
                return false;
            }
            case 9 -> {
                observe.accept("ws-ping");
                frame(out,10,data);
            }
            case 1 -> {
                if (Arrays.equals(data,"{\"action\":\"watch\",\"id\":\"FLOW-42\"}".getBytes(UTF_8))) {
                    observe.accept("ws-watch");
                    frame(out,1,"{\"event\":\"order.updated\",\"id\":\"FLOW-42\",\"qty\":7,\"state\":\"已备货\"}".getBytes(UTF_8));
                } else frame(out,1,"{\"event\":\"unexpected\"}".getBytes(UTF_8));
            }
            case 2 -> {
                if (!Arrays.equals(data,new byte[]{0,1,-1})) return false;
                observe.accept("ws-binary");
                frame(out,2,new byte[]{72,105,0,-1});
            }
            default -> { return false; }
        }
        return true;
    }

    @Override public void close() {
        try { server.close(); } catch (IOException ignored) {}
        var socket=active;
        try { if (socket!=null) socket.close(); } catch (IOException ignored) {}
        listener.interrupt();
        try { listener.join(3000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
}
