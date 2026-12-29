package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.FlowValue;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.workspace.RequestCollections.Scenario;
import com.datacube.httpdebug.workspace.VariableStore;
import tools.jackson.databind.JsonNode;

import java.util.*;
import java.util.function.Function;

/** A bounded, immutable input table for one approval. Never stores files, destinations or runtime credentials. */
public final class ScenarioData {
    public static final int LIMIT=128<<10, MAX_ROWS=32, MAX_CALLS=128;
    public enum Type {
        STRING("字符串"),NUMBER("数字"),BOOLEAN("布尔");
        private final String caption;
        Type(String caption) { this.caption=caption; }
        @Override public String toString() { return caption; }

        FlowValue read(String text) {
            if (this==STRING) return FlowValue.string(text);
            var node=JsonMessage.parse(text,1024);
            if (this==NUMBER && !node.isNumber() || this==BOOLEAN && !node.isBoolean()) {
                throw new IllegalArgumentException("列类型不匹配");
            }
            return FlowValue.from(node);
        }
    }

    public record Row(int number,Map<String,FlowValue> values) {
        public Row { values=Collections.unmodifiableMap(new LinkedHashMap<>(values)); }
        public String json() {
            var text=new StringJoiner(",","{","}");
            values.forEach((name,value) -> text.add("\""+FlowValue.name(name)+"\":"+value.literal()));
            return text.toString();
        }
        @Override public String toString() { return "第 "+number+" 组"; }
    }

    /** Capture the variable list once. Changing CSV types should never re-scan every saved request body. */
    public static final class Layout {
        private final List<String> columns;
        private final int steps;
        public Layout(Scenario scene) {
            columns=scene.inputs();
            steps=scene.steps().size();
        }
        public List<String> columns() { return columns; }
        public ScenarioData parse(String source,Map<String,Type> types) {
            return ScenarioData.parse(this,source,types);
        }
    }

    private final List<String> columns;
    private final List<Row> rows;
    private final boolean csv;

    private ScenarioData(Layout layout,List<Row> inputs,boolean csv) {
        this.columns=layout.columns;
        this.rows=List.copyOf(inputs);
        this.csv=csv;
        checkCount(layout.steps);
    }

    public List<Row> rows() { return rows; }
    public List<String> columns() { return columns; }
    public boolean csv() { return csv; }
    @Override public String toString() { return rows.size()+" 组输入"; }

    void check(Scenario scene) {
        if (!scene.inputs().equals(columns)) throw new IllegalArgumentException("数据列与场景所需变量不一致");
        checkCount(scene.steps().size());
    }

    private void checkCount(int steps) {
        if (rows.isEmpty() || rows.size()>MAX_ROWS) throw new IllegalArgumentException("请提供 1 至 32 组数据");
        if (columns.isEmpty() && rows.size()!=1) throw new IllegalArgumentException("此场景不需要初始变量");
        if (rows.size()*steps>MAX_CALLS) throw new IllegalArgumentException("每轮最多执行 128 次请求，请减少数据行数");
    }

    private static Row initial(List<String> required,String json) {
        var object=JsonMessage.parse(json.isBlank()?"{}":json,LIMIT);
        if (!object.isObject() || object.size()!=required.size() || !required.stream().allMatch(object::has)) {
            throw new IllegalArgumentException(required.isEmpty() ? "此场景不需要初始变量" :
                    "请用 JSON 对象提供所有初始变量，仅填写 "+String.join("、",required));
        }
        return read(required,1,name -> FlowValue.from(object.get(name)));
    }

    static ScenarioData single(Scenario scene,String input) {
        var layout=new Layout(scene);
        JsonMessage.utf8(input,LIMIT);
        return new ScenarioData(layout,List.of(initial(layout.columns,input)),false);
    }

    /** File and paste use the same parser. CSV stays text unless a column was explicitly assigned a type. */
    public static ScenarioData parse(Scenario scene,String source,Map<String,Type> types) {
        return new Layout(scene).parse(source,types);
    }

