package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.runtime.JsonContract;
import com.datacube.httpdebug.runtime.ResponsePlan.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;
import java.util.function.Function;

import static com.datacube.httpdebug.protocol.JsonMessage.JSON;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.RequestCollections.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.workspace.TemplateFile.*;

/** A local-only file separate from the portable template catalog. Immutable snapshots, optimistic writes. */
public final class CollectionStore {
    static final int LIMIT=8<<20;
    private static final String FORMAT="datacube-local-requests/1";
    private final Path path;
    private final String revision;
    private final RequestCollections book;

    public static Path location(Path workspace) {
        return workspace.resolveSibling(workspace.getFileName()+".collections.json").toAbsolutePath().normalize();
    }

    private CollectionStore(Path path,RequestCollections book,String revision) {
        this.path=path;
        this.book=book;
        this.revision=revision;
    }

    public static CollectionStore open(Path workspace) throws IOException {
        Path path=location(workspace);
        if (Files.notExists(path,LinkOption.NOFOLLOW_LINKS)) return new CollectionStore(path,EMPTY,"missing");
        var text=loadLocal(path,LIMIT);
        try { return new CollectionStore(path,decode(text),hash(text)); }
        catch (RuntimeException invalid) {
            throw new IllegalArgumentException("请求集合文件格式或版本无效，已保留原文件。工作区和模板不受影响。");
        }
    }

    public RequestCollections book() { return book; }
    private static String hash(String text) { return SignatureRule.sha256(JsonMessage.utf8(text,LIMIT)); }
    public boolean current() {
        try {
            return Files.notExists(path,LinkOption.NOFOLLOW_LINKS) ? revision.equals("missing")
                    : revision.equals(hash(loadLocal(path,LIMIT)));
        } catch (IOException | RuntimeException changed) { return false; }
    }

