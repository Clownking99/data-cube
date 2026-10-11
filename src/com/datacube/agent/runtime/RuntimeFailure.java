package com.datacube.agent.runtime;

/** Stable classifications only. Arbitrary server/tool exceptions never become diagnostic causes. */
public final class RuntimeFailure extends RuntimeException {
    public enum Code { CLOSED, BUSY, CONFIG_CHANGED, SCOPE_CHANGED, CANCELLED, TIMEOUT, REQUEST_LIMIT,
        RESPONSE_LIMIT, HISTORY_LIMIT, ENVELOPE_LIMIT, ROW_LIMIT, CALL_LIMIT, ROUND_LIMIT, TOKEN_LIMIT,
        EVENT_BACKPRESSURE, AUTHORIZATION, ARGUMENTS, REPLAY, SOURCE, TOOL_ERROR, AUTHENTICATION,
        RATE_LIMIT, SERVER, REDIRECT, HTTP_STATUS, CONTENT_TYPE, CONTENT_ENCODING, NETWORK, PROTOCOL, INCOMPLETE,
        CONVERSATION_LIMIT, EVIDENCE_LIMIT, CONTINUATION }
    private final Code code;
    public RuntimeFailure(Code code) { super("AgentRuntime["+code+"]",null,false,false); this.code=code; }
    public Code code() { return code; }
    public boolean retryable() { return code==Code.RATE_LIMIT || code==Code.SERVER || code==Code.TIMEOUT || code==Code.NETWORK; }
}
