package com.datacube.agent.config;

/** System protection seam. Implementations must not log inputs; callers discard backend exceptions. */
public interface SecretProtector {
    String scheme();
    byte[] protect(byte[] boundPlaintext) throws Exception;
    byte[] unprotect(byte[] protectedBytes) throws Exception;
}
