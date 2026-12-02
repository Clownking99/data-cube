package com.datacube.agent.config;

import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumSet;
import java.util.Properties;
import java.util.Set;
import java.util.stream.Collectors;

import static com.datacube.agent.config.AgentConfigurationException.Code.*;
import static com.datacube.agent.config.AgentSettings.*;

/** Strict UTF-8 Properties v1; duplicate detection occurs after JDK escape/continuation parsing. */
final class ConfigurationCodec {
    static final int MAX_FILE_BYTES = 65_536;
    private static final String CLAUDE_OUTPUT_CAP = "model.maxOutputTokens";
    private static final Set<String> KEYS = Set.of("format.version", "model.id", "model.displayName",
            "model.protocol", "model.baseUri", "model.name", "model.authentication", "model.timeoutMs",
            "profile.id", "profile.tools", "profile.sendMetadata", "profile.sendPreview",
            "budget.rows", "budget.rowBytes", "budget.requestBytes", "budget.responseBytes",
            "budget.historyBytes", "budget.toolCalls", "budget.modelTurns", "budget.runTimeoutMs",
            "budget.estimatedTokens", "secret.mode", "secret.scheme", "secret.payload");

    static final class Stored {
        final AgentSettings settings;
        final String scheme;
        final byte[] payload;

        Stored(AgentSettings settings, String scheme, byte[] payload) {
            this.settings = settings; this.scheme = scheme; this.payload = payload.clone();
        }

        @Override public String toString() { return "StoredConfiguration[secret-redacted]"; }
    }

    byte[] encode(Stored stored) {
        try {
            validateSecret(stored.settings, stored.scheme, stored.payload);
            var p = new Properties();
            var s = stored.settings; var m = s.model(); var a = s.profile(); var b = a.budget();
            p.setProperty("format.version", "1");
            p.setProperty("model.id", m.id()); p.setProperty("model.displayName", m.displayName());
            p.setProperty("model.protocol", m.protocol().name()); p.setProperty("model.baseUri", m.baseUri().toASCIIString());
            p.setProperty("model.name", m.modelName()); p.setProperty("model.authentication", m.authentication().name());
            p.setProperty("model.timeoutMs", Integer.toString(m.timeoutMs()));
            if (m.protocol()==Protocol.CLAUDE_MESSAGES_TEXT) p.setProperty(CLAUDE_OUTPUT_CAP,Integer.toString(m.maxOutputTokens()));
            p.setProperty("profile.id", a.id());
            p.setProperty("profile.tools", a.tools().stream().sorted().map(Enum::name).collect(Collectors.joining(",")));
            p.setProperty("profile.sendMetadata", Boolean.toString(a.sendMetadata()));
            p.setProperty("profile.sendPreview", Boolean.toString(a.sendPreview()));
            p.setProperty("budget.rows", Integer.toString(b.maxRows())); p.setProperty("budget.rowBytes", Integer.toString(b.maxRowBytes()));
            p.setProperty("budget.requestBytes", Integer.toString(b.maxRequestBytes())); p.setProperty("budget.responseBytes", Integer.toString(b.maxResponseBytes()));
            p.setProperty("budget.historyBytes", Integer.toString(b.maxHistoryBytes())); p.setProperty("budget.toolCalls", Integer.toString(b.maxToolCalls()));
            p.setProperty("budget.modelTurns", Integer.toString(b.maxModelTurns())); p.setProperty("budget.runTimeoutMs", Integer.toString(b.runTimeoutMs()));
            p.setProperty("budget.estimatedTokens", Integer.toString(b.maxEstimatedTokens()));
            p.setProperty("secret.mode", s.keyMode().name()); p.setProperty("secret.scheme", stored.scheme);
            p.setProperty("secret.payload", Base64.getEncoder().encodeToString(stored.payload));
            var writer = new StringWriter(); p.store(writer, "DataCube Agent configuration v1");
            byte[] result = writer.toString().getBytes(StandardCharsets.UTF_8);
            if (result.length > MAX_FILE_BYTES) throw new AgentConfigurationException(INVALID_CONFIGURATION);
            return result;
        } catch (AgentConfigurationException safe) { throw safe; }
        catch (Exception failure) { throw new AgentConfigurationException(INVALID_CONFIGURATION); }
    }

