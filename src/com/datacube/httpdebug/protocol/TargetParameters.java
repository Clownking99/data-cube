package com.datacube.httpdebug.protocol;

import java.util.*;

/** Page-local, non-executable slots. Substitute only whole path segments or whole query values. */
public record TargetParameters(String pattern, Map<String,String> values) {
    public record Field(String name,boolean query) {}
    private static final String SENSITIVE = ".*(?:password|token|credential|secret|authorization|cookie|api[-_]?key|signature).*";

    public TargetParameters {
        values = Map.copyOf(values);
        render(pattern,values);
    }

    public static boolean present(String raw) {
        return raw!=null && (raw.indexOf('{')>=0 || raw.indexOf('}')>=0);
    }

    public static List<Field> fields(String raw) {
        if (raw == null || raw.length()>8192 || !raw.startsWith("/")) {
            throw new IllegalArgumentException("请填写以 / 开头的相对路径，最长 8192 个字符");
        }
        var found = new ArrayList<Field>();
        int query = raw.indexOf('?');
        String path = query<0 ? raw : raw.substring(0,query);
        for (String segment : path.split("/",-1)) {
            if (present(segment)) add(found,segment,false);
        }
        if (query>=0) {
            for (String pair : raw.substring(query+1).split("&",-1)) {
                if (!present(pair)) continue;
                int eq = pair.indexOf('=');
                if (eq<=0 || !pair.substring(0,eq).matches("[a-zA-Z_][a-zA-Z0-9_.-]{0,63}")
                        || pair.substring(0,eq).toLowerCase(Locale.ROOT).matches(SENSITIVE)) {
                    throw new IllegalArgumentException("请仅为普通 Query 业务字段的值设置占位符");
                }
                add(found,pair.substring(eq+1),true);
            }
        }
        if (found.isEmpty()) throw new IllegalArgumentException("请用 {名称} 标记参数，例如 /orders/{orderNo}?site={site}");
        String example = raw;
        for (var field : found) example = example.replace("{"+field.name()+"}","a");
        HttpFields.target(example);
        return List.copyOf(found);
    }

    private static void add(List<Field> found,String token,boolean query) {
        if (found.size()>=16) throw new IllegalArgumentException("每个草稿最多 16 个路径和 Query 参数");
        if (!token.matches("\\{[\\p{L}_][\\p{L}\\p{N}_]{0,31}}")) {
            throw new IllegalArgumentException("请用 {名称} 占据完整路径段或整个 Query 值，名称限 32 个字母、汉字、数字或下划线");
        }
        String name = token.substring(1,token.length()-1);
        if (name.toLowerCase(Locale.ROOT).matches(SENSITIVE)) throw new IllegalArgumentException("请勿把鉴权或签名放入路径参数");
        if (found.stream().anyMatch(f -> f.name().equals(name))) throw new IllegalArgumentException("请为每个位置使用独立参数名");
        found.add(new Field(name,query));
    }

    public String target() { return render(pattern,values); }

    private static String render(String raw,Map<String,String> values) {
        List<Field> fields = fields(raw);
        if (values.size()!=fields.size()) throw new IllegalArgumentException("请填写所有路径和 Query 参数");
        String target = raw;
        for (Field field : fields) {
            String value = values.get(field.name());
            if (value==null || value.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("参数缺失或包含控制字符");
            }
            JsonMessage.utf8(value,512);
            if (!field.query() && (value.isBlank() || value.equals(".") || value.equals("..")
                    || value.chars().anyMatch(c -> "/\\%?#;".indexOf(c)>=0))) {
                throw new IllegalArgumentException("路径段不能为空、跨目录或含分隔符。请填写未编码的单个值");
            }
            target = target.replace("{"+field.name()+"}",HttpFields.encodeComponent(value));
        }
        return HttpFields.target(target);
    }

    @Override public String toString() { return "本页路径与 Query 参数"; }
}
