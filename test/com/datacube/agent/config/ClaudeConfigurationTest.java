package com.datacube.agent.config;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static com.datacube.agent.config.AgentConfigurationException.Code.*;
import static com.datacube.agent.config.AgentSettings.*;
import static org.junit.jupiter.api.Assertions.*;

class ClaudeConfigurationTest {
    @TempDir Path directory;
    private static final String ORIGIN="http://127.0.0.1:14444/";
    private static final String KEY="SYNTHETIC-CLAUDE-only";
    private static final Budget BUDGET=new Budget(20,512,4096,8192,16384,8,4,10000,512);
    private static final AgentProfile TEXT=new AgentProfile("text",Set.of(),false,false,BUDGET);
    private final ConfigurationCodec codec=new ConfigurationCodec();

    @ParameterizedTest @ValueSource(ints={1,601,Integer.MAX_VALUE})
    void explicitOutputCapRoundTripsWithoutChangingCumulativeBudget(int cap) {
        var desired=claude("fixture",ORIGIN,KeyMode.SESSION,cap);
        var bytes=encode(desired);
        assertEquals(desired,codec.decode(bytes).settings);
        assertTrue(new String(bytes,StandardCharsets.UTF_8).contains("model.maxOutputTokens="+cap));
        assertEquals(512,codec.decode(bytes).settings.profile().budget().maxEstimatedTokens());
    }

    @ParameterizedTest @ValueSource(strings={"http://localhost:14444/","http://127.0.0.2:14444/","http://[::1]:14444/",
            "https://127.0.0.1:14444/","https://remote.invalid/","http://127.0.0.1:14444/v1/messages",
            "http://127.0.0.1:14444/x/..","http://127.0.0.1:14444/%2f","http://127.0.0.1:14444/?synthetic=1",
            "http://127.0.0.1:14444/#test","http://user@127.0.0.1:14444/","http://127.0.0.1:0/","http://127.0.0.1:/"})
    void rejectsInvalidOriginsBeforeNormalizingOrPersisting(String origin) {
        assertFalse(isClaudeLoopbackOrigin(URI.create(origin)));
        assertEquals(INVALID_CONFIGURATION,assertThrows(AgentConfigurationException.class,
                ()->claude("fixture",origin,KeyMode.SESSION,50)).code());
    }

    @Test void requiresSeparatePositiveCapAndTextOnlySettings() {
        for(Integer invalid:new Integer[]{null,0,-1})
            assertThrows(AgentConfigurationException.class,()->claude("fixture",ORIGIN,KeyMode.SESSION,invalid));
        var valid=claude("fixture",ORIGIN,KeyMode.SESSION,90);
        assertThrows(AgentConfigurationException.class,()->new AgentSettings(valid.model(),TEXT,KeyMode.NONE));
        assertThrows(AgentConfigurationException.class,()->new ModelConnection("fixture","Synthetic",Protocol.CLAUDE_MESSAGES_TEXT,
                URI.create(ORIGIN),"model",Authentication.NONE,1000,90));
        for(var profile:List.of(new AgentProfile("text",Set.of(SyntheticTool.SEARCH_CATALOG),false,false,BUDGET),
                new AgentProfile("text",Set.of(),true,false,BUDGET),new AgentProfile("text",Set.of(),false,true,BUDGET)))
            assertThrows(AgentConfigurationException.class,()->new AgentSettings(valid.model(),profile,KeyMode.SESSION));
        assertTrue(isClaudeLoopbackOrigin(URI.create("http://127.0.0.1:14444")));
        assertEquals(valid,claude("fixture","http://127.0.0.1:14444",KeyMode.SESSION,90));
    }

