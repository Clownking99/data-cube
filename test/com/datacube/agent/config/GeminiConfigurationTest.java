package com.datacube.agent.config;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import static com.datacube.agent.config.AgentConfigurationException.Code.*;
import static com.datacube.agent.config.AgentConfigurationService.KeyStatus.*;
import static com.datacube.agent.config.AgentSettings.*;
import static org.junit.jupiter.api.Assertions.*;

class GeminiConfigurationTest {
    private static final String ROOT="http://127.0.0.1:14444/";
    private static final String MODEL="fixture.gemini_2-flash";
    private static final String KEY="SYNTHETIC-GEMINI-configuration";
    private static final Budget BUDGET=new Budget(20,512,4096,8192,16384,8,4,10000,512);
    private static final AgentProfile PROFILE=new AgentProfile("fixture",Set.of(),false,false,BUDGET);
    private final ConfigurationCodec codec=new ConfigurationCodec();
    private final SecretProtector protector=new AgentConfigurationServiceTest.FakeProtector();
    @TempDir Path directory;

    @ParameterizedTest @ValueSource(strings={"http://localhost:14444/","http://127.0.0.2:14444/",
            "http://[::1]:14444/","https://127.0.0.1/","http://127.0.0.1:0/","http://127.0.0.1:65536/",
            "http://127.0.0.1:/","http://127.0.0.1/a/..","http://127.0.0.1/%2F",
            "http://127.0.0.1/?key=synthetic","http://127.0.0.1/#fragment","http://user@127.0.0.1/"})
    void rejectsOriginsBeforeNormalization(String address) {
        assertCode(INVALID_CONFIGURATION,()->gemini("fixture",address,MODEL,KeyMode.SESSION));
    }

    @ParameterizedTest @ValueSource(strings={"",".","-a","a/b","a%2Fb","a:generateContent","a?q=1","a#q","a b","雪"})
    void rejectsInvalidModelPathSegments(String model) {
        assertCode(INVALID_CONFIGURATION,()->gemini("fixture",ROOT,model,KeyMode.SESSION));
    }

    @Test void enforcesProtocolSpecificAuthenticationToolsAndOutputFields() {
        var valid=gemini("fixture",ROOT,"a".repeat(128),KeyMode.SESSION);
        assertCode(INVALID_CONFIGURATION,()->gemini("fixture",ROOT,"a".repeat(129),KeyMode.SESSION));
        assertCode(INVALID_CONFIGURATION,()->new AgentSettings(valid.model(),PROFILE,KeyMode.NONE));
        for (var profile:List.of(new AgentProfile("fixture",Set.of(SyntheticTool.SEARCH_CATALOG),false,false,BUDGET),
                new AgentProfile("fixture",Set.of(),true,false,BUDGET),new AgentProfile("fixture",Set.of(),false,true,BUDGET))) {
            assertCode(INVALID_CONFIGURATION,()->new AgentSettings(valid.model(),profile,KeyMode.SESSION));
        }
        for(var auth:List.of(Authentication.NONE,Authentication.BEARER))
            assertCode(INVALID_CONFIGURATION,()->connection(Protocol.GEMINI_TEXT,auth,null));
        assertCode(INVALID_CONFIGURATION,()->connection(Protocol.GEMINI_TEXT,Authentication.GEMINI_API_KEY,99));
        for(var legacy:List.of(Protocol.RESPONSES,Protocol.CHAT_COMPLETIONS,Protocol.OLLAMA_TEXT,Protocol.CLAUDE_MESSAGES_TEXT))
            assertCode(INVALID_CONFIGURATION,()->connection(legacy,Authentication.GEMINI_API_KEY,
                    legacy==Protocol.CLAUDE_MESSAGES_TEXT?99:null));
    }