    Stored decode(byte[] bytes) {
        try {
            if (bytes.length > MAX_FILE_BYTES) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
            var p = new UniqueProperties();
            p.load(new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)));
            if (!p.stringPropertyNames().containsAll(KEYS)) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
            if (!"1".equals(p.getProperty("format.version"))) throw new AgentConfigurationException(UNSUPPORTED_VERSION);
            var protocol=Protocol.valueOf(p.getProperty("model.protocol"));
            boolean claude=protocol==Protocol.CLAUDE_MESSAGES_TEXT;
            if (claude!=p.containsKey(CLAUDE_OUTPUT_CAP)) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
            Integer maxOutputTokens=null;
            if (claude) {
                String rawCap=p.getProperty(CLAUDE_OUTPUT_CAP);
                if (!rawCap.matches("[1-9][0-9]{0,9}")) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
                maxOutputTokens=Integer.valueOf(rawCap);
            }
            var model = new ModelConnection(p.getProperty("model.id"), p.getProperty("model.displayName"),
                    protocol, URI.create(p.getProperty("model.baseUri")), p.getProperty("model.name"),
                    Authentication.valueOf(p.getProperty("model.authentication")), number(p,"model.timeoutMs"),maxOutputTokens);
            var tools = EnumSet.noneOf(SyntheticTool.class);
            String toolNames=p.getProperty("profile.tools");
            if (!toolNames.isEmpty()) {
                for (String name : toolNames.split(",", -1))
                    if (!tools.add(SyntheticTool.valueOf(name))) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
            }
            var budget = new Budget(number(p,"budget.rows"),number(p,"budget.rowBytes"),number(p,"budget.requestBytes"),
                    number(p,"budget.responseBytes"),number(p,"budget.historyBytes"),number(p,"budget.toolCalls"),
                    number(p,"budget.modelTurns"),number(p,"budget.runTimeoutMs"),number(p,"budget.estimatedTokens"));
            var settings = new AgentSettings(model, new AgentProfile(p.getProperty("profile.id"),tools,
                    bool(p,"profile.sendMetadata"),bool(p,"profile.sendPreview"),budget),KeyMode.valueOf(p.getProperty("secret.mode")));
            byte[] payload = Base64.getDecoder().decode(p.getProperty("secret.payload"));
            if (!Base64.getEncoder().encodeToString(payload).equals(p.getProperty("secret.payload")))
                throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
            validateSecret(settings,p.getProperty("secret.scheme"),payload);
            return new Stored(settings,p.getProperty("secret.scheme"),payload);
        } catch (AgentConfigurationException safe) {
            if (safe.code() == UNSUPPORTED_VERSION) throw safe;
            throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
        } catch (Exception failure) { throw new AgentConfigurationException(CORRUPT_CONFIGURATION); }
    }

    private static void validateSecret(AgentSettings settings, String scheme, byte[] payload) {
        if (settings.keyMode() == KeyMode.PERSISTENT) {
            if (!scheme.matches("[a-z][a-z0-9-]{0,63}") || payload.length == 0 || payload.length > SecretEnvelope.MAX_PROTECTED_BYTES)
                throw new AgentConfigurationException(INVALID_CONFIGURATION);
        } else if (!scheme.isEmpty() || payload.length != 0) throw new AgentConfigurationException(INVALID_CONFIGURATION);
    }

    private static int number(Properties p, String key) {
        String value = p.getProperty(key);
        if (!value.matches("[0-9]{1,9}")) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
        return Integer.parseInt(value);
    }

    private static boolean bool(Properties p, String key) {
        String value = p.getProperty(key);
        if (!value.equals("true") && !value.equals("false")) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
        return Boolean.parseBoolean(value);
    }

    private static final class UniqueProperties extends Properties {
        private static final long serialVersionUID = 1L;
        @Override public synchronized Object put(Object key, Object value) {
            if (containsKey(key) || (!KEYS.contains(key) && !CLAUDE_OUTPUT_CAP.equals(key)) || ((String)value).length() > MAX_FILE_BYTES)
                throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
            return super.put(key,value);
        }
    }
}
