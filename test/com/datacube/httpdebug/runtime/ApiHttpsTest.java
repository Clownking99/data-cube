package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.BodySlots;
import com.datacube.httpdebug.protocol.UploadBody;
import com.datacube.httpdebug.protocol.UploadFile;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.api.Test;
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

    @Test void multipartAndBinaryAreSignedOverTheActualBytesSeenByTheTlsPeer() throws Exception {
        var fixture = ApiTestTlsPeer.create(directory,true);
        var server = fixture.server();
        record Observed(byte[] data,List<String> types,String token,String signature,String time,String nonce) {}
        var observed = new AtomicReference<Observed>();
        server.createContext("/svc/upload",exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                observed.set(new Observed(exchange.getRequestBody().readAllBytes(),headers.get("Content-Type"),
                        headers.getFirst("Authorization"),headers.getFirst("X-Signature"),
                        headers.getFirst("X-Time"),headers.getFirst("X-Nonce")));
                var reply = "{\"ok\":true}".getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(200,reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try {
            var site = new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Files",
                    "https://127.0.0.1:"+server.getAddress().getPort()+"/svc","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"","");
            var file = UploadFile.select(java.nio.file.Files.write(directory.resolve("private.bin"),new byte[]{0,-1,10,13,-127}));
            var auth = new RequestRecipe.Authorization("demo-token","example-key",null);
            var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of("timestamp","body","nonce"),
                    SignatureRule.Unit.SECONDS,SignatureRule.Separator.PIPE,SignatureRule.Output.HEX,
                    SignatureRule.KeyFormat.UTF8,"X-Time","X-Nonce","X-Signature");
            for (var upload : List.of(UploadBody.binary(file,UploadBody.OCTET_STREAM),
                    UploadBody.multipart(List.of(UploadBody.Part.text("test","SECRET"),
                            UploadBody.Part.file("data",file,"demo.bin","application/x-demo")),UploadBody.newBoundary()))) {
                var recipe = new RequestRecipe("PUT","/upload","",List.of(),RequestRecipe.Auth.BEARER,"",rule,
                        new RequestRecipe.ResponseRule("/ok","true"),BodySlots.NONE,null,upload.type(),upload);
                var reviewed = recipe.freeze(site.prefix(),java.time.Instant.now(),"sample",auth);
                var ticket = new ApiTransport.Ticket(site,ServiceBinding.Risk.WRITE,recipe,auth,false,null,()->true,
                        reviewed.material().digest());
                var result = new ApiTransport().start(ticket).completion().get(12,TimeUnit.SECONDS);
                assertEquals(RequestRecipe.Business.ACCEPTED,result.business(),result.summary());
                var wire = observed.getAndSet(null);
                assertEquals(List.of(upload.contentType()),wire.types());
                assertArrayEquals(reviewed.body(),wire.data());
                assertEquals("Bearer demo-token",wire.token());
                assertEquals(result.sent().timestamp(),wire.time());
                assertEquals(result.sent().nonce(),wire.nonce());
                var mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(auth.signingKey().getBytes(UTF_8),"HmacSHA256"));
                mac.update((wire.time()+"|").getBytes(UTF_8));
                mac.update(wire.data());
                assertEquals(HexFormat.of().formatHex(mac.doFinal(("|"+wire.nonce()).getBytes(UTF_8))),wire.signature());
                assertEquals("",result.sent().body());
                assertEquals(SignatureRule.sha256(wire.data()),result.sent().digest());
                assertFalse(result.sent().toString().contains("SECRET"));
            }
        } finally { server.stop(0); }
    }

    @Test void signedFormTextAndXmlReachTlsPeerWithOneContentTypeAndExactUtf8Bytes() throws Exception {
        var fixture = ApiTestTlsPeer.create(directory,true);
        var server = fixture.server();
        var seen = new java.util.concurrent.CopyOnWriteArrayList<List<String>>();
        server.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders();
                seen.add(List.of(exchange.getRequestMethod(),exchange.getRequestURI().toASCIIString(),
                        headers.get("Content-Type").toString(),headers.getFirst("Content-Length"),
                        new String(exchange.getRequestBody().readAllBytes(),UTF_8),headers.getFirst("X-Signature"),
                        headers.getFirst("X-Time"),headers.getFirst("X-Nonce"),headers.getFirst("Authorization")));
                byte[] reply = "{\"code\":0}".getBytes(UTF_8);
                exchange.getResponseHeaders().add("Content-Type","application/json");
                exchange.sendResponseHeaders(200,reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try {
            var site = new ServiceBinding("Demo",ServiceBinding.Environment.TEST,"Forms",
                    "https://127.0.0.1:"+server.getAddress().getPort()+"/base","",
                    fixture.cert().toString(),fixture.trust().fingerprint(),"","");
            var auth = new RequestRecipe.Authorization("sample-token","example-key",null);
            var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,
                    List.of("method","target","timestamp","nonce","body"),SignatureRule.Unit.SECONDS,
                    SignatureRule.Separator.LF,SignatureRule.Output.HEX,SignatureRule.KeyFormat.UTF8,
                    "X-Time","X-Nonce","X-Signature");
            record Example(BodyType type, String mime, String body) {}
            var samples = List.of(new Example(BodyType.FORM,"application/x-www-form-urlencoded",
                            "tag=PRIVATE%20%2b&tag=%E4%B8%AD&tag=&x=a+b"),
                    new Example(BodyType.TEXT,"text/plain; charset=UTF-8","  PRIVATE 文本\r\n尾行\n "),
                    new Example(BodyType.XML,"application/xml; charset=UTF-8",
                            "<!DOCTYPE root SYSTEM \"urn:example:inert\">\r\n<root>PRIVATE 示例 &amp; 1</root>"));
            var transport = new ApiTransport();
            for (var sample : samples) {
                var recipe = new RequestRecipe("POST","/submit?v=%20",sample.body(),List.of(),RequestRecipe.Auth.BEARER,
                        "",rule,new RequestRecipe.ResponseRule("/code","0"),BodySlots.NONE,null,sample.type());
                var result = transport.start(new ApiTransport.Ticket(site,ServiceBinding.Risk.UNKNOWN,recipe,auth,
                        false,null,()->true)).completion().get(12,TimeUnit.SECONDS);
                assertEquals(RequestRecipe.Business.ACCEPTED,result.business(),result.summary());
                assertTrue(result.released());
                var observed = seen.getLast();
                assertEquals(List.of("POST","/base/submit?v=%20","["+sample.mime()+"]",
                        String.valueOf(sample.body().getBytes(UTF_8).length),sample.body()),observed.subList(0,5));
                assertEquals("Bearer sample-token",observed.get(8));
                assertEquals(result.sent().timestamp(),observed.get(6));
                assertEquals(result.sent().nonce(),observed.get(7));
                String input = String.join("\n","POST","/base/submit?v=%20",observed.get(6),observed.get(7),sample.body());
                var mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(auth.signingKey().getBytes(UTF_8),"HmacSHA256"));
                assertEquals(HexFormat.of().formatHex(mac.doFinal(input.getBytes(UTF_8))),observed.get(5));
                assertEquals(sample.mime(),result.sent().contentType());
                assertEquals(sample.body(),result.sent().body());
                assertEquals(SignatureRule.sha256(sample.body().getBytes(UTF_8)),result.sent().digest());
                assertFalse(result.handoff(site.environment(),ServiceBinding.Risk.UNKNOWN,null).contains("PRIVATE"));
            }
            assertEquals(samples.size(),seen.size());
        } finally { server.stop(0); }
    }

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
