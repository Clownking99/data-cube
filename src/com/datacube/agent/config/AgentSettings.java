package com.datacube.agent.config;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import static com.datacube.agent.config.AgentConfigurationException.Code.INVALID_CONFIGURATION;

/** Public configuration only: no plaintext key, ciphertext, database target or execution permission. */
public record AgentSettings(ModelConnection model, AgentProfile profile, KeyMode keyMode) {
    public enum Protocol {
        RESPONSES("Responses", "/responses", "input"),
        CHAT_COMPLETIONS("Chat Completions", "/chat/completions", "messages"),
        OLLAMA_TEXT("Ollama", "/api/chat", "messages"),
        CLAUDE_MESSAGES_TEXT("Claude Messages", "/v1/messages", "messages"),
        GEMINI_TEXT("Gemini", "/v1beta/models", "contents");

        private final String displayName;
        private final String endpointSuffix;
        private final String inputField;

        Protocol(String displayName, String endpointSuffix, String inputField) {
            this.displayName = displayName;
            this.endpointSuffix = endpointSuffix;
            this.inputField = inputField;
        }

        public String displayName() { return displayName; }
        public String endpointSuffix() { return endpointSuffix; }
        public String inputField() { return inputField; }
    }
    public enum Authentication { NONE, BEARER, GEMINI_API_KEY }
    public enum KeyMode { NONE, SESSION, PERSISTENT }
    public enum SyntheticTool {
        SEARCH_CATALOG, DESCRIBE_OBJECTS, GET_METRIC_DEFINITION, PREVIEW_QUERY, GET_JOB_STATUS, PROPOSE_PREVIEW
    }

    public AgentSettings {
        if (model == null || profile == null || keyMode == null
                || (model.authentication() == Authentication.NONE && keyMode != KeyMode.NONE)) invalid();
        if ((model.protocol() == Protocol.OLLAMA_TEXT || model.protocol() == Protocol.CLAUDE_MESSAGES_TEXT
                || model.protocol() == Protocol.GEMINI_TEXT)
                && (!profile.tools().isEmpty() || profile.sendMetadata()
                || profile.sendPreview())) invalid();
        if ((model.protocol() == Protocol.CLAUDE_MESSAGES_TEXT || model.protocol() == Protocol.GEMINI_TEXT)
                && keyMode == KeyMode.NONE) invalid();
    }

    public record ModelConnection(String id, String displayName, Protocol protocol,
                                  URI baseUri, String modelName, Authentication authentication,
                                  int timeoutMs, Integer maxOutputTokens) {
        public ModelConnection(String id, String displayName, Protocol protocol, URI baseUri, String modelName,
                               Authentication authentication, int timeoutMs) {
            this(id,displayName,protocol,baseUri,modelName,authentication,timeoutMs,null);
        }
        public ModelConnection {
            identifier(id); text(displayName, 128); text(modelName, 128);
            if (protocol == null || authentication == null) invalid();
            if (protocol == Protocol.CLAUDE_MESSAGES_TEXT) {
                if (!isClaudeLoopbackOrigin(baseUri) || authentication != Authentication.BEARER
                        || maxOutputTokens == null || maxOutputTokens <= 0) invalid();
            } else if (maxOutputTokens != null) invalid();
            if (protocol == Protocol.GEMINI_TEXT) {
                if (authentication != Authentication.GEMINI_API_KEY || !isNumericLoopbackRoot(baseUri)
                        || !isGeminiModelPathSegment(modelName)) invalid();
            } else if (authentication == Authentication.GEMINI_API_KEY) invalid();
            baseUri = normalizeBaseUri(baseUri);
            if (protocol == Protocol.OLLAMA_TEXT && (authentication != Authentication.NONE || !isOllamaLoopback(baseUri))) invalid();
            range(timeoutMs, 100, 120_000);
        }
    }

    public static boolean isOllamaLoopback(URI uri) {
        return uri != null && "http".equalsIgnoreCase(uri.getScheme()) && "127.0.0.1".equals(uri.getHost());
    }

