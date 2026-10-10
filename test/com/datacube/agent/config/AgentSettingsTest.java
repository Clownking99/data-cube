package com.datacube.agent.config;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

import static com.datacube.agent.config.AgentSettings.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentSettingsTest {
    static Budget budget() { return new Budget(20,8192,16384,16384,65536,8,4,10000,512); }
    static AgentSettings settings(KeyMode mode) {
        return new AgentSettings(model("model-one","https://example.invalid/api",Protocol.RESPONSES,"synthetic-model"),
                new AgentProfile("profile-one",Set.of(SyntheticTool.PREVIEW_QUERY),true,true,budget()),mode);
    }
    static ModelConnection model(String id,String endpoint,Protocol protocol,String name) {
        return new ModelConnection(id,"合成模型",protocol,URI.create(endpoint),name,Authentication.BEARER,3000);
    }

    @Test void normalizesWithoutDnsOrAppendingProtocolPath() {
        assertEquals(URI.create("https://example.invalid/api/"),AgentSettings.normalizeBaseUri(URI.create("HTTPS://EXAMPLE.INVALID:443/api/")));
        assertEquals(URI.create("http://[::1]/v1"),AgentSettings.normalizeBaseUri(URI.create("http://[0:0:0:0:0:0:0:1]:80/v1")));
        for (String endpoint : new String[]{"http://localhost:8080/a","http://127.42.0.9/v1","https://not-resolved.invalid/"})
            assertDoesNotThrow(() -> AgentSettings.normalizeBaseUri(URI.create(endpoint)));
    }

    @Test void rejectsUntrustedEndpointComponents() {
        for (String endpoint:new String[]{"http://example.invalid/","http://127.1/","http://127.0.0.999/","http://localhost:0/",
                "https://example.invalid:65536/","https://example.invalid:/","https://u:fake-key@example.invalid/",
                "https://example.invalid/?key=x","https://example.invalid/#x","https://example.invalid/%0d%0a",
                "file:///tmp/model","/relative","http://[::2]/"})
            assertThrows(AgentConfigurationException.class,() -> AgentSettings.normalizeBaseUri(URI.create(endpoint)),endpoint);
    }

    @Test void toolSetsAcceptImmutableEnumAndEmptyButRejectNull() {
        var immutable=new AgentProfile("p",Set.of(SyntheticTool.GET_JOB_STATUS),true,false,budget());
        var input=EnumSet.of(SyntheticTool.PREVIEW_QUERY);
        var copied=new AgentProfile("p",input,true,false,budget()); input.clear();
        assertEquals(Set.of(SyntheticTool.PREVIEW_QUERY),copied.tools());
        assertEquals(1,immutable.tools().size());
        assertTrue(new AgentProfile("p",Set.of(),false,false,budget()).tools().isEmpty());
        var withNull=new HashSet<SyntheticTool>(); withNull.add(null);
        assertThrows(AgentConfigurationException.class,() -> new AgentProfile("p",withNull,false,false,budget()));
        assertThrows(AgentConfigurationException.class,() -> new AgentProfile("p",null,false,false,budget()));
    }

    @Test void rejectsUnknownAuthorityAndBoundaries() {
        assertThrows(AgentConfigurationException.class,() -> new Budget(201,1,1,1,1,1,1,100,1));
        assertThrows(AgentConfigurationException.class,() -> new Budget(1,1,1,1,1,65,1,100,1));
        assertThrows(AgentConfigurationException.class,() -> new ModelConnection("bad/id","d",Protocol.RESPONSES,URI.create("https://x.invalid/"),"m",Authentication.NONE,100));
        assertThrows(AgentConfigurationException.class,() -> new ModelConnection("m","d",Protocol.RESPONSES,URI.create("https://x.invalid/"),"m\n",Authentication.NONE,100));
        var unauth=new ModelConnection("m","d",Protocol.RESPONSES,URI.create("https://x.invalid/"),"m",Authentication.NONE,100);
        assertThrows(AgentConfigurationException.class,() -> new AgentSettings(unauth,settings(KeyMode.NONE).profile(),KeyMode.SESSION));
    }

    @Test void keyInputIsBoundedAndCannotInjectHeaders() {
        for (char[] key:new char[][]{null,new char[0],new char[4097],"key\r\nheader".toCharArray(),"key\u0000".toCharArray(),new char[]{'x','\uD800'}})
            assertThrows(AgentConfigurationException.class,() -> SecretChange.replace(key));
        try (var change=SecretChange.replace("new-synthetic-key".toCharArray())) {
            assertFalse(change.toString().contains("new-synthetic-key"));
        }
    }
}
