package com.datacube.config;

import com.datacube.agent.config.AgentConfigurationException;
import com.datacube.agent.config.SecretProtector;

import java.util.Base64;
import java.util.Locale;

import static com.datacube.agent.config.AgentConfigurationException.Code.PROTECTION_FAILED;

/** Independent fail-closed model-key entry. Never invokes CredentialCipher or its AES fallback. */
public final class WindowsModelSecretProtector implements SecretProtector {
    @Override public String scheme() { return "windows-dpapi-v1"; }

    @Override public byte[] protect(byte[] boundPlaintext) {
        try {
            return Base64.getDecoder().decode(protector().protect(Base64.getEncoder().encodeToString(boundPlaintext)));
        } catch (RuntimeException | LinkageError failure) {
            throw new AgentConfigurationException(PROTECTION_FAILED);
        }
    }

    @Override public byte[] unprotect(byte[] protectedBytes) {
        try {
            return Base64.getDecoder().decode(protector().unprotect(Base64.getEncoder().encodeToString(protectedBytes)));
        } catch (RuntimeException | LinkageError failure) {
            throw new AgentConfigurationException(PROTECTION_FAILED);
        }
    }

    private static DpapiCredentialProtector protector() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows"))
            throw new AgentConfigurationException(PROTECTION_FAILED);
        return new DpapiCredentialProtector();
    }

    @Override public String toString() { return "WindowsModelSecretProtector[system-protected]"; }
}
