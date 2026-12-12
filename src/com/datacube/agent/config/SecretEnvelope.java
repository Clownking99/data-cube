package com.datacube.agent.config;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static com.datacube.agent.config.AgentConfigurationException.Code.*;

final class SecretEnvelope {
    static final int MAX_PROTECTED_BYTES = 32_768;
    private static final String PURPOSE = "datacube-agent-model-key/v1";
    private static final String CLAUDE_PURPOSE = "datacube-agent-claude-messages-text-key/v1";
    private static final String GEMINI_PURPOSE = "datacube-agent-gemini-text-key/v1";

    static String purpose(AgentSettings settings) {
        return switch(settings.model().protocol()) {
            case RESPONSES, CHAT_COMPLETIONS, OLLAMA_TEXT -> PURPOSE;
            case CLAUDE_MESSAGES_TEXT -> CLAUDE_PURPOSE;
            case GEMINI_TEXT -> GEMINI_PURPOSE;
        };
    }

    static void validateKey(char[] key) {
        if (key == null || key.length == 0 || key.length > 4_096) throw new AgentConfigurationException(INVALID_CONFIGURATION);
        for (int i = 0; i < key.length; i++) {
            char c = key[i];
            if (Character.isISOControl(c)) throw new AgentConfigurationException(INVALID_CONFIGURATION);
            if (Character.isHighSurrogate(c)) {
                if (++i == key.length || !Character.isLowSurrogate(key[i])) throw new AgentConfigurationException(INVALID_CONFIGURATION);
            } else if (Character.isLowSurrogate(c)) throw new AgentConfigurationException(INVALID_CONFIGURATION);
        }
    }

    static byte[] encode(AgentSettings settings, char[] key) {
        validateKey(settings, key);
        ByteBuffer utf8 = null;
        try {
            utf8 = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(key));
            var bytes = new ByteArrayOutputStream();
            var out = new DataOutputStream(bytes);
            out.writeUTF(purpose(settings)); out.writeUTF(settings.model().id());
            out.writeUTF(settings.model().baseUri().toASCIIString());
            if (gemini(settings)) out.writeUTF(settings.model().modelName());
            out.writeInt(utf8.remaining()); out.write(utf8.array(), utf8.position(), utf8.remaining());
            out.flush(); return bytes.toByteArray();
        } catch (Exception failure) {
            throw new AgentConfigurationException(PROTECTION_FAILED);
        } finally {
            if (utf8 != null && utf8.hasArray()) Arrays.fill(utf8.array(), (byte) 0);
        }
    }

    static char[] decode(AgentSettings settings, byte[] plain) {
        byte[] keyBytes = null;
        CharBuffer chars = null;
        try {
            if (plain == null || plain.length > MAX_PROTECTED_BYTES) throw new AgentConfigurationException(PROTECTION_FAILED);
            var in = new DataInputStream(new ByteArrayInputStream(plain));
            if (!purpose(settings).equals(in.readUTF()) || !settings.model().id().equals(in.readUTF())
                    || !settings.model().baseUri().toASCIIString().equals(in.readUTF())
                    || gemini(settings) && !settings.model().modelName().equals(in.readUTF()))
                throw new AgentConfigurationException(SECRET_BINDING_MISMATCH);
            int length = in.readInt();
            if (length < 1 || length > 16_384) throw new AgentConfigurationException(PROTECTION_FAILED);
            keyBytes = in.readNBytes(length);
            if (keyBytes.length != length || in.read() != -1) throw new AgentConfigurationException(PROTECTION_FAILED);
            chars = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(keyBytes));
            char[] key = new char[chars.remaining()]; chars.get(key);
            try { validateKey(settings, key); return key; }
            catch (RuntimeException failure) { Arrays.fill(key, '\0'); throw failure; }
        } catch (AgentConfigurationException safe) {
            throw safe;
        } catch (Exception failure) {
            throw new AgentConfigurationException(PROTECTION_FAILED);
        } finally {
            if (keyBytes != null) Arrays.fill(keyBytes, (byte) 0);
            if (chars != null && chars.hasArray()) Arrays.fill(chars.array(), '\0');
        }
    }

    static void validateKey(AgentSettings settings, char[] key) {
        validateKey(key);
        if (gemini(settings)) for (char c : key) {
            if (c < 33 || c > 126) throw new AgentConfigurationException(INVALID_CONFIGURATION);
        }
    }

    static boolean gemini(AgentSettings settings) {
        return settings != null && settings.model().protocol() == AgentSettings.Protocol.GEMINI_TEXT;
    }
}
