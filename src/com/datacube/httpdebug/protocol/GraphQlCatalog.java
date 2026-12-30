package com.datacube.httpdebug.protocol;

import tools.jackson.databind.JsonNode;

import java.util.*;
import java.util.regex.Pattern;

/** Project a bounded, explicitly obtained introspection result into editable operation stubs. */
public final class GraphQlCatalog {
    private static final String TYPE=reference(7);
    public static final String INTROSPECTION="""
            query DataCubeFields {
              __schema {
                queryType { name }
                mutationType { name }
                types {
                  name
                  fields {
                    name
                    args { name defaultValue type { ...TypeRef } }
                    type { ...TypeRef }
                  }
                }
              }
            }
            fragment TypeRef on __Type {
              %s
            }""".formatted(TYPE);
    private static String reference(int n) { return n==0?"kind name":"kind name ofType { "+reference(n-1)+" }"; }
    private static final Pattern NAME=Pattern.compile("[_A-Za-z][_A-Za-z0-9]{0,127}");

    public record Field(String kind,String name,String result,List<GraphQlDocument.Variable> arguments,
                        List<String> leaves,boolean composite) {
        public Field {
            arguments=List.copyOf(arguments);
            leaves=List.copyOf(leaves);
        }
        @Override public String toString() { return kind+"  "+name+"  →  "+result; }

        public String stub() {
            var declarations=new StringJoiner(", ","(",")").setEmptyValue("");
            var values=new StringJoiner(", ","(",")").setEmptyValue("");
            for (var arg:arguments) if (arg.required()) {
                declarations.add("$"+arg.name()+": "+arg.type());
                values.add(arg.name()+": $"+arg.name());
            }
            var fields=composite ? " {\n    "+(leaves.isEmpty()?"__typename":String.join("\n    ",leaves))+"\n  }":"";
            return kind+" "+name+declarations+" {\n  "+name+values+fields+"\n}";
        }
    }

    private record Type(String name,String kind,String display) {
        boolean leaf() { return kind.equals("SCALAR") || kind.equals("ENUM"); }
    }
    private static Type type(JsonNode value,int depth) {
        if (depth>12) throw invalid();
        String kind=value.path("kind").asString("");
        if (kind.equals("LIST") || kind.equals("NON_NULL")) {
            Type base=type(value.path("ofType"),depth+1);
            if (kind.equals("NON_NULL") && base.display.endsWith("!")) throw invalid();
            return new Type(base.name,base.kind,kind.equals("LIST")?"["+base.display+"]":base.display+"!");
        }
        if (!Set.of("INPUT_OBJECT","OBJECT","INTERFACE","UNION","SCALAR","ENUM").contains(kind)) throw invalid();
        String name=name(value);
        return new Type(name,kind,name);
    }
    private static String name(JsonNode value) {
        String name=value.path("name").asString("");
        if (!NAME.matcher(name).matches()) throw invalid();
        return name;
    }
    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("未找到有效的 GraphQL 内省结构。请检查 data.__schema、类型、参数和嵌套深度");
    }

    public static List<Field> read(String text) {
        var root=JsonMessage.parse(text,JsonMessage.RESPONSE_BYTES);
        if (root.has("errors")) throw invalid();
        var schema=root.has("data")?root.path("data").path("__schema"):root.path("__schema");
        if (!schema.isObject() || !schema.path("types").isArray()) throw invalid();
        var types=new HashMap<String,JsonNode>();
        for (var value:schema.path("types")) {
            if (types.size()==4096 || types.put(name(value),value.path("fields"))!=null) throw invalid();
        }
        var result=new ArrayList<Field>();
        var byType=new HashMap<String,List<String>>();
        for (String kind:List.of("query","mutation")) {
            var target=schema.path(kind+"Type");
            if (!target.isObject() && kind.equals("mutation")) continue;
            var fields=types.get(name(target));
            if (fields==null || !fields.isArray()) throw invalid();
            var names=new HashSet<String>();
            for (var field:fields) {
                String key=name(field);
                if (!names.add(key) || result.size()>=1024) throw invalid();
                var arguments=new ArrayList<GraphQlDocument.Variable>();
                var seen=new HashSet<String>();
                if (!field.path("args").isArray()) throw invalid();
                for (var arg:field.path("args")) {
                    String param=name(arg);
                    if (!seen.add(param) || arguments.size()>=64) throw invalid();
                    var type=type(arg.path("type"),0);
                    boolean required=type.display.endsWith("!") && (!arg.has("defaultValue") || arg.path("defaultValue").isNull());
                    arguments.add(new GraphQlDocument.Variable(param,type.display,required));
                }
                var type=type(field.path("type"),0);
                var leaves=byType.computeIfAbsent(type.name,k->leaves(types.get(k)));
                result.add(new Field(kind,key,type.display,arguments,leaves,!type.leaf()));
            }
        }
        if (result.isEmpty()) throw invalid();
        return List.copyOf(result);
    }

    private static List<String> leaves(JsonNode fields) {
        var names=new ArrayList<String>();
        if (fields!=null && fields.isArray()) for (var item:fields) {
            String n=name(item);
            if (item.path("args").isArray() && item.path("args").isEmpty()
                    && type(item.path("type"),0).leaf() && !DraftFields.sensitive(n)) names.add(n);
            if (names.size()==6) break;
        }
        return List.copyOf(names);
    }
}
