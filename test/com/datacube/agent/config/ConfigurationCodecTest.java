package com.datacube.agent.config;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static com.datacube.agent.config.AgentSettings.KeyMode.*;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationCodecTest {
    private final ConfigurationCodec codec=new ConfigurationCodec();
    private byte[] valid() { return codec.encode(new ConfigurationCodec.Stored(AgentSettingsTest.settings(SESSION),"",new byte[0])); }

    @Test void independentPropertiesRoundTripPreservesUnicodeAndEveryBudget() {
        var source=AgentSettingsTest.settings(SESSION);
        var bytes=codec.encode(new ConfigurationCodec.Stored(source,"",new byte[0]));
        assertEquals(source,codec.decode(bytes).settings);
        assertTrue(new String(bytes,StandardCharsets.UTF_8).contains("合成模型"));
        var protectedSettings=AgentSettingsTest.settings(PERSISTENT);
        var stored=codec.decode(codec.encode(new ConfigurationCodec.Stored(protectedSettings,"test-protection",new byte[]{1,2,3})));
        assertEquals(protectedSettings,stored.settings); assertArrayEquals(new byte[]{1,2,3},stored.payload);
        assertFalse(stored.toString().contains("AQID"));
    }

    @Test void acceptedUnicodeUriAndEmptyPermissionsRoundTripWithoutLoss() {
        var normal=AgentSettingsTest.settings(SESSION);
        var model=AgentSettingsTest.model("model-one","https://example.invalid/中文/"+"雪".repeat(100),AgentSettings.Protocol.RESPONSES,"合成😀模型");
        var settings=new AgentSettings(model,new AgentSettings.AgentProfile("p",java.util.Set.of(),false,false,normal.profile().budget()),SESSION);
        assertEquals(settings,codec.decode(codec.encode(new ConfigurationCodec.Stored(settings,"",new byte[0]))).settings);
        assertThrows(AgentConfigurationException.class,() -> AgentSettingsTest.model("m","https://example.invalid/"+"雪".repeat(300),AgentSettings.Protocol.RESPONSES,"m"));
        assertThrows(AgentConfigurationException.class,() -> AgentSettingsTest.model("m","https://example.invalid/",AgentSettings.Protocol.RESPONSES,"m\uD800"));
    }

    @Test void rejectsDuplicateIncludingEscapedKeyUnknownMissingAndVersion() {
        String good=new String(valid(),StandardCharsets.UTF_8);
        for (String text:new String[]{good+"model.id=other\n",good+"model\\.id=other\n",good+"unexpected=1\n",
                good.replaceAll("(?m)^model\\.id=model-one\\R",""),good.replace("format.version=1","format.version=900"),
                good.replace("RESPONSES","UNKNOWN"),good.replace("sendMetadata=true","sendMetadata=TRUE"),
                good.replace("budget.rows=20","budget.rows=201"),good.replace("PREVIEW_QUERY","PREVIEW_QUERY,PREVIEW_QUERY"),
                good.replace("PREVIEW_QUERY","EXECUTE_SHELL")}) {
            assertNotEquals(good,text,"negative fixture must actually change bytes");
            assertThrows(AgentConfigurationException.class,() -> codec.decode(text.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test void rejectsFileFieldUtf8AndSecretFramingViolations() {
        assertThrows(AgentConfigurationException.class,() -> codec.decode(new byte[ConfigurationCodec.MAX_FILE_BYTES+1]));
        assertThrows(AgentConfigurationException.class,() -> codec.decode(new byte[]{(byte)0xc3,0x28}));
        String good=new String(valid(),StandardCharsets.UTF_8);
        for (String text:new String[]{good.replace("model.name=synthetic-model","model.name="+"x".repeat(129)),
                good.replace("secret.payload=","secret.payload=AQID"),good.replace("secret.mode=SESSION","secret.mode=PERSISTENT"),
                good.replace("secret.mode=SESSION","secret.mode=UNKNOWN"),good+"broken=\\uZZZZ\n"}) {
            assertNotEquals(good,text,"negative fixture must actually change bytes");
            assertThrows(AgentConfigurationException.class,() -> codec.decode(text.getBytes(StandardCharsets.UTF_8)));
        }
        byte[] oversized=new byte[SecretEnvelope.MAX_PROTECTED_BYTES+1]; Arrays.fill(oversized,(byte)1);
        assertThrows(AgentConfigurationException.class,() -> codec.encode(new ConfigurationCodec.Stored(AgentSettingsTest.settings(PERSISTENT),"test",oversized)));
    }
}
