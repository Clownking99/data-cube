package com.datacube.agent.runtime;

import com.datacube.agent.runtime.RuntimeData.Binding;
import java.nio.file.*;
import java.util.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;

/**
 * Production launcher: only the packaged runtime image (jpackage {@code runtime/} beside {@code app/})
 * may start the gateway. A development classpath or repository build directory is never a fallback.
 */
public final class ImageGatewayFactory implements ToolRouter.Factory {
    public static final ImageGatewayFactory FACTORY = new ImageGatewayFactory();
    private static final String MODULE = "com.datacube";
    private static final String MAIN = "com.datacube.agent.gateway.GatewayMain";

    private final Path root;
    private final String executable;

    private ImageGatewayFactory() {
        this.root = Path.of(System.getProperty("java.io.tmpdir", ".")).toAbsolutePath().normalize();
        Path home = imageRuntime();
        this.executable = home == null ? null
                : home.resolve("bin").resolve(operatingSystem().contains("win") ? "java.exe" : "java").toString();
    }

    @Override public GatewayProcessSpec prepare(UUID runId, Binding binding) throws Exception {
        if (runId == null || binding == null) throw new RuntimeFailure(ARGUMENTS);
        if (executable == null || !Files.isRegularFile(Path.of(executable))) throw new RuntimeFailure(TOOL_ERROR);
        Path directory = Files.createDirectories(root.resolve("datacube-a24-" + UUID.randomUUID()));
        var arguments = List.of("-Djava.io.tmpdir=" + directory, "-m", MODULE + "/" + MAIN);
        return new GatewayProcessSpec(executable, arguments, directory, Map.of(), "", "", "",
                GatewayProcessSpec.Kind.IMAGE);
    }

    @Override public ToolRouter open(ToolRouter.OpenRequest request) throws Exception { return new McpToolRouter(request); }

    @Override public void discard(GatewayProcessSpec process) {
        if(process==null||process.workingDirectory()==null)return;
        Path directory=process.workingDirectory().toAbsolutePath().normalize();
        if(!directory.getParent().equals(root)||!directory.getFileName().toString().matches("datacube-a24-[0-9a-f-]{36}"))throw new RuntimeFailure(TOOL_ERROR);
        try{
            if(Files.exists(directory))try(var walk=Files.walk(directory)){
                for(Path path:walk.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
            if(Files.exists(directory))throw new RuntimeFailure(TOOL_ERROR);
        }catch(Exception pending){throw new RuntimeFailure(TOOL_ERROR);}
    }

    @Override public String toString() { return "ImageGatewayFactory[jpackage-image]"; }

    private static Path imageRuntime() {
        Path home;
        try { home = Path.of(System.getProperty("java.home", "")).toAbsolutePath().normalize(); }
        catch (RuntimeException invalid) { return null; }
        Path image = home.getParent();
        if (image == null || !"runtime".equals(String.valueOf(home.getFileName())) || !Files.isDirectory(image.resolve("app"))) return null;
        if (!Files.isRegularFile(home.resolve("lib").resolve("modules"))) return null;
        try (var app = Files.list(image.resolve("app"))) {
            if (app.noneMatch(entry -> entry.getFileName().toString().endsWith(".cfg"))) return null;
        } catch (Exception invalid) { return null; }
        return home;
    }

    private static String operatingSystem() { return System.getProperty("os.name", "").toLowerCase(Locale.ROOT); }
}
