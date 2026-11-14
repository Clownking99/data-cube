package com.datacube.config;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * 应用级代理选择器：实时读取 {@link ProxySettings}，沿模型传输链与更新链显式注入。
 *
 * <p>任何模式下 loopback 与跳过列表目标恒直连；DIRECT 直连；SYSTEM 委托 JVM 默认选择器
 * （配合 {@code java.net.useSystemProxies=true} 读取 OS 代理）；MANUAL 经 HTTP 代理
 * （HTTPS 走 CONNECT 隧道）。选择期不做 DNS（{@code createUnresolved} + 字面量跳过匹配）。
 * 模型运行使用固定快照；不固定的调用方仍按请求读取当前配置。
 */
public final class AppProxySelector extends ProxySelector {

    private final Supplier<ProxySettings> settings;
    private final ProxySelector systemDelegate;

    public AppProxySelector(Supplier<ProxySettings> settings) {
        this(settings, ProxySelector.getDefault());
    }

    public AppProxySelector(Supplier<ProxySettings> settings, ProxySelector systemDelegate) {
        this.settings = Objects.requireNonNull(settings);
        this.systemDelegate = Objects.requireNonNull(systemDelegate);
    }

    private ProxySettings currentSettings() {
        ProxySettings current = settings.get();
        return current == null ? ProxySettings.direct() : current;
    }

    /** Resolve app policy once per model run; leave separately injected selectors intact. */
    public static ProxySelector forModelRun(ProxySelector selector) {
        if (!(selector instanceof AppProxySelector app)) return selector;
        ProxySettings settings = app.currentSettings();
        return new ProxySelector() {
            private URI endpoint;
            private List<Proxy> route;

            // Resolve the OS route on first use, on the transport path, not at run admission.
            @Override public synchronized List<Proxy> select(URI uri) {
                if (route == null) {
                    route = List.copyOf(app.select(uri, settings));
                    endpoint = uri;
                } else if (!endpoint.equals(uri)) {
                    throw new IllegalArgumentException("unexpected model endpoint");
                }
                return route;
            }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) {
                app.connectFailed(uri, address, failure);
            }
        };
    }

    @Override
    public List<Proxy> select(URI uri) {
        return select(uri, currentSettings());
    }

    private List<Proxy> select(URI uri, ProxySettings s) {
        String host = uri == null ? null : uri.getHost();
        if (host == null) return List.of(Proxy.NO_PROXY);
        if (new ProxyBypass(s.bypass()).bypasses(host)) return List.of(Proxy.NO_PROXY);
        return switch (s.mode()) {
            case DIRECT -> List.of(Proxy.NO_PROXY);
            case SYSTEM -> systemDelegate.select(uri);
            case MANUAL -> List.of(new Proxy(Proxy.Type.HTTP,
                    InetSocketAddress.createUnresolved(s.host(), s.port())));
        };
    }

    @Override
    public void connectFailed(URI uri, SocketAddress address, IOException failure) {
        // 无重试策略：失败由上层传输分类处理。
    }
}