    private static ScenarioData parse(Layout layout,String source,Map<String,Type> types) {
        JsonMessage.utf8(source,LIMIT);
        String raw=source.startsWith("\uFEFF")?source.substring(1):source;
        var keys=layout.columns;
        if (raw.isBlank() || raw.stripLeading().startsWith("{")) {
            if (!types.isEmpty()) throw new IllegalArgumentException("JSON 数据不使用 CSV 列类型");
            return new ScenarioData(layout,List.of(initial(keys,raw)),false);
        }
        if (keys.isEmpty()) throw new IllegalArgumentException("此场景不需要初始变量");
        var rows=new ArrayList<Row>();
        if (raw.stripLeading().startsWith("[")) {
            if (!types.isEmpty()) throw new IllegalArgumentException("JSON 数据不使用 CSV 列类型");
            JsonNode array=JsonMessage.parse(raw,LIMIT);
            if (array.size()>MAX_ROWS) throw new IllegalArgumentException("最多读取 32 组数据");
            for (var record:array) {
                if (!record.isObject() || record.size()!=keys.size() || !keys.stream().allMatch(record::has)) {
                    throw new IllegalArgumentException("第 "+(rows.size()+1)+" 组字段不匹配，仅填写 "+String.join("、",keys));
                }
                rows.add(read(keys,rows.size()+1,name -> FlowValue.from(record.get(name))));
            }
            return new ScenarioData(layout,rows,false);
        }
        var table=csv(raw);
        var header=table.getFirst();
        if (header.size()!=keys.size() || !header.containsAll(keys) || !keys.containsAll(types.keySet())) {
            throw new IllegalArgumentException("CSV 首行请准确填写变量名，每项仅一次，需包含 "+String.join("、",keys));
        }
        var positions=new HashMap<String,Integer>();
        for (int i=0;i<header.size();i++) positions.put(header.get(i),i);
        for (int i=1;i<table.size();i++) {
            var record=table.get(i);
            if (record.size()!=header.size()) throw new IllegalArgumentException("第 "+i+" 组列数与表头不一致");
            rows.add(read(keys,i,key -> types.getOrDefault(key,Type.STRING).read(record.get(positions.get(key)))));
        }
        return new ScenarioData(layout,rows,true);
    }

    private static Row read(List<String> keys,int number,Function<String,FlowValue> extract) {
        var data=new LinkedHashMap<String,FlowValue>();
        for (var key:keys) {
            try { data.put(key,VariableStore.manual(key,extract.apply(key)).value()); }
            catch (IllegalArgumentException bad) {
                throw new IllegalArgumentException("第 "+number+" 组的 "+key+" 无效，请检查列类型、长度、控制字符或敏感字段");
            }
        }
        return new Row(number,data);
    }

    /** Comma-separated fields, doubled quotes, LF or CRLF. Multiline values are invalid session scalars. */
    private static List<List<String>> csv(String raw) {
        var table=new ArrayList<List<String>>();
        int pos=0;
        while (pos<raw.length()) {
            int line=table.size()+1;
            if (line>MAX_ROWS+1) throw new IllegalArgumentException("CSV 最多读取 32 组数据");
            var row=new ArrayList<String>();
            if (raw.charAt(pos)=='\n' || raw.charAt(pos)=='\r') throw new IllegalArgumentException("CSV 第 "+line+" 行为空");
            while (true) {
                if (row.size()>=VariableStore.MAX) throw new IllegalArgumentException("CSV 最多 64 列");
                var text=new StringBuilder();
                boolean quoted=pos<raw.length() && raw.charAt(pos)=='"';
                if (quoted) pos++;
                boolean closed=!quoted;
                while (pos<raw.length()) {
                    char c=raw.charAt(pos);
                    if (c=='\n' || c=='\r' || !quoted && c==',') break;
                    pos++;
                    if (c=='"') {
                        if (!quoted) throw syntax(line);
                        if (pos>=raw.length() || raw.charAt(pos)!='"') { closed=true;break; }
                        pos++;
                    }
                    text.append(c);
                }
                if (!closed) throw syntax(line);
                row.add(text.toString());
                if (pos==raw.length()) break;
                char delimiter=raw.charAt(pos++);
                if (delimiter==',') continue;
                if (delimiter=='\r' && pos<raw.length() && raw.charAt(pos)=='\n') pos++;
                else if (delimiter!='\n') throw syntax(line);
                break;
            }
            table.add(row);
        }
        return table;
    }

    private static IllegalArgumentException syntax(int line) {
        return new IllegalArgumentException("CSV 第 "+line+" 行的引号或换行无效，字段内双引号请写两次，不支持多行值");
    }
}
