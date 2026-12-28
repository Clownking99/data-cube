package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.JsonMessage;
import tools.jackson.databind.JsonNode;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;

/** An explicit JSON Pointer to one array and a direct property name on each of its objects. */
public record JsonArrayKey(String pointer, String field) {
    public JsonArrayKey {
        if (pointer == null || pointer.length() > 1024 || (!pointer.isEmpty() && !pointer.startsWith("/"))
                || pointer.chars().anyMatch(Character::isISOControl) || pointer.matches("(?s).*~(?![01]).*")) {
            throw new IllegalArgumentException("数组路径需为 JSON 指针，例如 /data/items。根数组请留空");
        }
        if (field == null || field.isBlank() || field.length() > 1024 || field.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请填写数组元素中的唯一字段名，例如 id");
        }
        JsonMessage.utf8(pointer,4096);
        JsonMessage.utf8(field,4096);
    }

    @Override public String toString() { return "按唯一字段对齐"; }

    /** Only these counts survive the comparison. A changed index alone is not a field difference. */
    public record Summary(int matched,int moved,int leftOnly,int rightOnly) {
        public String describe() {
            return "唯一字段配对 "+matched+" 条（下标不同 "+moved+"） · 仅左侧 "+leftOnly+" 条 · 仅右侧 "+rightOnly+" 条";
        }
    }

    static final class Pairs {
        final JsonNode left;
        final JsonNode right;
        final int[] rightIndex;
        final boolean[] used;
        final Summary summary;

        private Pairs(JsonNode left,JsonNode right,Map<Object,Integer> a,Map<Object,Integer> b) {
            this.left = left;
            this.right = right;
            rightIndex = new int[left.size()];
            Arrays.fill(rightIndex,-1);
            used = new boolean[right.size()];
            int matched = 0, moved = 0;
            for (var entry : a.entrySet()) {
                checkCancelled();
                Integer target = b.get(entry.getKey());
                if (target == null) continue;
                int index = entry.getValue();
                rightIndex[index] = target;
                used[target] = true;
                matched++;
                if (index != target) moved++;
            }
            summary = new Summary(matched,moved,left.size()-matched,right.size()-matched);
        }
    }

    Pairs pair(JsonNode a, JsonNode b) {
        JsonNode left = a.at(pointer), right = b.at(pointer);
        return new Pairs(left,right,index(left,"左侧"),index(right,"右侧"));
    }

    private Map<Object,Integer> index(JsonNode array,String side) {
        if (!array.isArray()) throw new IllegalArgumentException(side+"指定路径不存在或不是数组，请核对数组路径");
        var keys = new HashMap<Object,Integer>();
        for (int i = 0; i < array.size(); i++) {
            checkCancelled();
            JsonNode item = array.get(i);
            JsonNode value = item.isObject() ? item.get(field) : null;
            // Never coerce a string identifier (including leading zeroes) into a number.
            Object key;
            if (value != null && value.isString() && !value.asString().isBlank()) key = value.asString();
            else if (value != null && value.isNumber()) {
                try { key = value.decimalValue().stripTrailingZeros(); }
                catch (ArithmeticException e) { throw new IllegalArgumentException(side+"数组下标 "+i+" 的数字超出可比较范围"); }
            } else {
                throw new IllegalArgumentException(side+"数组下标 "+i+" 缺少有效唯一字段，请使用非空字符串或数字");
            }
            Integer previous = keys.putIfAbsent(key,i);
            if (previous != null) {
                throw new IllegalArgumentException(side+"数组下标 "+previous+" 和 "+i+" 的唯一字段重复，未进行配对");
            }
        }
        return keys;
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }
}