    @ParameterizedTest @EnumSource(value=Protocol.class,names={"RESPONSES","CHAT_COMPLETIONS","OLLAMA_TEXT","CLAUDE_MESSAGES_TEXT"})
    void oldConfigurationFieldsAndCredentialsRoundTrip(Protocol protocol) throws Exception {
        boolean needsKey=protocol!=Protocol.OLLAMA_TEXT;
        var desired=new AgentSettings(connection(protocol,needsKey?Authentication.BEARER:Authentication.NONE,
                protocol==Protocol.CLAUDE_MESSAGES_TEXT?77:null),PROFILE,needsKey?KeyMode.PERSISTENT:KeyMode.NONE);
        var file=directory.resolve("legacy.properties");
        try(var service=new AgentConfigurationService(file,protector)) {
            save(service,desired,needsKey?SecretChange.replace(KEY.toCharArray()):SecretChange.keep());
        }
        String text=Files.readString(file);
        assertEquals(protocol==Protocol.CLAUDE_MESSAGES_TEXT,text.contains("model.maxOutputTokens=77"));
        assertFalse(text.contains("GEMINI"));
        try(var service=new AgentConfigurationService(file,protector)) {
            assertEquals(desired,service.snapshot().settings());
            if(needsKey)assertArrayEquals(KEY.toCharArray(),service.snapshot().copyKey());
            else assertEquals(NOT_REQUIRED,service.view().keyStatus());
        }
    }

    @ParameterizedTest @EnumSource(value=KeyMode.class,names={"SESSION","PERSISTENT"})
    void savesAndReloadsGeminiWithoutLeakingCredentialsOrChangingBudget(KeyMode mode) throws Exception {
        var desired=gemini("fixture","HTTP://127.0.0.1:80",MODEL,mode);
        var file=directory.resolve("model.properties");
        try(var service=new AgentConfigurationService(file,protector)) {
            save(service,desired,SecretChange.replace(KEY.toCharArray()));
            var old=service.snapshot();
            assertEquals(URI.create("http://127.0.0.1/"),old.settings().model().baseUri());
            assertArrayEquals(KEY.toCharArray(),old.copyKey());
            assertFalse(old.toString().contains(KEY));
            assertFalse(service.view().toString().contains(KEY));
            String wire=Files.readString(file);
            assertTrue(wire.contains("model.protocol=GEMINI_TEXT"));
            assertTrue(wire.contains("model.authentication=GEMINI_API_KEY"));
            assertFalse(wire.contains("maxOutputTokens"));
            assertFalse(wire.contains(KEY));
            assertCode(CORRUPT_CONFIGURATION,()->codec.decode((wire+"model.maxOutputTokens=1\n").getBytes(StandardCharsets.UTF_8)));
            assertEquals(mode==KeyMode.PERSISTENT?READY:INPUT_REQUIRED,service.reload().keyStatus());
            assertFalse(old.isCurrent());
            assertCode(STALE_RUN,old::copyKey);
            assertEquals(desired,service.snapshot().settings());
            assertEquals(BUDGET,service.snapshot().settings().profile().budget());
            var current=service.snapshot();
            service.close();
            assertFalse(current.isCurrent());
            assertCode(CLOSED,current::copyKey);
        }
        try(var reopened=new AgentConfigurationService(file,protector)) {
            assertEquals(desired,reopened.snapshot().settings());
            if(mode==KeyMode.PERSISTENT)assertArrayEquals(KEY.toCharArray(),reopened.snapshot().copyKey());
            else assertCode(SECRET_UNAVAILABLE,reopened.snapshot()::copyKey);
        }
    }

    @ParameterizedTest @EnumSource(value=KeyMode.class,names={"SESSION","PERSISTENT"})
    void replacementIsExplicitAcrossAllGeminiBindingsAndAtomicOnFailure(KeyMode mode) throws Exception {
        var gemini=gemini("fixture",ROOT,MODEL,mode);
        var legacy=new AgentSettings(connection(Protocol.RESPONSES,Authentication.BEARER,null),PROFILE,mode);
        var ollama=new AgentSettings(connection(Protocol.OLLAMA_TEXT,Authentication.NONE,null),PROFILE,KeyMode.NONE);
        var file=directory.resolve("switch.properties");
        try(var service=new AgentConfigurationService(file,protector)) {
            save(service,legacy,SecretChange.replace(KEY.toCharArray()));
            assertKeepRejected(service,file,gemini);
            save(service,gemini,SecretChange.replace(KEY.toCharArray()));
            for(var changed:List.of(legacy,ollama,gemini("other",ROOT,MODEL,mode),
                    gemini("fixture","http://127.0.0.1:14445",MODEL,mode),gemini("fixture",ROOT,MODEL+"-other",mode))) {
                assertKeepRejected(service,file,changed);
            }
            var original=service.snapshot();
            byte[] originalBytes=Files.readAllBytes(file);
            for(String invalid:List.of("key 雪","key space","key\u00A0")) {
                assertCode(INVALID_CONFIGURATION,()->save(service,gemini,SecretChange.replace(invalid.toCharArray())));
                assertTrue(original.isCurrent());
                assertArrayEquals(originalBytes,Files.readAllBytes(file));
                assertArrayEquals(KEY.toCharArray(),original.copyKey());
            }
            var equivalent=gemini("fixture","HTTP://127.0.0.1:14444",MODEL,mode);
            save(service,equivalent,SecretChange.keep());
            assertFalse(original.isCurrent());
            assertArrayEquals(KEY.toCharArray(),service.snapshot().copyKey());
            if(mode==KeyMode.SESSION) {
                assertEquals(INPUT_REQUIRED,service.reload().keyStatus());
                assertKeepRejected(service,file,legacy);
            }
            save(service,ollama,SecretChange.clear());
            assertEquals(NOT_REQUIRED,service.view().keyStatus());
            assertKeepRejected(service,file,gemini);
        }
    }

