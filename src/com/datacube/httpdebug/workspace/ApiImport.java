package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.DraftFields;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestMethod;
import com.datacube.httpdebug.workspace.RequestCollections.Entry;
import com.datacube.httpdebug.workspace.RequestCollections.Group;
import tools.jackson.databind.JsonNode;

import java.util.*;
import java.util.function.Consumer;

/** Local inspection only. An imported definition can never select an environment, authorize a dispatch or update a scenario. */
public record ApiImport(String format, String title, List<Row> rows, List<String> notices) {
    public static final int LIMIT=4<<20;
    public static final int MAX_OPERATIONS=256;
    public record Options(boolean values,boolean prefix,boolean optional) {
        public static final Options DEFAULT=new Options(false,true,true);
    }
    public record Row(int number,String folder,String method,String name,Entry entry,List<String> notices) {
        public Row { notices=List.copyOf(notices); }
        public boolean supported() { return entry!=null; }
        public String path() { return entry==null?"":entry.draft().target().split("\\?",2)[0]; }
        @Override public String toString() { return method+"   "+name; }
    }
    public record Plan(RequestCollections book,Group group,List<Entry> added,boolean append,int renamed) {
        public Plan { added=List.copyOf(added); }
        @Override public String toString() { return "待导入 "+added.size()+" 个请求"; }
    }
    public ApiImport {
        rows=List.copyOf(rows);
        notices=List.copyOf(notices);
        if (rows.isEmpty()) throw new IllegalArgumentException("没有发现可列出的 HTTP 接口，请核对 paths、item 或 log.entries");
    }
    public static ApiImport parse(String source,Options options) {
        JsonMessage.utf8(source,LIMIT);
        var builder=new Builder(options);
        var start=source.startsWith("\uFEFF")?source.substring(1).stripLeading():source.stripLeading();
        if (start.startsWith("curl ") || start.startsWith("curl.exe ") || start.startsWith("curl\t") || start.startsWith("curl.exe\t")) {
            return CurlRequestReader.parse(start,builder);
        }
        var doc=ApiDocument.read(source);
        if (!doc.isObject()) throw new IllegalArgumentException("请选择 OpenAPI、Swagger、Postman 集合、HAR 文档或粘贴 cURL 命令");
        String version=text(doc,"openapi");
        String schema=text(doc.path("info"),"schema");
        boolean swagger="2.0".equals(text(doc,"swagger"));
        if (List.of(doc.has("openapi"),doc.has("swagger"),doc.has("item"),doc.has("log")).stream().filter(Boolean::booleanValue).count()!=1) {
            throw new IllegalArgumentException("无法确定文档类型，请使用 OpenAPI 3.x、Swagger 2.0、Postman Collection 2.x 或 HAR 1.2");
        }
        if (doc.has("log")) return new HarReader(builder).read(doc.path("log"));
        if (version.matches("3\\.[012]\\.\\d{1,4}") || swagger) {
            new OpenApiReader(doc,swagger,builder).read();
            return builder.finish(swagger?"Swagger 2.0":"OpenAPI "+version,text(doc.path("info"),"title"));
        }
        if (doc.path("item").isArray() && schema.matches("https?://schema\\.(?:get)?postman\\.com/(?:json/)?collection/(?:json/)?v2\\.[01]\\.0/(?:draft-0[47]/)?collection\\.json")) {
            new PostmanReader(builder).read(doc);
            return builder.finish(schema.contains("v2.1.")?"Postman 2.1":"Postman 2.0",text(doc.path("info"),"name"));
        }
        throw new IllegalArgumentException("请核对 OpenAPI 3.0 至 3.2、Swagger 2.0 版本或 Postman Collection v2.0 / v2.1 的 info.schema");
    }

