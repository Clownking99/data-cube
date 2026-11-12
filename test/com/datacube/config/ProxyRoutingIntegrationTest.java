package com.datacube.config;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 {@link HttpClient} + {@link AppProxySelector} 的出站路由集成验证：
 * 本地合成正向代理 + loopback 目标，绝不访问真实海外 API。
 *
 * <p>证明生产传输链（模型/更新）所依赖的同一契约：MANUAL 非 loopback 经代理、
 * loopback 恒直连、跳过列表直连、DIRECT 不经代理、SYSTEM 委托系统选择器且跳过优先。
 */
class ProxyRoutingIntegrationTest {

    @Test void manualRoutesNonLoopbackThroughProxy() throws Exception {
        try (var f = new Fixture()) {
            var selector = new AppProxySelector(() -> ProxySettings.manual("127.0.0.1", f.proxy.port(), List.of()));
            assertEquals("via-proxy", get(client(selector), "http://target.invalid/x"));
            assertEquals(1, f.proxy.connections.get(), "non-loopback must reach the proxy");
            assertEquals("GET http://target.invalid/x HTTP/1.1", f.proxy.requestLines.getFirst(),
                    "forward proxy must receive absolute-form request");
            assertEquals(0, f.targetHits.get(), "target must not be contacted directly");
        }
    }

    @Test void loopbackAlwaysDirectEvenUnderManual() throws Exception {
        try (var f = new Fixture()) {
            var selector = new AppProxySelector(() -> ProxySettings.manual("127.0.0.1", f.proxy.port(), List.of()));
            assertEquals("direct-target", get(client(selector), "http://127.0.0.1:" + f.targetPort() + "/"));
            assertEquals(1, f.targetHits.get(), "loopback must be contacted directly");
            assertEquals(0, f.proxy.connections.get(), "loopback must never use the proxy");
        }
    }

    @Test void bypassListSendsListedHostDirect() throws Exception {
        try (var f = new Fixture()) {
            var selector = new AppProxySelector(() -> ProxySettings.manual("127.0.0.1", f.proxy.port(), List.of("*.invalid")));
            var failure = assertThrows(IOException.class, () -> get(client(selector), "http://target.invalid/x"));
            assertInstanceOf(IOException.class, failure, "bypassed host must fail direct, never via the proxy");
            assertEquals(0, f.proxy.connections.get(), "bypassed host must never reach the proxy");
        }
    }

    @Test void directModeNeverUsesProxy() throws Exception {
        try (var f = new Fixture()) {
            var selector = new AppProxySelector(ProxySettings::direct);
            assertEquals("direct-target", get(client(selector), "http://127.0.0.1:" + f.targetPort() + "/"));
            assertEquals(1, f.targetHits.get());
            assertEquals(0, f.proxy.connections.get(), "DIRECT must never use the proxy");
        }
    }

    @Test void systemModeDelegatesToSystemSelector() throws Exception {
        try (var f = new Fixture()) {
            var consulted = new AtomicInteger();
            ProxySelector fakeSystem = new ProxySelector() {
                @Override public List<Proxy> select(URI uri) {
                    consulted.incrementAndGet();
                    return List.of(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", f.proxy.port())));
                }
                @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
            };
            var selector = new AppProxySelector(() -> ProxySettings.system(List.of()), fakeSystem);
            assertEquals("via-proxy", get(client(selector), "http://target.invalid/x"));
            assertEquals(1, consulted.get(), "SYSTEM must delegate to the system selector");
            assertEquals(1, f.proxy.connections.get());
        }
    }

    @Test void bypassTakesPrecedenceOverSystemDelegation() throws Exception {
        try (var f = new Fixture()) {
            var consulted = new AtomicInteger();
            ProxySelector fakeSystem = new ProxySelector() {
                @Override public List<Proxy> select(URI uri) {
                    consulted.incrementAndGet();
                    return List.of(new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", f.proxy.port())));
                }
                @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
            };
            var selector = new AppProxySelector(() -> ProxySettings.system(List.of("target.invalid")), fakeSystem);
            assertInstanceOf(IOException.class,
                    assertThrows(IOException.class, () -> get(client(selector), "http://target.invalid/x")));
            assertEquals(0, consulted.get(), "bypass must short-circuit before SYSTEM delegation");
            assertEquals(0, f.proxy.connections.get());
        }
    }

    // ---------- helpers ----------

    private static HttpClient client(ProxySelector selector) {
        return HttpClient.newBuilder().proxy(selector).followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static String get(HttpClient client, String url) throws Exception {
        var response = client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return response.body();
    }

    /** 合成正向代理（记录 absolute-form 请求并回 canned 响应）+ loopback 目标。 */
    private static final class Fixture implements AutoCloseable {
        final SyntheticProxy proxy = new SyntheticProxy();
        final HttpServer target;
        final AtomicInteger targetHits = new AtomicInteger();
        final java.util.concurrent.ExecutorService targetExecutor = Executors.newSingleThreadExecutor();

        Fixture() throws Exception {
            target = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 4);
            target.createContext("/", exchange -> {
                targetHits.incrementAndGet();
                byte[] body = "direct-target".getBytes(StandardCharsets.US_ASCII);
                exchange.getResponseHeaders().set("Content-Type", "text/plain");
                exchange.sendResponseHeaders(200, body.length);
                try (var out = exchange.getResponseBody()) { out.write(body); }
            });
            target.setExecutor(targetExecutor);
            target.start();
        }

        int targetPort() { return target.getAddress().getPort(); }

        @Override public void close() throws Exception {
            target.stop(0);
            targetExecutor.shutdownNow();
            assertTrue(targetExecutor.awaitTermination(2, TimeUnit.SECONDS));
            proxy.close();
        }
    }

    private static final class SyntheticProxy implements AutoCloseable {
        final ServerSocket server = new ServerSocket();
        final AtomicInteger connections = new AtomicInteger();
        final List<String> requestLines = new CopyOnWriteArrayList<>();
        final Thread thread;
        volatile boolean closed;

        SyntheticProxy() throws Exception {
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            thread = new Thread(() -> {
                while (!closed) {
                    try (Socket socket = server.accept()) {
                        connections.incrementAndGet();
                        socket.setSoTimeout(5000);
                        InputStream in = socket.getInputStream();
                        requestLines.add(line(in));
                        for (String s; (s = line(in)) != null && !s.isEmpty(); ) { /* drain headers */ }
                        byte[] body = "via-proxy".getBytes(StandardCharsets.US_ASCII);
                        String head = "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "
                                + body.length + "\r\nConnection: close\r\n\r\n";
                        var out = socket.getOutputStream();
                        out.write(head.getBytes(StandardCharsets.US_ASCII));
                        out.write(body);
                        out.flush();
                    } catch (Exception ignored) {
                        if (closed) break;
                    }
                }
            }, "synthetic-forward-proxy");
            thread.start();
        }

        int port() { return server.getLocalPort(); }

        static String line(InputStream in) throws IOException {
            var out = new ByteArrayOutputStream();
            int previous = -1;
            while (true) {
                int b = in.read();
                if (b < 0) throw new EOFException();
                if (previous == 13 && b == 10) break;
                if (out.size() >= 16384) throw new IOException("SYNTHETIC_HEADER_LIMIT");
                out.write(b);
                previous = b;
            }
            byte[] b = out.toByteArray();
            return new String(b, 0, b.length - 1, StandardCharsets.US_ASCII);
        }

        @Override public void close() throws Exception {
            closed = true;
            server.close();
            thread.interrupt();
            thread.join(2000);
            assertFalse(thread.isAlive(), "synthetic proxy must exit");
        }
    }
}