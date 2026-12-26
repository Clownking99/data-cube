package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ServiceBinding;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.ManagedHttpClientConnectionFactory;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.impl.routing.SystemDefaultRoutePlanner;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.HostnameVerificationPolicy;
import org.apache.hc.client5.http.ssl.HttpsSupport;
import org.apache.hc.core5.http.config.Http1Config;
import org.apache.hc.core5.util.Timeout;

/** Per-service trust, never a process-wide SSL or proxy override. */
public final class ServiceTrust {
    private ServiceTrust() {}

    public record TrustFile(String fingerprint, String subject, java.time.Instant expiresAt) {}

    private record Anchor(String fingerprint, X509Certificate certificate) {}

    public static TrustFile inspect(Path path) throws IOException, GeneralSecurityException {
        Anchor anchor = load(path);
        return new TrustFile(anchor.fingerprint, anchor.certificate.getSubjectX500Principal().getName(),
                anchor.certificate.getNotAfter().toInstant());
    }

    private static Anchor load(Path path) throws IOException, GeneralSecurityException {
        if (!path.isAbsolute() || path.toString().startsWith("\\\\")
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("LOCAL_CA_FILE");
        byte[] bytes;
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(65537);
        }
        if (bytes.length == 0 || bytes.length > 65536) throw new IOException("CA_SIZE");
        var certs = CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(bytes));
        if (certs.size() != 1 || !(certs.iterator().next() instanceof X509Certificate ca) || ca.getBasicConstraints() < 0) {
            throw new GeneralSecurityException("SINGLE_CA_REQUIRED");
        }
        ca.checkValidity();
        return new Anchor(SignatureRule.sha256(bytes), ca);
    }

    static SSLContext context(ServiceBinding binding) throws IOException, GeneralSecurityException {
        if (Boolean.getBoolean("jdk.internal.httpclient.disableHostnameVerification")) {
            throw new GeneralSecurityException("HOSTNAME_VALIDATION_REQUIRED");
        }
        KeyStore roots = null;
        if (!binding.caFile().isEmpty()) {
            Anchor selected = load(Path.of(binding.caFile()));
            if (!selected.fingerprint.equals(binding.caSha256())) throw new GeneralSecurityException("CA_CHANGED");
            roots = KeyStore.getInstance(KeyStore.getDefaultType());
            roots.load(null, null);
            roots.setCertificateEntry("service-root", selected.certificate);
        }
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(roots);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(new KeyManager[0], trust.getTrustManagers(), null);
        return ssl;
    }

    static ProxySelector route(ServiceBinding binding) {
        if (binding.proxy().isEmpty()) return HttpClient.Builder.NO_PROXY;
        URI proxy = URI.create(binding.proxy());
        return ProxySelector.of(InetSocketAddress.createUnresolved(proxy.getHost(), proxy.getPort()));
    }

    static CloseableHttpClient client(ServiceBinding binding, Duration timeout) throws GeneralSecurityException, IOException {
        var response = Timeout.of(timeout);
        var connection = ConnectionConfig.custom().setConnectTimeout(Timeout.ofSeconds(5))
                .setSocketTimeout(response).build();
        var policy = RequestConfig.custom().setConnectionRequestTimeout(response).setResponseTimeout(response)
                .setAuthenticationEnabled(false).setHardCancellationEnabled(true)
                .setProtocolUpgradeEnabled(false).setRedirectsEnabled(false).build();
        var parser = Http1Config.custom().setMaxHeaderCount(80).setMaxLineLength(32768).setMaxEmptyLineCount(2).build();
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setConnectionFactory(ManagedHttpClientConnectionFactory.builder().http1Config(parser).build())
                .setDefaultConnectionConfig(connection).setMaxConnTotal(1).setMaxConnPerRoute(1);
        if (binding.tls()) {
            var tls = ClientTlsStrategyBuilder.create().setSslContext(context(binding))
                    .setHostVerificationPolicy(HostnameVerificationPolicy.BOTH)
                    .setHostnameVerifier(HttpsSupport.getDefaultHostnameVerifier()).buildClassic();
            connections.setTlsSocketStrategy(tls);
        }
        // This instance has a single owner and no retry, auth negotiation, redirect, proxy fallback or cookies.
        return HttpClients.custom().setConnectionManager(connections.build())
                .setRoutePlanner(new SystemDefaultRoutePlanner(route(binding)))
                .setDefaultRequestConfig(policy).setConnectionReuseStrategy((request,reply,context) -> false)
                .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement()
                .disableConnectionState().disableAuthCaching().disableContentCompression().setUserAgent("DataCube").build();
    }
}