    public CollectionStore save(RequestCollections next) throws IOException {
        String text=encode(next);
        byte[] bytes=JsonMessage.utf8(text,LIMIT);
        if (!next.equals(decode(text))) throw new IOException("请求集合回读不一致");
        var directory=path.getParent();
        Files.createDirectories(directory);
        var lock=path.resolveSibling(path.getFileName()+".lock");
        try (var channel=FileChannel.open(lock,StandardOpenOption.WRITE,StandardOpenOption.CREATE,LinkOption.NOFOLLOW_LINKS);
             var held=channel.tryLock()) {
            if (held==null || !current()) throw new IllegalArgumentException("请求集合已变化，请重载后再保存");
            var stage=Files.createTempFile(directory,"collections-",".tmp");
            try {
                Files.write(stage,bytes,StandardOpenOption.TRUNCATE_EXISTING);
                Files.move(stage,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(stage); }
        } catch (OverlappingFileLockException e) {
            throw new IllegalArgumentException("另一个窗口正在保存请求集合");
        }
        return new CollectionStore(path,next,SignatureRule.sha256(bytes));
    }

    static String encode(RequestCollections book) {
        var root=JSON.createObjectNode().put("format",FORMAT);
        var groups=root.putArray("groups");
        for (var group:book.groups()) {
            var g=groups.addObject().put("name",group.name());
            var requests=g.putArray("requests");
            for (var entry:group.requests()) write(requests.addObject(),entry);
            var scenes=g.putArray("scenarios");
            for (var scene:group.scenarios()) {
                var steps=scenes.addObject().put("name",scene.name()).putArray("steps");
                for (var entry:scene.steps()) write(steps.addObject(),entry);
            }
        }
        return root.toString();
    }

    private static void write(ObjectNode out,Entry entry) {
        var d=entry.draft();
        out.put("name",entry.name()).put("site",d.destination().site()).put("base",d.destination().base())
                .put("risk",d.risk().name()).put("method",d.method()).put("target",d.target())
                .put("type",d.type().name()).put("body",d.body()).put("action",d.action())
                .put("auth",d.auth().name()).put("authName",d.authName())
                .put("timeSlot",d.slots().timestamp()).put("nonceSlot",d.slots().nonce());
        var headers=out.putArray("headers");
        d.headers().forEach(h -> headers.addObject().put("name",h.name()).put("value",h.value()));
        var signature=d.signing();
        var sign=out.putObject("signing").put("algorithm",signature.algorithm().name()).put("unit",signature.unit().name())
                .put("separator",signature.separator().name()).put("output",signature.output().name())
                .put("keyFormat",signature.keyFormat().name()).put("timeHeader",signature.timestampHeader())
                .put("nonceHeader",signature.nonceHeader()).put("signatureHeader",signature.signatureHeader());
        signature.parts().forEach(sign.putArray("parts")::add);
        var checks=d.checks();
        out.put("successPointer",checks.primary().pointer()).put("successJson",checks.primary().expectedJson())
                .put("mode",checks.mode().name());
        if (checks.schema()!=null) out.put("jsonSchema",checks.schema().source());
        var tests=out.putArray("checks");
        checks.rules().forEach(c -> tests.addObject().put("source",c.source().name()).put("field",c.field())
                .put("operator",c.operator().name()).put("expected",c.expected()));
        var outputs=out.putArray("captures");
        checks.captures().forEach(c -> outputs.addObject().put("source",c.source().name()).put("field",c.field()).put("name",c.name()));
    }

    static RequestCollections decode(String text) {
        try {
            var root=JsonMessage.parse(text,LIMIT);
            if (!FORMAT.equals(value(root,"format"))) throw new IllegalArgumentException();
            // A saved request can occur in multiple scenario snapshots. Share only within this decode.
            Map<String,JsonContract> contracts=new HashMap<>();
            Function<JsonNode,Entry> readEntry=e -> entry(e,contracts);
            var data=new RequestCollections(rows(root,"groups",64,g -> new Group(value(g,"name"),
                    rows(g,"requests",256,readEntry),
                    rows(g,"scenarios",128,s -> new Scenario(value(s,"name"),rows(s,"steps",MAX_STEPS,readEntry))))));
            // Reject unknown fields at every depth, including any attempted credential material.
            if (!root.equals(JsonMessage.parse(encode(data),LIMIT))) throw new IllegalArgumentException();
            return data;
        } catch (RuntimeException invalid) { throw new IllegalArgumentException("请求集合内容或版本不兼容"); }
    }

    private static Entry entry(JsonNode e,Map<String,JsonContract> contracts) {
        var sign=e.get("signing");
        var signature=new SignatureRule(SignatureRule.Algorithm.valueOf(value(sign,"algorithm")),list(sign,"parts"),
                SignatureRule.Unit.valueOf(value(sign,"unit")),SignatureRule.Separator.valueOf(value(sign,"separator")),
                SignatureRule.Output.valueOf(value(sign,"output")),SignatureRule.KeyFormat.valueOf(value(sign,"keyFormat")),
                value(sign,"timeHeader"),value(sign,"nonceHeader"),value(sign,"signatureHeader"));
        var checks=new Checks(new ResponseRule(value(e,"successPointer"),value(e,"successJson")),Mode.valueOf(value(e,"mode")),
                rows(e,"checks",16,t -> new Check(Source.valueOf(value(t,"source")),value(t,"field"),
                        Operator.valueOf(value(t,"operator")),value(t,"expected"))),
                rows(e,"captures",8,t -> new Extraction(Source.valueOf(value(t,"source")),value(t,"field"),value(t,"name"))),
                e.has("jsonSchema") ? contracts.computeIfAbsent(value(e,"jsonSchema"),JsonContract::compile) : null);
        return new Entry(value(e,"name"),new RequestDraft(new Destination(value(e,"site"),value(e,"base")),
                ServiceBinding.Risk.valueOf(value(e,"risk")),value(e,"method"),value(e,"target"),
                rows(e,"headers",64,h -> new Header(value(h,"name"),value(h,"value"))),
                BodyType.valueOf(value(e,"type")),value(e,"body"),value(e,"action"),Auth.valueOf(value(e,"auth")),
                value(e,"authName"),signature,new BodySlots(value(e,"timeSlot"),value(e,"nonceSlot")),checks));
    }

    private static <T> List<T> rows(JsonNode record,String key,int max,Function<JsonNode,T> read) {
        var data=record.get(key);
        if (data==null || !data.isArray() || data.size()>max) throw new IllegalArgumentException();
        var rows=new ArrayList<T>();
        for (var item:data) rows.add(read.apply(item));
        return List.copyOf(rows);
    }
}
