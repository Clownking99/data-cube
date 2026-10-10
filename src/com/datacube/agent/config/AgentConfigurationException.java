package com.datacube.agent.config;

/** Stable, secret-free errors. Backend messages and causes never cross this boundary. */
public final class AgentConfigurationException extends RuntimeException {
    public enum Code {
        INVALID_CONFIGURATION, CORRUPT_CONFIGURATION, UNSUPPORTED_VERSION,
        CONFIG_IO, CONFLICT, CLOSED, STALE_RUN, SECRET_UNAVAILABLE,
        PROTECTION_FAILED, SECRET_BINDING_MISMATCH, KEY_REPLACEMENT_REQUIRED,
        ATOMIC_REPLACE_UNSUPPORTED
    }

    private final Code code;

    public AgentConfigurationException(Code code) {
        super(code.name(), null, false, true);
        this.code = code;
    }

    public Code code() { return code; }
}
