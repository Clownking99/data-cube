package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.function.UnaryOperator;

import static com.datacube.httpdebug.workspace.TemplateFile.*;

/** Local navigation only. Neither this file nor its ordering conveys approval or a service binding. */
public record TemplateNavigation(boolean recording, List<String> recent,
                                 Set<String> favorites, Map<String,String> modules) {
    private static final String FORMAT = "datacube-navigation/1";
    private static final int LIMIT = 256 * 1024;
    public static final int RECENT_LIMIT = 8;
    public static final TemplateNavigation EMPTY = new TemplateNavigation(true, List.of(), Set.of(), Map.of());

    public TemplateNavigation {
        recent = List.copyOf(recent);
        favorites = Set.copyOf(favorites);
        modules = Map.copyOf(modules);
        if ((!recording && !recent.isEmpty()) || recent.size() > RECENT_LIMIT
                || new HashSet<>(recent).size() != recent.size() || favorites.size() > 256 || modules.size() > 256) {
            throw new IllegalArgumentException("本机导航数量或最近记录有误");
        }
        for (var ids : List.of(recent,favorites,modules.keySet())) {
            for (String id : ids) if (!id.matches("[a-f0-9]{64}")) throw new IllegalArgumentException("导航标识有误");
        }
        modules.values().forEach(TemplateNavigation::checkModule);
    }

    /** Organize all versions of one interface together. Favorites and recent items refer to exact versions. */
    public static String family(ApiTemplate template) {
        return SignatureRule.sha256((template.group()+"/"+template.name()).getBytes(StandardCharsets.UTF_8));
    }

    private static void checkModule(String path) {
        String[] parts = path.split("/",-1);
        if (parts.length > 3) throw new IllegalArgumentException("业务模块最多三级，请用 / 分隔");
        for (String part : parts) ServiceBinding.checkAlias(part);
    }

    public TemplateNavigation opened(String id) {
        if (!recording) return this;
        var next = new ArrayList<>(recent);
        next.remove(id);
        next.addFirst(id);
        if (next.size() > RECENT_LIMIT) next.removeLast();
        return new TemplateNavigation(true,next,favorites,modules);
    }

    public TemplateNavigation recording(boolean enable) {
        return new TemplateNavigation(enable,enable ? recent : List.of(),favorites,modules);
    }

    public TemplateNavigation clearRecent() { return new TemplateNavigation(recording,List.of(),favorites,modules); }

    public TemplateNavigation favorite(String id,boolean value) {
        var next = new HashSet<>(favorites);
        if (value) next.add(id); else next.remove(id);
        return new TemplateNavigation(recording,recent,next,modules);
    }

    public TemplateNavigation move(String family,String path) {
        var next = new HashMap<>(modules);
        if (path.isEmpty()) next.remove(family); else next.put(family,path);
        return new TemplateNavigation(recording,recent,favorites,next);
    }

    static Path file(Path workspace) {
        return workspace.resolveSibling(workspace.getFileName()+".navigation.json").toAbsolutePath().normalize();
    }

    public static TemplateNavigation read(Path workspace) throws IOException {
        Path path = file(workspace);
        if (Files.notExists(path,LinkOption.NOFOLLOW_LINKS)) return EMPTY;
        try {
            var root = JsonMessage.parse(loadLocal(path,LIMIT),LIMIT);
            exact(root,"format","recording","recent","favorites","modules");
            if (!FORMAT.equals(value(root,"format")) || !root.get("recording").isBoolean()
                    || !root.get("modules").isArray() || root.get("modules").size() > 256) {
                throw new IllegalArgumentException();
            }
            var folders = new HashMap<String,String>();
            for (var row : root.get("modules")) {
                exact(row,"family","module");
                if (folders.put(value(row,"family"),value(row,"module")) != null) throw new IllegalArgumentException();
            }
            var favorites = list(root,"favorites");
            if (Set.copyOf(favorites).size() != favorites.size()) throw new IllegalArgumentException();
            return new TemplateNavigation(root.get("recording").asBoolean(),list(root,"recent"),Set.copyOf(favorites),folders);
        } catch (RuntimeException e) {
            throw new IOException("本机导航格式有误，保留原文件");
        }
    }

    private String encode() {
        var root = JsonMessage.JSON.createObjectNode().put("format",FORMAT).put("recording",recording);
        recent.forEach(root.putArray("recent")::add);
        favorites.stream().sorted().forEach(root.putArray("favorites")::add);
        var folders = root.putArray("modules");
        new TreeMap<>(modules).forEach((key,path) -> folders.addObject().put("family",key).put("module",path));
        return root.toString();
    }

    /** A second window may have changed a favorite or disabled history. Apply only the requested edit. */
    public static TemplateNavigation update(Path workspace, UnaryOperator<TemplateNavigation> edit) throws IOException {
        Path path = file(workspace);
        Files.createDirectories(path.getParent());
        Path lock = path.resolveSibling(path.getFileName()+".lock");
        try (var channel = FileChannel.open(lock,StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
             var held = channel.tryLock()) {
            if (held == null) throw new IOException("本机导航正由其他窗口修改");
            var before = read(workspace);
            var next = edit.apply(before);
            if (before.equals(next)) return before;
            byte[] raw = JsonMessage.utf8(next.encode(),LIMIT);
            Path temp = Files.createTempFile(path.getParent(),"navigation-",".tmp");
            try {
                Files.write(temp,raw,StandardOpenOption.TRUNCATE_EXISTING);
                Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temp); }
            return next;
        } catch (OverlappingFileLockException e) {
            throw new IOException("本机导航正由其他窗口修改");
        }
    }
}
