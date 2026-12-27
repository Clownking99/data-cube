package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.workspace.TemplateFile;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Path;
import java.util.*;

/** Local, bounded diagnostics. Never display a raw log line or values from configuration files. */
public final class LocalEvidence {
    private static final int MAX_HITS = 200;

    private LocalEvidence() {}

    public static String trace(Path file, String id) throws IOException {
        return LogTimeline.find(file,id,null).details();
    }

    public static String compare(Path first, Path second) throws IOException {
        return changes(first,second).details();
    }

    public record Comparison(int count, String details) {}

    public static Comparison changes(Path first, Path second) throws IOException {
        Map<String,String> a = read(first), b = read(second);
        var paths = new TreeSet<>(a.keySet());
        paths.addAll(b.keySet());
        int changed = 0;
        var details = new StringBuilder();
        for (var path : paths) {
            if (Objects.equals(a.get(path),b.get(path))) continue;
            changed++;
            if (changed > MAX_HITS) continue;
            details.append(!a.containsKey(path) ? "新增  " : !b.containsKey(path) ? "移除  " : "变化  ")
                    .append(path).append('\n');
        }
        return new Comparison(changed,"差异 " + changed + " 项" + (changed > MAX_HITS ? "（只列前 200 项）" : "")
                + " · 仅显示配置项名称，不显示值\n" + details);
    }

    private static Map<String,String> read(Path file) throws IOException {
        String raw = TemplateFile.loadLocal(file,JsonMessage.REQUEST_BYTES);
        Map<String,String> fields = new LinkedHashMap<>();
        if (file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".properties")) {
            Properties properties = new Properties() {
                @Override public synchronized Object put(Object key,Object value) {
                    if (containsKey(key)) throw new IllegalArgumentException("属性文件中有重复字段");
                    return super.put(key,value);
                }
            };
            try { properties.load(new StringReader(raw)); }
            catch (IllegalArgumentException e) { throw new IllegalArgumentException("属性文件格式错误或存在重复字段"); }
            for (var key : properties.stringPropertyNames()) {
                checkName(key);
                fields.put(key, properties.getProperty(key));
            }
        } else {
            flatten(JsonMessage.parse(raw),"",fields);
        }
        return fields;
    }

    private static void checkName(String name) {
        if (!name.matches("[\\p{L}_][\\p{L}\\p{N}_.\\[\\]-]{0,95}")) {
            throw new IllegalArgumentException("配置项名称超限或包含不适合显示的动态内容");
        }
    }

    private static void flatten(JsonNode node, String prefix, Map<String,String> result) {
        if (prefix.length() > 512 || result.size() >= 10000) throw new IllegalArgumentException("配置文件结构超出上限");
        if (node.isObject()) {
            result.put(prefix,"{}");
            for (var e : node.properties()) {
                checkName(e.getKey());
                flatten(e.getValue(),prefix+"/"+e.getKey(),result);
            }
        } else if (node.isArray()) {
            result.put(prefix,"[]");
            int index = 0;
            for (JsonNode child : node) flatten(child,prefix+"/"+index++,result);
        } else result.put(prefix,node.toString());
    }
}