    @Test void rejectsMissingDuplicateExtraAndIllegalPersistedCapEvenWithValidBudget() {
        String good=new String(encode(claude("fixture",ORIGIN,KeyMode.SESSION,90)),StandardCharsets.UTF_8);
        String cap="model.maxOutputTokens=90";
        for(String invalid:List.of(good.replace(cap,""),good+cap+"\n",good+"profile.unknown=1\n",
                good.replace(cap,"model.maxOutputTokens=2147483648"),good.replace(cap,"model.maxOutputTokens=0"),
                good.replace(cap,"model.maxOutputTokens=-1"),good.replace(cap,"model.maxOutputTokens=1.0"))) {
            assertNotEquals(good,invalid);
            assertEquals(CORRUPT_CONFIGURATION,assertThrows(AgentConfigurationException.class,
                    ()->codec.decode(invalid.getBytes(StandardCharsets.UTF_8))).code());
        }
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS","OLLAMA_TEXT"})
    void legacyConstructorAndFileLayoutExcludeClaudeField(Protocol protocol) {
        boolean ollama=protocol==Protocol.OLLAMA_TEXT;
        var authentication=ollama?Authentication.NONE:Authentication.BEARER;
        var model=new ModelConnection("fixture","Synthetic",protocol,URI.create(ORIGIN),"model",authentication,1000);
        var settings=new AgentSettings(model,TEXT,ollama?KeyMode.NONE:KeyMode.SESSION);
        String wire=new String(encode(settings),StandardCharsets.UTF_8);
        assertNull(model.maxOutputTokens());
        assertFalse(wire.contains("maxOutputTokens"));
        assertEquals(settings,codec.decode(wire.getBytes(StandardCharsets.UTF_8)).settings);
        assertEquals(CORRUPT_CONFIGURATION,assertThrows(AgentConfigurationException.class,
                ()->codec.decode((wire+"model.maxOutputTokens=90\n").getBytes(StandardCharsets.UTF_8))).code());
        assertThrows(AgentConfigurationException.class,()->new ModelConnection("fixture","Synthetic",protocol,URI.create(ORIGIN),
                "model",authentication,1000,90));
    }

    @ParameterizedTest @EnumSource(value=KeyMode.class,names={"SESSION","PERSISTENT"})
    void keepNeverTransfersAcrossProtocolIdentityOrOriginAndCapEditInvalidatesOldSnapshot(KeyMode mode) throws Exception {
        var protector=new AgentConfigurationServiceTest.FakeProtector();
        var file=directory.resolve("settings.properties");
        var legacy=legacy(mode);
        var nativeSettings=claude("fixture",ORIGIN,mode,90);
        try(var service=new AgentConfigurationService(file,protector)) {
            replace(service,legacy);
            assertKeepRejected(service,legacy,nativeSettings);
            replace(service,nativeSettings);
            assertKeepRejected(service,nativeSettings,legacy);
            assertKeepRejected(service,nativeSettings,claude("another",ORIGIN,mode,90));
            assertKeepRejected(service,nativeSettings,claude("fixture","http://127.0.0.1:14445/",mode,90));
            var old=service.snapshot();
            try(var keep=SecretChange.keep()) {
                service.save(old.revision(),claude("fixture",ORIGIN,mode,743),keep);
            }
            assertFalse(old.isCurrent());
            assertEquals(STALE_RUN,assertThrows(AgentConfigurationException.class,old::copyKey).code());
            assertArrayEquals(KEY.toCharArray(),service.snapshot().copyKey());
            assertEquals(743,service.snapshot().settings().model().maxOutputTokens());
            assertEquals(BUDGET,service.snapshot().settings().profile().budget());
        }
        try(var reopened=new AgentConfigurationService(file,protector)) {
            assertEquals(743,reopened.snapshot().settings().model().maxOutputTokens());
            if(mode==KeyMode.PERSISTENT)assertArrayEquals(KEY.toCharArray(),reopened.snapshot().copyKey());
            else assertEquals(AgentConfigurationService.KeyStatus.INPUT_REQUIRED,reopened.view().keyStatus());
        }
    }

    @Test void rejectsPersistentEnvelopeTransplantAcrossProtocolIdentityOrOriginAndReadsOldEnvelope() throws Exception {
        var file=directory.resolve("settings.properties");
        var protector=new AgentConfigurationServiceTest.FakeProtector();
        var legacy=legacy(KeyMode.PERSISTENT);
        var nativeSettings=claude("fixture",ORIGIN,KeyMode.PERSISTENT,90);
        try(var service=new AgentConfigurationService(file,protector)) {replace(service,legacy);}
        var old=codec.decode(Files.readAllBytes(file));
        try(var service=new AgentConfigurationService(file,protector)) {assertArrayEquals(KEY.toCharArray(),service.snapshot().copyKey());}
        assertTransplantRejected(file,protector,old,nativeSettings);
        try(var service=new AgentConfigurationService(file,protector)) {replace(service,nativeSettings);}
        var nativeStored=codec.decode(Files.readAllBytes(file));
        assertTransplantRejected(file,protector,nativeStored,legacy);
        assertTransplantRejected(file,protector,nativeStored,claude("another",ORIGIN,KeyMode.PERSISTENT,90));
        assertTransplantRejected(file,protector,nativeStored,claude("fixture","http://127.0.0.1:14445/",KeyMode.PERSISTENT,90));
    }

    private void assertTransplantRejected(Path file,SecretProtector protector,ConfigurationCodec.Stored donor,AgentSettings changed) throws Exception {
        Files.write(file,codec.encode(new ConfigurationCodec.Stored(changed,donor.scheme,donor.payload)));
        try(var service=new AgentConfigurationService(file,protector)) {
            assertEquals(AgentConfigurationService.KeyStatus.BINDING_MISMATCH,service.view().keyStatus());
            assertEquals(SECRET_BINDING_MISMATCH,assertThrows(AgentConfigurationException.class,service.snapshot()::copyKey).code());
        }
    }

    private static void assertKeepRejected(AgentConfigurationService service,AgentSettings current,AgentSettings changed) {
        long revision=service.view().revision();
        try(var keep=SecretChange.keep()) {
            assertEquals(KEY_REPLACEMENT_REQUIRED,assertThrows(AgentConfigurationException.class,
                    ()->service.save(revision,changed,keep)).code());
        }
        assertEquals(revision,service.view().revision());
        assertEquals(current,service.snapshot().settings());
    }

    private byte[] encode(AgentSettings settings) {return codec.encode(new ConfigurationCodec.Stored(settings,"",new byte[0]));}
    private static void replace(AgentConfigurationService service,AgentSettings settings) {
        try(var change=SecretChange.replace(KEY.toCharArray())) {service.save(service.view().revision(),settings,change);}
    }
    private static AgentSettings claude(String id,String origin,KeyMode mode,Integer cap) {
        return new AgentSettings(new ModelConnection(id,"Synthetic",Protocol.CLAUDE_MESSAGES_TEXT,URI.create(origin),"model",
                Authentication.BEARER,1000,cap),TEXT,mode);
    }
    private static AgentSettings legacy(KeyMode mode) {
        return new AgentSettings(new ModelConnection("fixture","Synthetic",Protocol.RESPONSES,URI.create(ORIGIN),"model",
                Authentication.BEARER,1000),TEXT,mode);
    }
}