    /** Preserve document order even after filtering. An existing collection is only appended to. */
    public Plan plan(RequestCollections current,String destination,Set<Integer> selected) {
        ServiceBinding.checkAlias(destination);
        Group old=current.groups().stream().filter(group -> group.name().equalsIgnoreCase(destination)).findFirst().orElse(null);
        var entries=new ArrayList<Entry>();
        if (old!=null) entries.addAll(old.requests());
        var used=new HashSet<String>();
        entries.forEach(e -> used.add(e.name().toLowerCase(Locale.ROOT)));
        var added=new ArrayList<Entry>();
        int collisions=0;
        for (var row:rows) {
            if (!selected.contains(row.number())) continue;
            if (!row.supported()) throw new IllegalArgumentException("请取消选择不能转换的接口");
            String name=row.name();
            for (int n=2;!used.add(name.toLowerCase(Locale.ROOT));n++) {
                String tail=" ("+n+")";
                name=shorten(row.name(),48-tail.length())+tail;
            }
            var entry=row.entry();
            if (!name.equals(row.name())) { entry=entry.rename(name);collisions++; }
            entries.add(entry);
            added.add(entry);
        }
        if (added.isEmpty() || added.size()!=selected.size()) throw new IllegalArgumentException("请重新选择要保存的接口");
        var next=old==null?new Group(destination,entries,List.of()):new Group(old.name(),entries,old.scenarios());
        return new Plan(current.group(old,next),next,added,old!=null,collisions);
    }

    static String text(JsonNode node,String key) {
        var child=node.path(key);
        return child.isString()?child.asString():"";
    }
    static String field(JsonNode node) { return node.isString()?node.asString():node.isMissingNode()||node.isNull()?"":node.toString(); }
    static boolean enabled(JsonNode row) { return !row.path("disabled").asBoolean(false); }

    private static String shorten(String value,int size) {
        int index=value.offsetByCodePoints(0,Math.min(size,value.codePointCount(0,value.length())));
        return value.substring(0,index).stripTrailing();
    }
    static String alias(String value,String fallback) {
        if (value.isBlank() || value.length()>1024) return fallback;
        try { DraftFields.review(value); }
        catch (IllegalArgumentException ignored) { return fallback; }
        String simplified=value.replaceAll("[^\\p{L}\\p{N}._()（）-]++"," ").replaceFirst("^[^\\p{L}\\p{N}]++","").strip();
        return simplified.isBlank()?fallback:shorten(simplified,48);
    }

    private static final class Limit extends IllegalArgumentException {
        Limit() { super("文档引用展开量过大，请拆分文档"); }
    }

    static final class Problem extends IllegalArgumentException {
        Problem(String message) { super(message); }
    }

    static final class Builder {
        final Options options;
        private final List<Row> rows=new ArrayList<>();
        final Set<String> notices=new LinkedHashSet<>();
        private int remaining=120_000;
        private long bytes=6L<<20;
        private long expanded=12L<<20;

        Builder(Options options) { this.options=Objects.requireNonNull(options); }

        void work() { charge(0); }
        void charge(int size) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            expanded-=size;
            if (--remaining<0 || expanded<0) throw new Limit();
        }

        void unavailable(String path) {
            work();
            checkSize();
            rows.add(new Row(rows.size()+1,"未分组","—",alias(path,"无法识别的路径"),null,
                    List.of("路径定义无法在当前文档内解析，未读取外部文件")));
        }

        private void checkSize() {
            if (rows.size()>=MAX_OPERATIONS) throw new IllegalArgumentException("一次最多读取 256 个接口，请拆分文档");
        }

        void operation(String folder,String name,String verb,Consumer<ImportDraft> build) {
            work();
            checkSize();
            int number=rows.size()+1;
            String title=alias(name,"接口 "+number);
            String method=verb.length()<=10?verb.toUpperCase(Locale.ROOT):"";
            if (!method.matches("[A-Z]++")) method="未知";
            var draft=new ImportDraft(this,method);
            Entry entry=null;
            try {
                if (!RequestMethod.NAMES.contains(method)) throw new Problem("暂不支持此 HTTP 方法");
                build.accept(draft);
                entry=new Entry(title,draft.finish());
            } catch (Limit over) {
                throw over;
            } catch (Problem unsupported) {
                draft.notes.add(unsupported.getMessage());
            } catch (IllegalArgumentException | tools.jackson.core.JacksonException invalid) {
                draft.notes.add("请求参数、鉴权、正文或变量超出支持范围，请手动核对原文");
            }
            if (entry!=null) {
                bytes-=entry.draft().overview().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                if (bytes<0) throw new IllegalArgumentException("展开的接口内容过大，请分批导入");
            }
            rows.add(new Row(number,alias(folder,"未分组"),method,title,entry,List.copyOf(draft.notes)));
        }

        ApiImport finish(String format,String name) {
            return new ApiImport(format,alias(name,"导入的接口"),rows,List.copyOf(notices));
        }
    }
}
