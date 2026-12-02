package com.datacube.agent.config;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static com.datacube.agent.config.AgentConfigurationException.Code.*;
import static com.datacube.agent.config.AgentSettings.*;
import static org.junit.jupiter.api.Assertions.*;

class OllamaConfigurationTest {
    @TempDir Path directory;
    private static final Budget BUDGET=new Budget(20,512,4096,8192,16384,8,4,10000,512);
    private static final AgentProfile TEXT_PROFILE=new AgentProfile("text",Set.of(),false,false,BUDGET);
    private static final SecretProtector UNUSED_PROTECTOR=new SecretProtector() {
        @Override public String scheme() { throw new AssertionError("Ollama requires no secret backend"); }
        @Override public byte[] protect(byte[] bytes) { throw new AssertionError("Ollama requires no secret backend"); }
        @Override public byte[] unprotect(byte[] bytes) { throw new AssertionError("Ollama requires no secret backend"); }
    };

    @Test void savesAndLoadsNativeProtocolWithoutTouchingSecretBackend() throws Exception {
        var file=directory.resolve("agent.properties");
        var desired=settings();
        try (var service=new AgentConfigurationService(file,UNUSED_PROTECTOR); var change=SecretChange.keep()) {
            var saved=service.save(service.view().revision(),desired,change);
            assertEquals(AgentConfigurationService.KeyStatus.NOT_REQUIRED,saved.keyStatus());
            var revision=saved.revision();
            try (var replacement=SecretChange.replace("synthetic".toCharArray())) {
                assertEquals(INVALID_CONFIGURATION,assertThrows(AgentConfigurationException.class,
                        ()->service.save(revision,desired,replacement)).code());
            }
            assertEquals(saved,service.view());
        }
        var properties=read(file);
        assertEquals("OLLAMA_TEXT",properties.getProperty("model.protocol"));
        assertEquals("",properties.getProperty("secret.payload"));
        try (var reopened=new AgentConfigurationService(file,UNUSED_PROTECTOR)) {
            assertEquals(desired,reopened.snapshot().settings());
            assertEquals(4,reopened.snapshot().settings().profile().budget().maxModelTurns());
            assertEquals(SECRET_UNAVAILABLE,assertThrows(AgentConfigurationException.class,reopened.snapshot()::copyKey).code());
        }
    }

    @ParameterizedTest @CsvSource({
            "model.baseUri,http://localhost:11434/", "model.baseUri,http://127.0.0.2:11434/",
            "model.baseUri,http://[::1]:11434/", "model.baseUri,https://127.0.0.1:11434/",
            "model.baseUri,https://example.invalid/", "model.baseUri,http://user@127.0.0.1:11434/",
            "model.authentication,BEARER", "secret.mode,SESSION", "secret.mode,PERSISTENT",
            "secret.payload,AQID", "profile.tools,SEARCH_CATALOG", "profile.sendMetadata,true", "profile.sendPreview,true"
    })
    void rejectsUnsupportedPersistedCapabilitiesBeforeOpeningSecrets(String property,String value) throws Exception {
        var file=directory.resolve("agent.properties");
        try (var service=new AgentConfigurationService(file,UNUSED_PROTECTOR); var change=SecretChange.keep()) {
            service.save(service.view().revision(),settings(),change);
        }
        var properties=read(file);
        assertNotEquals(value,properties.setProperty(property,value));
        try (var writer=Files.newBufferedWriter(file)) { properties.store(writer,null); }
        assertEquals(CORRUPT_CONFIGURATION,assertThrows(AgentConfigurationException.class,
                ()->new AgentConfigurationService(file,UNUSED_PROTECTOR)).code());
    }

    private static Properties read(Path file) throws Exception {
        var properties=new Properties();
        try (var reader=Files.newBufferedReader(file)) { properties.load(reader); }
        return properties;
    }

    private static AgentSettings settings() {
        return new AgentSettings(new ModelConnection("ollama","合成模型",Protocol.OLLAMA_TEXT,
                URI.create("http://127.0.0.1:11434/"),"fixture:tag",Authentication.NONE,10000),TEXT_PROFILE,KeyMode.NONE);
    }
}
