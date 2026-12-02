package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.config.AppProxySelector;
import com.datacube.config.ProxySettings;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeFixtures.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 证明注入的 {@link ProxySelector} 确实被生产模型传输的 {@code HttpClient} 咨询，
 * 且 loopback 模型端点在 MANUAL 下仍恒直连。仅用合成 loopback 模型，不访问真实海外 API。
 */
class ModelTransportProxyTest {

    @TempDir Path directory;

    @Test
    void modelRunReadsAppProxySettingsOnceAcrossContinuationAndReadsAgainForNewRun() throws Exception {
        var reads = new AtomicInteger();
        var selector = new AppProxySelector(() -> {
            int read = reads.incrementAndGet();
            return read == 1 ? ProxySettings.manual("127.0.0.1", 9, List.of()) : ProxySettings.direct();
        });
        var protocol=Protocol.RESPONSES;
        try (var model=LoopbackModels.open(false,(request,n)->LoopbackModels.Reply.json(
                full(protocol,n==1?List.of(RuntimeFixtures.search("first")):List.of(),"done",false)));
             var harness=new RuntimeHarness(directory,model.base(),protocol,search(i->output()),selector)) {
            assertEquals(State.COMPLETED,harness.run(false).state());
            assertEquals(2,model.requests().size());
            assertEquals(1,reads.get(),"one app settings snapshot for both outbound requests");
            assertEquals(State.COMPLETED,harness.run(false).state());
            assertEquals(3,model.requests().size());
            assertEquals(2,reads.get(),"a new run captures current settings again");
        }
    }

    @Test
    void modelHttpsUsesLocalConnectProxyWithoutSendingModelAuthorizationToProxy() throws Exception {
        try (var listener=new ServerSocket(0,1,InetAddress.getByAddress(new byte[]{127,0,0,1}))) {
            listener.setSoTimeout(4000);
            var received=new FutureTask<List<String>>(() -> {
                try(var socket=listener.accept()){
                    socket.setSoTimeout(4000);
                    var headers=new ArrayList<String>();var in=socket.getInputStream();
                    for(String line;(line=LoopbackModels.Raw.line(in))!=null&&!line.isEmpty();){
                        if(headers.size()>=64)throw new IOException("test header cap");
                        headers.add(line);
                    }
                    // Stop at CONNECT: no certificate, external origin or model request is needed.
                    socket.getOutputStream().write("HTTP/1.1 502 Test Tunnel Rejected\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                    return List.copyOf(headers);
                }
            });
            var proxyThread=Thread.ofVirtual().start(received);
            var selector=new AppProxySelector(()->ProxySettings.manual("127.0.0.1",listener.getLocalPort(),List.of()));
            try(var harness=new RuntimeHarness(directory,URI.create("https://127.model.invalid/v1"),Protocol.RESPONSES,search(i->output()),selector)){
                var view=harness.run(false);
                assertEquals(State.FAILED,view.state());
                var headers=received.get(5,TimeUnit.SECONDS);
                assertEquals("CONNECT 127.model.invalid:443 HTTP/1.1",headers.getFirst());
                assertTrue(headers.stream().noneMatch(line->line.toLowerCase(java.util.Locale.ROOT).startsWith("authorization:")||line.contains(KEY)));
                assertTrue(view.facts().isEmpty());
            } finally {listener.close();proxyThread.join(5000);}
            assertFalse(proxyThread.isAlive());
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS"})
    void injectedSelectorIsConsultedAndLoopbackStaysDirect(Protocol protocol) throws Exception {
        var consulted = new CopyOnWriteArrayList<URI>();
        var decided = new CopyOnWriteArrayList<List<Proxy>>();
        // MANUAL 指向一个绝不会服务的 loopback 端口；若 loopback 跳过失效，请求会被送往该端口而失败。
        var delegate = new AppProxySelector(() -> ProxySettings.manual("127.0.0.1", 9, List.of()));
        ProxySelector recorder = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) {
                consulted.add(uri);
                var result = delegate.select(uri);
                decided.add(result);
                return result;
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {
                delegate.connectFailed(uri, address, failure);
            }
        };
        try (var model = LoopbackModels.open(false, (r, n) -> LoopbackModels.Reply.json(full(protocol, List.of(), "done", false)));
             var h = new RuntimeHarness(directory, model.base(), protocol, search(i -> output()), recorder)) {
            var view = h.run(false);
            assertEquals(State.COMPLETED, view.state());
            assertEquals(1, model.requests().size(), "loopback model must be reached directly");
            int port = model.base().getPort();
            assertTrue(consulted.stream().anyMatch(u -> "127.0.0.1".equals(u.getHost()) && u.getPort() == port),
                    "transport HttpClient must consult the injected selector for the model URI");
            assertTrue(decided.stream().allMatch(d -> d.equals(List.of(Proxy.NO_PROXY))),
                    "loopback must resolve to NO_PROXY even under MANUAL");
        }
    }
}