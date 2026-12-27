package com.datacube.httpdebug.runtime;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

/** An isolated test process, loopback only and trusted only by this test service. */
public record ApiTestTlsPeer(HttpsServer server, Path cert, ServiceTrust.TrustFile trust,
                             java.security.cert.X509Certificate leaf) {
    public static ApiTestTlsPeer create(Path directory, boolean matchingHost) throws Exception {
        String demo = "temporary-test-only";
        Path store = directory.resolve("local.p12");
        var tool = Path.of(System.getProperty("java.home"),"bin",System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool");
        var process = new ProcessBuilder(tool.toString(), "-genkeypair","-alias","fixture","-storetype","PKCS12",
                "-keystore",store.toString(),"-storepass",demo,"-keypass",demo,"-keyalg","EC",
                "-dname","CN=DataCube Synthetic","-ext",matchingHost ? "SAN=IP:127.0.0.1" : "SAN=DNS:local.invalid",
                "-ext","BC=ca:true","-validity","2")
                .redirectErrorStream(true).redirectOutput(directory.resolve("keytool.log").toFile()).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
        } finally { if (process.isAlive()) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS); }
        var keyStore = KeyStore.getInstance(store.toFile(), demo.toCharArray());
        Path cert = directory.resolve("trust.cer");
        var leaf = (java.security.cert.X509Certificate)keyStore.getCertificate("fixture");
        Files.write(cert,leaf.getEncoded());
        var trust = ServiceTrust.inspect(cert);
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(keyStore,demo.toCharArray());
        var context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(),null,null);
        var server = HttpsServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        return new ApiTestTlsPeer(server,cert,trust,leaf);
    }
}
