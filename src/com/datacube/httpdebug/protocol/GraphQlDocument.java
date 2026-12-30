package com.datacube.httpdebug.protocol;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Bounded parser for executable GraphQL documents. Never expand spreads or contact a schema service.
 * Type compatibility, directive rules and field existence still belong to the server.
 */
public final class GraphQlDocument {
    public record Variable(String name,String type,boolean required) {}
    public record Operation(String kind,String name,List<Variable> variables) {
        public Operation { variables=List.copyOf(variables); }
        public String label() { return kind+" "+(name.isEmpty()?"（匿名）":name); }
        public boolean mutation() { return kind.equals("mutation"); }
        @Override public String toString() { return label(); }
    }

    private final List<Operation> operations;
    private final boolean sensitive;
    private GraphQlDocument(Parser parser) {
        operations=List.copyOf(parser.operations);
        sensitive=parser.sensitive;
    }

    public List<Operation> operations() { return operations; }

    public static GraphQlDocument parse(String text) {
        JsonMessage.utf8(text,256<<10);
        var parser=new Parser(text);
        parser.document();
        return new GraphQlDocument(parser);
    }

    public Operation select(String name) {
        if (name.isEmpty()) {
            if (operations.size()!=1) throw new IllegalArgumentException("文档包含多个操作，请选择 operationName");
            return operations.getFirst();
        }
        return operations.stream().filter(o -> o.name.equals(name)).findFirst().orElseThrow(
                () -> new IllegalArgumentException("operationName 与当前 GraphQL 文档不匹配，请重新选择"));
    }

    static void review(String query) {
        DraftFields.review(query);
        if (parse(query).sensitive) throw new IllegalArgumentException("GraphQL 参数疑似含凭据，不能保存到集合");
    }

    private static final class Parser {
        private static final Pattern NUMBER=Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
        private final String text;
        private int at,offset,count;
        private String token;
        private boolean sensitive;
        private final List<Operation> operations=new ArrayList<>();
        private final Set<String> names=new HashSet<>();
        private static final class Uses {
            final Set<String> spreads=new LinkedHashSet<>(), variables=new LinkedHashSet<>();
        }
        private final Map<String,Uses> fragments=new LinkedHashMap<>();
        private final List<Uses> roots=new ArrayList<>();
        private Uses uses;

        Parser(String text) { this.text=text; next(); }

        private IllegalArgumentException error(String problem) {
            int line=1,col=1;
            for (int i=0;i<offset;i++) {
                char ch=text.charAt(i);
                if (ch=='\r' || ch=='\n') {
                    if (ch=='\r' && i+1<offset && text.charAt(i+1)=='\n') i++;
                    line++; col=1;
                } else col++;
            }
            return new IllegalArgumentException("GraphQL 第 "+line+" 行，第 "+col+" 列 · "+problem);
        }

        private static boolean letter(char ch) {
            return ch=='_' || ch>='a' && ch<='z' || ch>='A' && ch<='Z';
        }

        private void next() {
            if (++count>32768) throw error("文档超过 32,768 个记号");
            while (at<text.length()) {
                offset=at;
                char ch=text.charAt(at++);
                if (ch==' ' || ch=='\t' || ch=='\r' || ch=='\n' || ch==',' || ch=='\ufeff') continue;
                if (ch=='#') {
                    while (at<text.length() && "\r\n".indexOf(text.charAt(at))<0) at++;
                    continue;
                }
                if (letter(ch)) {
                    while (at<text.length() && (letter(text.charAt(at)) || digit(text.charAt(at)))) at++;
                    if (at-offset>256) throw error("名称超过 256 个字符");
                } else if (ch=='-' || digit(ch)) {
                    var number=NUMBER.matcher(text).region(offset,text.length());
                    if (!number.lookingAt()) throw error("数字无效");
                    at=number.end();
                    if (at-offset>256 || at<text.length() && (letter(text.charAt(at)) || digit(text.charAt(at))
                            || text.charAt(at)=='.')) throw error("数字无效或过长");
                    token=":number"; return;
                } else if (ch=='"') {
                    string();
                    token=":string"; return;
                } else if (text.startsWith("...",offset)) at+=2;
                else if ("!$():=@[]{|}&".indexOf(ch)<0) throw error("无法识别的字符");
                token=text.substring(offset,at);
                return;
            }
            offset=at;
            token="";
        }

        private static boolean digit(char ch) { return ch>='0' && ch<='9'; }

        private void string() {
            if (text.startsWith("\"\"\"",offset)) {
                at+=2;
                while (at<text.length()) {
                    if (text.startsWith("\\\"\"\"",at)) at+=4;
                    else if (text.startsWith("\"\"\"",at)) { at+=3; return; }
                    else at++;
                }
            } else {
                while (at<text.length()) {
                    char c=text.charAt(at++);
                    if (c=='"') return;
                    if (c=='\n'||c=='\r'||c<0x20 && c!='\t') throw error("字符串不能跨行，请用三个双引号");
                    if (c=='\\') {
                        if (at==text.length()) break;
                        char esc=text.charAt(at++);
                        if (esc=='u') {
                            boolean braces=at<text.length() && text.charAt(at)=='{';
                            if (braces) at++;
                            int code=unicode(braces);
                            if (!braces && code>=0xd800 && code<=0xdbff && text.startsWith("\\u",at)) {
                                at+=2;
                                int low=unicode(false);
                                if (low<0xdc00 || low>0xdfff) throw error("Unicode 代理对无效");
                            } else if (code>=0xd800 && code<=0xdfff) throw error("Unicode 转义需要完整的码点");
                        } else if ("\"\\/bfnrt".indexOf(esc)<0) throw error("字符串转义无效");
                    }
                }
            }
            throw error("字符串没有结束");
        }

