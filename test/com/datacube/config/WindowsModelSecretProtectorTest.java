package com.datacube.config;

import com.datacube.agent.config.AgentConfigurationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.WINDOWS)
class WindowsModelSecretProtectorTest {
    @Test void protectsOnlyNewSyntheticBytesAndHasNoCompatibilityFallback() {
        var protector=new WindowsModelSecretProtector();
        byte[] synthetic="new-synthetic-model-binding-and-key-雪".getBytes(StandardCharsets.UTF_8);
        byte[] protectedBytes=protector.protect(synthetic);
        assertFalse(java.util.Arrays.equals(synthetic,protectedBytes));
        assertArrayEquals(synthetic,protector.unprotect(protectedBytes));
        assertEquals("windows-dpapi-v1",protector.scheme());
        var error=assertThrows(AgentConfigurationException.class,() -> protector.unprotect("synthetic-damaged-ciphertext".getBytes(StandardCharsets.UTF_8)));
        assertNull(error.getCause()); assertFalse(error.toString().contains("synthetic-damaged-ciphertext"));
    }
}
