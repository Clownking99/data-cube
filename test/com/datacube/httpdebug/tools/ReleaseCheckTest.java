package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.TemplateFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.http.HttpHeaders;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;

import static com.datacube.httpdebug.tools.ReleaseCheck.*;
import static org.junit.jupiter.api.Assertions.*;

class ReleaseCheckTest {
    private static final Instant NOW = Instant.parse("2026-01-05T08:00:00Z");
    private static final String HASH = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @Test void artifactCanBeComparedButMissingExpectationIsNotAPass(@TempDir Path dir) throws Exception {
        var path = Files.writeString(dir.resolve("package.bin"),"abc");
        assertEquals(new Artifact(3,HASH,true,true),verify(path,HASH.toUpperCase()));
        assertEquals(new Artifact(3,HASH,true,false),verify(path,"0".repeat(64)));
        assertEquals(new Artifact(3,HASH,false,false),verify(path,""));
        assertThrows(IllegalArgumentException.class,() -> verify(path,"short"));
        assertThrows(java.io.IOException.class,() -> verify(dir,""));
        assertThrows(IllegalArgumentException.class,() -> verify(Files.createFile(dir.resolve("empty")),""));
        Thread.currentThread().interrupt();
        try { assertThrows(CancellationException.class,() -> verify(path,"")); }
        finally { Thread.interrupted(); }
    }

    @Test void headersAreOptionalAndArbitraryValuesNeverBecomeAVersion() {
        var headers = HttpHeaders.of(Map.of("date",List.of("Mon, 5 Jan 2026 08:00:02 GMT"),
                "X-API-Version",List.of("v3.10.5"),"X-Token",List.of("personal")), (n,v) -> true);
        Peer peer = observe(Optional.empty(),headers);
        assertEquals(NOW.plusSeconds(2),peer.responseDate());
        assertEquals("v3.10.5",peer.apiVersion());
        assertTrue(peer.summary(NOW,650).contains("1350 至 2999"));
        assertFalse(peer.summary(NOW,650).contains("personal"));
        for (var v : List.of(List.of("private-data"),List.of("0","1"),List.of("v3.1\nsecret"))) {
            var invalid = HttpHeaders.of(Map.of("date",List.of("unknown"),"X-API-Version",v),(n,value) -> true);
            assertEquals(Peer.UNKNOWN,observe(Optional.empty(),invalid));
        }
    }

    private ApiWorkspace.Registration site(String host, UUID id) {
        return new ApiWorkspace.Registration(new ServiceBinding("SiteName",ServiceBinding.Environment.TEST,
                "LocalService",host,"","","","privateDB","privateRedis"),id,Set.of());
    }

    private Observation observation(String key,long seconds) {
        return new Observation(key,ServiceBinding.Environment.TEST,NOW.plusSeconds(seconds),200,
                seconds > 0 ? "1.1" : "1",null,RequestRecipe.Business.ACCEPTED);
    }

    @Test void sameScopeRoundTripAndRedactedHandoff(@TempDir Path dir) throws Exception {
        var registration = site("https://private.example", UUID.randomUUID());
        String key = scope(registration,ApiTemplate.sample());
        Observation old = observation(key,0), now = observation(key,1);
        var saved = dir.resolve("before.json");
        TemplateFile.saveNew(saved,old.encode());
        assertEquals(old,now.readEarlier(TemplateFile.loadLocal(saved,4096)));
        var text = report(now,old,new Artifact(3,HASH,true,false),2);
        for (var hidden : List.of("private","SiteName","LocalService",registration.revision().toString())) {
            assertFalse((text + old.encode()).contains(hidden));
        }
        for (var word : List.of("升级前","升级后","有变化","资料不足","摘要不符","2 项")) assertTrue(text.contains(word));
        assertFalse(report(null,null,null,0).contains("升级前"));
        assertThrows(java.nio.file.FileAlreadyExistsException.class,() -> TemplateFile.saveNew(saved,now.encode()));
    }

    @Test void rejectsMismatchedIdentityDatesAndUnknownFields() {
        var id = UUID.randomUUID();
        var binding = site("https://one.example",id);
        var template = ApiTemplate.sample();
        String key = scope(binding,template);
        var other = ApiTemplate.capture("其他","接口","3",ServiceBinding.Risk.QUERY,template.synthetic());
        Observation old = observation(key,0), now = observation(key,1);
        for (String wrong : List.of(scope(site("https://two.example",id),template),
                scope(site("https://one.example",UUID.randomUUID()),template),scope(binding,other))) {
            assertThrows(IllegalArgumentException.class,() -> now.readEarlier(observation(wrong,0).encode()));
            assertThrows(IllegalArgumentException.class,() -> report(now,observation(wrong,0),null,0));
        }
        for (String text : List.of(now.encode(),observation(key,2).encode(),old.encode().replace("TEST","PRODUCTION"),
                old.encode().replaceFirst("\\{","{\"extra\":1,"),old.encode().replace("200","2011"),
                old.encode().replace("\"1\"","\"private\""),"{}", "[]", "null", "x".repeat(4097))) {
            assertThrows(IllegalArgumentException.class, () -> now.readEarlier(text));
        }
    }

    @Test void exportRejectsFreeTextVersionsAndUnknownStatus() {
        assertThrows(IllegalArgumentException.class,() -> new Observation(HASH,ServiceBinding.Environment.TEST,NOW,
                200,"somebody's token",null,RequestRecipe.Business.UNKNOWN));
        assertThrows(IllegalArgumentException.class,() -> new Observation(HASH,ServiceBinding.Environment.TEST,NOW,
                0,"1.1",null,RequestRecipe.Business.UNKNOWN));
    }
}
