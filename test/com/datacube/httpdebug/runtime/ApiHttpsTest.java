package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Fresh throwaway TLS peer. No private key, OS trust edits or live credentials in the repository. */
class ApiHttpsTest {
    @TempDir Path directory;

    @ParameterizedTest @ValueSource(booleans = {true,false})
    void realTlsPeerIndependentlyChecksTheActualBodyAndDynamicHeaders(boolean matchingHost) throws Exception {
        var fixture = ApiTestTlsPeer.create(directory,matchingHost);
        var cert = fixture.cert();
        var trust = fixture.trust();
        var server = fixture.server();
        var hits = new AtomicInteger();
        var captures = new AtomicReference<List<String>>();
        server.createContext("/", exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                var h = exchange.getRequestHeaders();
                captures.set(List.of(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
                        h.getFirst("X-Tenant-Id"),h.getFirst("X-Timestamp"),h.getFirst("X-Nonce"),
                        new String(exchange.getRequestBody().readAllBytes(),UTF_8),
                        h.getFirst("X-Signature"), h.get("Authorization").toString(), ""+h.get("X-Signature").size()));
                byte[] data = "{\"code\":\"OK\"}".getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.getResponseHeaders().add("X-API-Version","2.1");
                exchange.sendResponseHeaders(200,data.length);
                exchange.getResponseBody().write(data);
            }
        });
        server.start();
        try {
            String target = "https://127.0.0.1:" + server.getAddress().getPort() + "/prefix";
            var binding = new ServiceBinding("Demo", ServiceBinding.Environment.TEST,"Gateway",target,"",
                    cert.toString(),trust.fingerprint(),"","");
            var recipe = PublicSample.request(SignatureRule.demo());
            var auth = new RequestRecipe.Authorization("fake-token","synthetic-signing",null);
            ApiTransport transport = new ApiTransport();
            var call = transport.start(new ApiTransport.Ticket(binding,ServiceBinding.Risk.QUERY,recipe,auth,false,null,()->true));
            var result = call.completion().get(12,TimeUnit.SECONDS);
            if (!matchingHost) {
                assertEquals(ExchangeResult.State.TRUST,result.state(),result.summary());
                assertEquals(0,hits.get());
                assertTrue(result.released());
                return;
            }
            assertEquals(RequestRecipe.Business.ACCEPTED, result.business(), result.summary());
            assertTrue(result.released());
            var leaf = fixture.leaf();
            assertEquals(leaf.getNotAfter().toInstant(),result.sent().peer().expires());
            assertEquals(leaf.getNotBefore().toInstant(),result.sent().peer().notBefore());
            assertEquals("2.1",result.sent().peer().apiVersion());
            assertNotNull(result.sent().peer().responseDate());
            var observed = captures.get();
            assertEquals("POST",observed.get(0));
            assertEquals("/prefix" + PublicSample.PATH,observed.get(1));
            assertEquals(PublicSample.BODY,observed.get(5));
            assertEquals("[Bearer fake-token]",observed.get(7));
            assertEquals("1",observed.get(8));
            assertEquals(result.sent().time().getEpochSecond(),Long.parseLong(observed.get(3)));
            assertNotEquals(PublicSample.NONCE, observed.get(4));
            String input = String.join("\n",observed.subList(0,5)) + "\n"
                    + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(observed.get(5).getBytes(UTF_8)));
            assertEquals(observed.get(5).getBytes(UTF_8).length,result.sent().bodyBytes());
            assertEquals(input.getBytes(UTF_8).length,result.sent().inputBytes());
            assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(UTF_8))),
                    result.sent().inputDigest());
            String note = result.handoff(ServiceBinding.Environment.TEST,ServiceBinding.Risk.QUERY,null);
            assertFalse(note.contains(result.sent().inputDigest()));
            assertFalse(note.contains(result.sent().digest()));
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(auth.signingKey().getBytes(UTF_8),"HmacSHA256"));
            assertEquals(HexFormat.of().formatHex(mac.doFinal(input.getBytes(UTF_8))),observed.get(6));
            var bad = new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Gateway",target,"",cert.toString(),"0".repeat(64),"","");
            var refused = transport.start(new ApiTransport.Ticket(bad,ServiceBinding.Risk.QUERY,recipe,auth,false,null,()->true))
                    .completion().get(8,TimeUnit.SECONDS);
            assertFalse(refused.dispatched());
            assertEquals(ExchangeResult.State.TRUST,refused.state());
            assertEquals(1,hits.get());
        } finally { server.stop(0); }
    }
}
