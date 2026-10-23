package com.datacube.agent.runtime;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Host-generated child launch description. Never model input; toString redacts bridge credentials. */
public record GatewayProcessSpec(String javaExecutable, List<String> arguments, Path workingDirectory,
                                 Map<String, String> environment, String bridgeUrl, String runId,
                                 String token, Kind kind) {
    public enum Kind { IMAGE, TEST_CLASSPATH }

    public GatewayProcessSpec {
        if (javaExecutable == null || arguments == null || workingDirectory == null || environment == null
                || bridgeUrl == null || runId == null || token == null || kind == null) throw new RuntimeFailure(RuntimeFailure.Code.ARGUMENTS);
        arguments = List.copyOf(arguments);
        environment = Map.copyOf(environment);
    }

    public static GatewayProcessSpec none() {
        return new GatewayProcessSpec("", List.of(), Path.of("."), Map.of(), "", "", "", Kind.TEST_CLASSPATH);
    }

    public boolean isNone() { return javaExecutable.isEmpty() && arguments.isEmpty() && token.isEmpty(); }

    public GatewayProcessSpec withBridge(String url, String run, String secret, Map<String, String> additions) {
        var env = new java.util.LinkedHashMap<>(environment);
        env.putAll(additions);
        env.put("A24_BRIDGE_URL", url);
        env.put("A24_BRIDGE_TOKEN", secret);
        env.put("A24_RUN_ID", run);
        return new GatewayProcessSpec(javaExecutable, arguments, workingDirectory, env, url, run, secret, kind);
    }

    @Override public String toString() {
        return "GatewayProcessSpec[" + kind + ",bridge=redacted,run=" + (runId.isEmpty() ? "none" : runId) + "]";
    }
}
