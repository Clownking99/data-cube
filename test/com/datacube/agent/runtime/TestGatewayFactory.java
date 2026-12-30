package com.datacube.agent.runtime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.datacube.agent.runtime.RuntimeData.Binding;

/** Explicit test-only classpath launcher for the same gateway main; never reachable from production wiring. */
public final class TestGatewayFactory implements ToolRouter.Factory {
    private final List<String> extraArguments;
    private final String mainClass;
    private final Path root;
    private final List<Path> directories = new ArrayList<>();

    public TestGatewayFactory() { this(List.of(), com.datacube.agent.gateway.GatewayMain.class.getName()); }

    TestGatewayFactory(List<String> extraArguments) { this(extraArguments, com.datacube.agent.gateway.GatewayMain.class.getName()); }

    TestGatewayFactory(List<String> extraArguments, String mainClass) {
        this.extraArguments = List.copyOf(extraArguments);
        this.mainClass = mainClass;
        this.root = Path.of(System.getProperty("java.io.tmpdir", ".")).toAbsolutePath().normalize();
    }

    static TestGatewayFactory tampering(String mode) {
        return new TestGatewayFactory(List.of("-Da24.test.mode=" + mode), TamperingGateway.class.getName());
    }

    static Path javaExecutable() {
        String name = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", name);
    }

    @Override public GatewayProcessSpec prepare(UUID runId, Binding binding) throws Exception {
        Path directory = Files.createDirectories(root.resolve("datacube-a24-" + UUID.randomUUID()));
        synchronized (directories) { directories.add(directory); }

        var arguments = new ArrayList<String>();
        arguments.add("-Djava.io.tmpdir=" + directory);
        Path argfile = directory.resolve("gateway.args");
        var lines = new ArrayList<String>();
        lines.add("-cp \"" + System.getProperty("java.class.path").replace('\\', '/') + "\"");
        // Each test starts a fresh gateway. Honor the test JVM's CPU limit on small workers.
        int processors = Runtime.getRuntime().availableProcessors();
        if (processors <= 2) {
            lines.add("-XX:ActiveProcessorCount=" + processors);
            lines.add("-XX:TieredStopAtLevel=1");
        }
        lines.addAll(extraArguments);
        Files.writeString(argfile, String.join(System.lineSeparator(), lines) + System.lineSeparator());
        arguments.add("@" + argfile);
        arguments.add(mainClass);
        return new GatewayProcessSpec(javaExecutable().toString(), arguments, directory, Map.of(), "", "", "",
                GatewayProcessSpec.Kind.TEST_CLASSPATH);
    }

    @Override public ToolRouter open(ToolRouter.OpenRequest request) throws Exception { return new McpToolRouter(request); }

    @Override public void discard(GatewayProcessSpec process) { delete(process.workingDirectory()); }

    private static void delete(Path directory) {
        if (directory == null) return;
        try (var walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { if (!Files.isSymbolicLink(path)) Files.deleteIfExists(path); } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
    }

    public List<Path> directories() { synchronized (directories) { return List.copyOf(directories); } }
}
