package com.datacube.config;

import com.datacube.config.ProxySettings.Mode;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppProxySelectorTest {

    /** Deterministic stand-in for the JVM default selector (no real OS proxy access). */
    private static final class FakeSystem extends ProxySelector {
        final Proxy proxy = new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("system.proxy", 3128));
        URI last;
        @Override public List<Proxy> select(URI uri) { last = uri; return List.of(proxy); }
        @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
    }

    private static AppProxySelector selector(AtomicReference<ProxySettings> ref, FakeSystem system) {
        return new AppProxySelector(ref::get, system);
    }

    @Test
    void directAlwaysNoProxy() {
        var ref = new AtomicReference<>(ProxySettings.direct());
        var s = selector(ref, new FakeSystem());
        assertSame(Proxy.NO_PROXY, s.select(URI.create("https://api.openai.com/v1")).getFirst());
    }

    @Test
    void manualRoutesNonBypassedThroughHttpProxy() {
        var ref = new AtomicReference<>(ProxySettings.manual("127.0.0.1", 7890, List.of("*.internal.corp")));
        var s = selector(ref, new FakeSystem());
        Proxy p = s.select(URI.create("https://api.openai.com/v1")).getFirst();
        assertEquals(Proxy.Type.HTTP, p.type());
        InetSocketAddress addr = (InetSocketAddress) p.address();
        assertEquals("127.0.0.1", addr.getHostString());
        assertEquals(7890, addr.getPort());
        assertTrue(addr.isUnresolved());
    }

    @Test
    void manualBypassListAndLoopbackStayDirect() {
        var ref = new AtomicReference<>(ProxySettings.manual("127.0.0.1", 7890, List.of("*.internal.corp", "10.0.0.0/8")));
        var s = selector(ref, new FakeSystem());
        assertSame(Proxy.NO_PROXY, s.select(URI.create("https://host.internal.corp/x")).getFirst());
        assertSame(Proxy.NO_PROXY, s.select(URI.create("https://10.1.2.3/x")).getFirst());
        assertSame(Proxy.NO_PROXY, s.select(URI.create("http://127.0.0.1:9/x")).getFirst());
        assertSame(Proxy.NO_PROXY, s.select(URI.create("http://localhost:9/x")).getFirst());
    }

    @Test
    void systemDelegatesToDefaultSelector() {
        var system = new FakeSystem();
        var ref = new AtomicReference<>(ProxySettings.system(List.of()));
        var s = selector(ref, system);
        URI uri = URI.create("https://api.openai.com/v1");
        assertSame(system.proxy, s.select(uri).getFirst());
        assertEquals(uri, system.last);
    }

    @Test
    void systemStillBypassesLoopback() {
        var system = new FakeSystem();
        var ref = new AtomicReference<>(ProxySettings.system(List.of()));
        var s = selector(ref, system);
        assertSame(Proxy.NO_PROXY, s.select(URI.create("http://127.0.0.1:9/x")).getFirst());
    }

    @Test
    void settingsChangeTakesEffectOnNextSelect() {
        var ref = new AtomicReference<>(ProxySettings.direct());
        var s = selector(ref, new FakeSystem());
        URI uri = URI.create("https://api.openai.com/v1");
        assertSame(Proxy.NO_PROXY, s.select(uri).getFirst());
        ref.set(ProxySettings.manual("127.0.0.1", 7890, List.of()));
        assertEquals(Proxy.Type.HTTP, s.select(uri).getFirst().type());
        ref.set(ProxySettings.direct());
        assertSame(Proxy.NO_PROXY, s.select(uri).getFirst());
    }

    @Test
    void nullSettingsOrHostFallsBackToDirect() {
        var ref = new AtomicReference<ProxySettings>(null);
        var s = selector(ref, new FakeSystem());
        assertSame(Proxy.NO_PROXY, s.select(URI.create("https://api.openai.com/v1")).getFirst());
        assertSame(Proxy.NO_PROXY, s.select(URI.create("mailto:x@y")).getFirst());
    }
}