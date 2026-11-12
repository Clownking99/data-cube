package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.config.AppProxySelector;
import com.datacube.config.ProxySettings;
import java.io.IOException;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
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

    @ParameterizedTest @EnumSource(Protocol.class)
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