        private int unicode(boolean braces) {
            int from=at;
            while (at<text.length() && at-from<(braces?6:4)
                    && "0123456789ABCDEFabcdef".indexOf(text.charAt(at))>=0) at++;
            if (at==from || !braces && at-from!=4) throw error("Unicode 转义无效");
            int code=Integer.parseInt(text.substring(from,at),16);
            if (braces && (at>=text.length() || text.charAt(at++)!='}' || code>0x10ffff)) throw error("Unicode 转义无效");
            return code;
        }

        private boolean take(String t) {
            if (!t.equals(token)) return false;
            next(); return true;
        }

        private void expect(String t) { if (!take(t)) throw error("需要 "+t); }
        private boolean named() { return !token.isEmpty() && letter(token.charAt(0)); }
        private String name() {
            if (!named()) throw error("缺少名称");
            String result=token;
            next(); return result;
        }
        private void depth(int level) { if (level>64) throw error("嵌套或片段引用超过 64 层"); }

        private void document() {
            while (!token.isEmpty()) {
                uses=new Uses();
                if (take("fragment")) {
                    var id=name();
                    if (id.equals("on") || fragments.containsKey(id)) throw error("片段名重复或无效");
                    expect("on"); name(); directives(false);
                    group(1);
                    fragments.put(id,uses);
                } else {
                    roots.add(uses);
                    if (operations.size()==64) throw error("单文档最多 64 个操作");
                    if (token.equals("{")) operations.add(new Operation("query","",List.of()));
                    else {
                        if (!Set.of("query","mutation","subscription").contains(token)) throw error("请填写 query、mutation 或 fragment");
                        String kind=name();
                        String id=named()?name():"";
                        if (!names.add(id)) throw error("操作名称重复");
                        var vars=new ArrayList<Variable>();
                        if (take("(")) {
                            var ids=new HashSet<String>();
                            do {
                                expect("$");
                                String key=name();
                                sensitive|=DraftFields.sensitive(key);
                                if (!ids.add(key) || ids.size()>256) throw error("同一操作的变量重复或超过 256 个");
                                expect(":");
                                String type=type(0);
                                boolean fallback=take("=");
                                if (fallback) value(0,true);
                                directives(true);
                                vars.add(new Variable(key,type,type.endsWith("!") && !fallback));
                            } while (!take(")"));
                        }
                        directives(false);
                        operations.add(new Operation(kind,id,vars));
                    }
                    group(1);
                }
            }
            if (operations.isEmpty()) throw error("文档中没有可执行操作");
            if (operations.size()>1 && operations.stream().anyMatch(o -> o.name.isEmpty())) throw error("匿名操作只能单独使用");
            var heights=new HashMap<String,Integer>();
            for (var id:fragments.keySet()) height(id,new HashSet<>(),heights);
            for (int i=0;i<operations.size();i++) {
                var declared=new HashSet<String>();
                for (var v:operations.get(i).variables()) declared.add(v.name());
                checkVariables(roots.get(i),declared,new HashSet<>());
            }
        }

        private int height(String id,Set<String> stack,Map<String,Integer> heights) {
            var cached=heights.get(id);
            if (cached!=null) return cached;
            if (!stack.add(id)) throw error("片段循环引用");
            depth(stack.size());
            var fragment=fragments.get(id);
            if (fragment==null) throw error("引用的片段没有定义");
            int size=1;
            for (var child:fragment.spreads) size=Math.max(size,1+height(child,stack,heights));
            depth(size);
            stack.remove(id);
            heights.put(id,size);
            return size;
        }

        private void checkVariables(Uses part,Set<String> declared,Set<String> visited) {
            if (part==null) throw error("引用的片段没有定义");
            for (String key:part.variables) if (!declared.contains(key)) {
                throw error("当前操作未声明 $"+key.substring(0,Math.min(48,key.length())));
            }
            for (var id:part.spreads) if (visited.add(id)) checkVariables(fragments.get(id),declared,visited);
        }

        private String type(int level) {
            depth(level);
            String result;
            if (take("[")) { result="["+type(level+1)+"]"; expect("]"); }
            else result=name();
            return take("!") ? result+"!" : result;
        }

        private void group(int level) {
            depth(level);
            expect("{");
            do {
                if (take("...")) {
                    boolean on=take("on");
                    boolean inline=on || token.equals("@") || token.equals("{");
                    if (on) name();
                    else if (!inline) uses.spreads.add(name());
                    directives(false);
                    if (inline) group(level+1);
                } else {
                    name();
                    if (take(":")) name();
                    arguments(false);
                    directives(false);
                    if (token.equals("{")) group(level+1);
                }
            } while (!take("}"));
        }

        private void directives(boolean constant) {
            while (take("@")) { name(); arguments(constant); }
        }
        private void arguments(boolean constant) {
            if (!take("(")) return;
            var fields=new HashSet<String>();
            do { member(fields,0,constant); } while (!take(")"));
        }

        private void member(Set<String> fields,int level,boolean constant) {
            String field=name();
            if (!fields.add(field)) throw error("参数或输入字段重复");
            sensitive|=DraftFields.sensitive(field);
            expect(":");
            value(level+1,constant);
        }

        private void value(int level,boolean constant) {
            depth(level);
            if (!constant && take("$")) uses.variables.add(name());
            else if (take("[")) { while (!take("]")) value(level+1,constant); }
            else if (take("{")) {
                var fields=new HashSet<String>();
                while (!take("}")) member(fields,level,constant);
            } else if (named() || token.equals(":string") || token.equals(":number")) next();
            else throw error("缺少有效参数值");
        }
    }
}
