package com.datacube.agent.config;

import java.util.Arrays;

import static com.datacube.agent.config.AgentConfigurationException.Code.CLOSED;

/** Explicit editing intent. Owns a copy of replacement input; close wipes that copy. */
public final class SecretChange implements AutoCloseable {
    enum Kind { KEEP, REPLACE, CLEAR }
    private final Kind kind;
    private char[] replacement;
    private boolean closed;

    private SecretChange(Kind kind, char[] key) {
        this.kind = kind;
        if (key != null) { SecretEnvelope.validateKey(key); replacement = key.clone(); }
    }

    public static SecretChange keep() { return new SecretChange(Kind.KEEP, null); }
    public static SecretChange clear() { return new SecretChange(Kind.CLEAR, null); }
    public static SecretChange replace(char[] key) { SecretEnvelope.validateKey(key); return new SecretChange(Kind.REPLACE, key); }

    synchronized Kind kind() { checkOpen(); return kind; }
    synchronized char[] copyReplacement() { checkOpen(); return replacement == null ? null : replacement.clone(); }
    private void checkOpen() { if (closed) throw new AgentConfigurationException(CLOSED); }

    @Override public synchronized void close() {
        if (replacement != null) Arrays.fill(replacement, '\0');
        replacement = null; closed = true;
    }

    @Override public String toString() { return "SecretChange[redacted]"; }
}