    @Test void transplantedEnvelopeCannotCrossPurposeModelNameConnectionOrRoot() throws Exception {
        var mode=KeyMode.PERSISTENT;
        var gemini=gemini("fixture",ROOT,MODEL,mode);
        var legacy=new AgentSettings(connection(Protocol.CLAUDE_MESSAGES_TEXT,Authentication.BEARER,77),PROFILE,mode);
        var file=directory.resolve("transplant.properties");
        try(var service=new AgentConfigurationService(file,protector)) {save(service,legacy,SecretChange.replace(KEY.toCharArray()));}
        var old=codec.decode(Files.readAllBytes(file));
        assertTransplantRejected(file,old,gemini);
        try(var service=new AgentConfigurationService(file,protector)) {save(service,gemini,SecretChange.replace(KEY.toCharArray()));}
        var nativeEnvelope=codec.decode(Files.readAllBytes(file));
        for(var edited:List.of(legacy,gemini("other",ROOT,MODEL,mode),
                gemini("fixture","http://127.0.0.1:14445/",MODEL,mode),gemini("fixture",ROOT,MODEL+"-other",mode)))
            assertTransplantRejected(file,nativeEnvelope,edited);
    }

    private void assertTransplantRejected(Path file,ConfigurationCodec.Stored donor,AgentSettings target) throws Exception {
        Files.write(file,codec.encode(new ConfigurationCodec.Stored(target,donor.scheme,donor.payload)));
        try(var service=new AgentConfigurationService(file,protector)) {
            assertEquals(BINDING_MISMATCH,service.view().keyStatus());
            assertCode(SECRET_BINDING_MISMATCH,service.snapshot()::copyKey);
        }
    }

    private static void assertKeepRejected(AgentConfigurationService service,Path file,AgentSettings target) throws Exception {
        var current=service.snapshot();
        byte[] bytes=Files.readAllBytes(file);
        assertCode(KEY_REPLACEMENT_REQUIRED,()->save(service,target,SecretChange.keep()));
        assertTrue(current.isCurrent());
        assertArrayEquals(bytes,Files.readAllBytes(file));
    }

    private static void assertCode(AgentConfigurationException.Code code,org.junit.jupiter.api.function.Executable action) {
        var failure=assertThrows(AgentConfigurationException.class,action);
        assertEquals(code,failure.code());
        assertFalse(failure.toString().contains(KEY));
        assertNull(failure.getCause());
    }

    private static void save(AgentConfigurationService service,AgentSettings settings,SecretChange change) {
        try(change) {service.save(service.view().revision(),settings,change);}
    }

    private static AgentSettings gemini(String id,String root,String model,KeyMode mode) {
        return new AgentSettings(new ModelConnection(id,"Synthetic",Protocol.GEMINI_TEXT,URI.create(root),model,
                Authentication.GEMINI_API_KEY,1000),PROFILE,mode);
    }

    private static ModelConnection connection(Protocol protocol,Authentication auth,Integer maxOutputTokens) {
        return new ModelConnection("fixture","Synthetic",protocol,URI.create(ROOT),MODEL,auth,1000,maxOutputTokens);
    }
}
