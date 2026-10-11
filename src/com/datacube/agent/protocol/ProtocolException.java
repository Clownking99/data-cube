package com.datacube.agent.protocol;

/** Stable classification only; never retain parser causes, model bodies, arguments or credentials. */
public final class ProtocolException extends RuntimeException {
    public enum Code { UTF8, JSON, LIMIT, INCONSISTENT, UNSUPPORTED, INCOMPLETE, STATE }
    private final Code code;
    public ProtocolException(Code code) { super("AgentProtocol[" + code + "]", null, false, false); this.code = code; }
    public Code code() { return code; }
}