    public static boolean isClaudeLoopbackOrigin(URI uri) {
        return isNumericLoopbackRoot(uri);
    }

    private static final Pattern GEMINI_MODEL = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

    public static boolean isGeminiModelPathSegment(String model) {
        return model != null && GEMINI_MODEL.matcher(model).matches();
    }

    private static boolean isNumericLoopbackRoot(URI uri) {
        return isOllamaLoopback(uri) && (uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))
                && uri.getRawUserInfo()==null && uri.getRawQuery()==null && uri.getRawFragment()==null
                && !uri.getRawAuthority().endsWith(":")
                && (uri.getPort()==-1 || uri.getPort()>=1 && uri.getPort()<=65_535);
    }

    public record AgentProfile(String id, Set<SyntheticTool> tools, boolean sendMetadata,
                               boolean sendPreview, Budget budget) {
        public AgentProfile {
            identifier(id);
            if (tools == null || budget == null) invalid();
            for (SyntheticTool tool : tools) if (tool == null) invalid();
            tools = Set.copyOf(tools);
        }
    }

    public record Budget(int maxRows, int maxRowBytes, int maxRequestBytes, int maxResponseBytes,
                         int maxHistoryBytes, int maxToolCalls, int maxModelTurns,
                         int runTimeoutMs, int maxEstimatedTokens) {
        public Budget {
            range(maxRows, 1, 200); range(maxRowBytes, 1, 1_048_576);
            range(maxRequestBytes, 1, 1_048_576); range(maxResponseBytes, 1, 1_048_576);
            range(maxHistoryBytes, 1, 4_194_304); range(maxToolCalls, 1, 64);
            range(maxModelTurns, 1, 32); range(runTimeoutMs, 100, 300_000);
            range(maxEstimatedTokens, 1, 32_768);
        }
    }

    public static URI normalizeBaseUri(URI uri) {
        if (uri == null) return invalid();
        String input = uri.toString();
        text(input, 2_048);
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || uri.getRawAuthority().endsWith(":")) return invalid();
        scheme = scheme.toLowerCase(Locale.ROOT);
        host = host.toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) return invalid();
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65_535)) return invalid();
        boolean ipv6Loopback = host.equals("[::1]") || host.equals("[0:0:0:0:0:0:0:1]");
        boolean ipv4Loopback = host.matches("127\\.(?:0|[1-9][0-9]{0,2})\\.(?:0|[1-9][0-9]{0,2})\\.(?:0|[1-9][0-9]{0,2})");
        if (ipv4Loopback) {
            for (String octet : host.split("\\.")) if (Integer.parseInt(octet) > 255) return invalid();
        }
        if (scheme.equals("http") && !host.equals("localhost") && !ipv6Loopback && !ipv4Loopback) return invalid();
        if (ipv6Loopback) host = "[::1]";
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";
        if (hasControl(uri.getPath())) return invalid();
        if ((scheme.equals("https") && port == 443) || (scheme.equals("http") && port == 80)) port = -1;
        try {
            URI normalized=URI.create(scheme + "://" + host + (port == -1 ? "" : ":" + port) + path).normalize();
            String ascii=normalized.toASCIIString(); text(ascii,2_048);
            return URI.create(ascii);
        } catch (IllegalArgumentException failure) {
            return invalid();
        }
    }

    static void identifier(String value) {
        if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) invalid();
    }

    static void text(String value, int max) {
        if (value == null || value.isBlank() || value.length() > max || hasControl(value)
                || value.codePoints().anyMatch(c -> c >= 0xD800 && c <= 0xDFFF)) invalid();
    }

    private static boolean hasControl(String value) {
        return value != null && value.chars().anyMatch(Character::isISOControl);
    }

    private static void range(int value, int min, int max) {
        if (value < min || value > max) invalid();
    }

    private static <T> T invalid() { throw new AgentConfigurationException(INVALID_CONFIGURATION); }
}
