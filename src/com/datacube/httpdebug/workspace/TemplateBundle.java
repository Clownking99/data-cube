package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.SignatureRule;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

import static com.datacube.httpdebug.workspace.TemplateFile.*;

/** A single local JSON document. No archive paths, references, sites, keys or executable operations. */
public final class TemplateBundle {
    private static final String FORMAT = "datacube-api-bundle/1";
    public static final int LIMIT = 2 << 20;
    public static final int MAX_ITEMS = 16;

    public enum Status {
        NEW("新增"), SAME("已有"), CONFLICT("同版本冲突");
        private final String label;
        Status(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    /** A vector may only originate from an explicitly supplied, matching public fixture file. */
    public static final class Item {
        private final ApiTemplate template;
        private final String publicJson;
        private final PublicVector vector;

        public Item(ApiTemplate template,String fixture) {
            this.template = Objects.requireNonNull(template);
            TemplateFile.write(template);
            if (fixture == null) {
                publicJson = null;
                vector = null;
            } else {
                vector = PublicVector.read(template,fixture);
                if (vector.expectedInput().isBlank()) {
                    throw new IllegalArgumentException("公开对照须含预期签名原文，请勿附上空白格式");
                }
                publicJson = JsonMessage.parse(fixture,PublicVector.LIMIT).toPrettyString();
                JsonMessage.utf8(publicJson,PublicVector.LIMIT);
            }
        }

        public ApiTemplate template() { return template; }
        public String publicJson() { return publicJson; }
        public PublicVector vector() { return vector; }

        public Status status(ApiWorkspace.Snapshot snapshot) {
            for (var saved : snapshot.templates()) {
                if (saved.key().equals(template.key())) return saved.equals(template) ? Status.SAME : Status.CONFLICT;
            }
            return Status.NEW;
        }

        @Override public String toString() { return template.label()+(vector == null ? "" : " · 附对照"); }
    }

    private final List<Item> items;
    private final String content;

    public TemplateBundle(List<Item> items) {
        if (items.isEmpty() || items.size() > MAX_ITEMS) throw new IllegalArgumentException("每个联调包可包含 1 至 "+MAX_ITEMS+" 个版本");
        this.items = List.copyOf(items);
        var keys = new HashSet<String>();
        var entries = JsonMessage.JSON.createArrayNode();
        int bytes = 0;
        for (Item item : items) {
            if (!keys.add(item.template.key())) throw new IllegalArgumentException("联调包包含重复模板版本");
            var row = entries.addObject();
            row.set("template",document(item.template));
            if (item.publicJson == null) row.putNull("vector");
            else row.set("vector",JsonMessage.parse(item.publicJson,PublicVector.LIMIT));
            bytes += JsonMessage.utf8(row.toString(),LIMIT).length;
            if (bytes > LIMIT) throw new IllegalArgumentException("联调包超出 2 MiB，请分开交付");
        }
        var root = JsonMessage.JSON.createObjectNode().put("format",FORMAT);
        root.set("items",entries);
        root.put("itemsSha256",SignatureRule.sha256(JsonMessage.utf8(entries.toString(),LIMIT)));
        content = root.toPrettyString();
        JsonMessage.utf8(content,LIMIT);
    }

    public List<Item> items() { return items; }
    public String content() { return content; }
    public String sha256() { return SignatureRule.sha256(JsonMessage.utf8(content,LIMIT)); }
    public void saveNew(Path file) throws IOException { TemplateFile.saveNew(file,content,LIMIT); }

    public static TemplateBundle read(String text) {
        var root = JsonMessage.parse(text,LIMIT);
        try {
            exact(root,"format","items","itemsSha256");
            var entries = root.get("items");
            if (!FORMAT.equals(value(root,"format")) || !entries.isArray() || entries.isEmpty()
                    || entries.size() > MAX_ITEMS) throw new IllegalArgumentException();
            String hash = SignatureRule.sha256(JsonMessage.utf8(entries.toString(),LIMIT));
            if (!hash.equals(value(root,"itemsSha256"))) throw new IllegalArgumentException();
            var items = new ArrayList<Item>();
            for (JsonNode row : entries) {
                exact(row,"template","vector");
                var vector = row.get("vector");
                items.add(new Item(TemplateFile.parse(row.get("template")),vector.isNull() ? null : vector.toString()));
            }
            return new TemplateBundle(items);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("联调包格式、校验值、模板版本或公开对照有误，未导入");
        }
    }

    public static boolean isBundle(String text) {
        var format = JsonMessage.parse(text,LIMIT).get("format");
        return format != null && format.isString() && FORMAT.equals(format.asString());
    }

    public static PublicVector readVector(ApiTemplate template,String text) {
        if (!isBundle(text)) return PublicVector.read(template,text);
        for (var item : read(text).items()) {
            if (item.template.equals(template) && item.vector != null) return item.vector;
        }
        throw new IllegalArgumentException("联调包中没有与当前模板完全匹配的公开对照");
    }
}
