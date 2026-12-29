package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.parser.ParserImpl;
import org.snakeyaml.engine.v2.scanner.StreamReader;
import org.snakeyaml.engine.v2.events.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.*;

import java.util.Iterator;
import java.util.regex.Pattern;

import static com.datacube.httpdebug.protocol.JsonMessage.JSON;

/** Decode a single data document. YAML is consumed as events, never as objects with constructors or aliases. */
final class ApiDocument {
    private static final Pattern NUMBER = Pattern.compile("-?(?:0|[1-9][0-9]*+)(?:\\.[0-9]++)?(?:[Ee][+-]?[0-9]++)?");
    private final Iterator<Event> events;
    private int left=100_000;

    private ApiDocument(String source) {
        var settings=LoadSettings.builder().setCodePointLimit(ApiImport.LIMIT)
                .setAllowDuplicateKeys(false).setAllowNonScalarKeys(false).setMaxAliasesForCollections(0).build();
        events=new ParserImpl(settings,new StreamReader(settings,source));
    }

    static JsonNode read(String raw) {
        String source=raw.startsWith("\uFEFF")?raw.substring(1):raw;
        if (source.isBlank()) throw new IllegalArgumentException("请先粘贴接口文档或选择本机文件");
        var start=source.stripLeading();
        if (start.startsWith("{") || start.startsWith("[")) return JsonMessage.parse(source,ApiImport.LIMIT);
        try {
            var yaml=new ApiDocument(source);
            if (!(yaml.next() instanceof StreamStartEvent) || !(yaml.next() instanceof DocumentStartEvent)) throw invalid();
            var value=yaml.value(yaml.next(),1);
            if (!(yaml.next() instanceof DocumentEndEvent) || !(yaml.next() instanceof StreamEndEvent)) throw invalid();
            return value;
        } catch (org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException error) {
            var place=error.getProblemMark().map(mark -> "（第 "+(mark.getLine()+1)+" 行）").orElse("");
            throw new IllegalArgumentException("YAML 格式有误或超出读取限制"+place);
        } catch (RuntimeException error) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("仅支持单份 YAML 文档，不能有重复键、锚点、别名、标签、合并键、复杂键或过深的结构");
    }

    private Event next() {
        if (--left<0 || !events.hasNext()) throw invalid();
        var event=events.next();
        if (event instanceof AliasEvent || event instanceof NodeEvent n && n.getAnchor().isPresent()
                || event instanceof ScalarEvent s && s.getTag().isPresent()
                || event instanceof CollectionStartEvent c && c.getTag().isPresent()) throw invalid();
        return event;
    }

    private JsonNode value(Event event,int level) {
        if (level>64) throw invalid();
        if (event instanceof ScalarEvent scalar) {
            String text=scalar.getValue();
            JsonMessage.utf8(text,JsonMessage.REQUEST_BYTES);
            if (!scalar.isPlain()) return StringNode.valueOf(text);
            return switch (text) {
                case "", "~", "null", "Null", "NULL" -> NullNode.instance;
                case "false","False","FALSE" -> BooleanNode.FALSE;
                case "true","True","TRUE" -> BooleanNode.TRUE;
                default -> NUMBER.matcher(text).matches()?JsonMessage.parse(text):StringNode.valueOf(text);
            };
        }
        if (event instanceof MappingStartEvent) {
            var result=JSON.createObjectNode();
            for (Event e=next();!(e instanceof MappingEndEvent);e=next()) {
                if (!(e instanceof ScalarEvent key)) throw invalid();
                String name=key.getValue();
                JsonMessage.utf8(name,1024);
                if (result.has(name) || name.equals("<<")) throw invalid();
                result.set(name,value(next(),level+1));
            }
            return result;
        }
        if (event instanceof SequenceStartEvent) {
            var result=JSON.createArrayNode();
            for (Event e=next();!(e instanceof SequenceEndEvent);e=next()) result.add(value(e,level+1));
            return result;
        }
        throw invalid();
    }
}
