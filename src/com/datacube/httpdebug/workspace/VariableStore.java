package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.FlowValue;
import java.util.*;

/** Memory only, owned by one workbench. A registered revision and a direct URL never share a scope. */
public final class VariableStore implements AutoCloseable {
    public static final int MAX = 64;
    public record Scope(ServiceBinding service, ApiWorkspace.Registration registration) {
        public Scope {
            Objects.requireNonNull(service);
            if (service.environment() == ServiceBinding.Environment.PRODUCTION
                    || (registration != null && !service.equals(registration.service()))) {
                throw new IllegalArgumentException("变量仅供同一联调或预发布服务使用");
            }
        }
        @Override public String toString() { return "[变量范围]"; }
    }

    public record Item(String name, FlowValue value) {
        public Item { FlowValue.name(name); Objects.requireNonNull(value); }
        @Override public String toString() { return name+" · "+value.type(); }
    }

    private record Key(Scope scope,String name) {}
    private final Map<Key,Item> values = new LinkedHashMap<>();
    private long version;
    private boolean closed;

    @Override public synchronized void close() {
        closed = true;
        values.clear();
        version++;
    }

    public record Inventory(int count,long version) {}
    public synchronized Inventory inventory() { return new Inventory(values.size(),version); }
    public synchronized void clearAll(Inventory before) {
        if (!inventory().equals(before)) throw changed();
        values.clear();
        version++;
    }

    public synchronized List<Item> list(Scope scope) {
        return values.entrySet().stream().filter(e -> e.getKey().scope.equals(scope))
                .map(Map.Entry::getValue).toList();
    }

    public synchronized void remove(Scope scope,Item item) {
        var key = new Key(scope,item.name);
        if (values.get(key) != item) throw changed();
        values.remove(key);
        version++;
    }

    public synchronized void clear(Scope scope) {
        if (values.keySet().removeIf(key -> key.scope.equals(scope))) version++;
    }

    public synchronized void retain(List<ApiWorkspace.Registration> registrations) {
        if (values.keySet().removeIf(key -> key.scope.registration != null
                && !registrations.contains(key.scope.registration))) version++;
    }

    /** A batch is all-or-nothing, including replacement approval across a nested JavaFX dialog. */
    public synchronized void put(Scope scope, List<Item> items, List<Item> approved) {
        if (closed) throw new IllegalStateException("变量会话已结束");
        Objects.requireNonNull(scope);
        var pending = new LinkedHashMap<Key,Item>();
        int size = values.size();
        for (var item : items) {
            var key = new Key(scope,item.name);
            if (pending.put(key,new Item(item.name,item.value)) != null) {
                throw new IllegalArgumentException("请为每个提取字段填写不同的变量名");
            }
            var before = values.get(key);
            if (before == null) size++;
            if (before != approved.stream().filter(i -> i.name.equals(item.name)).findFirst().orElse(null)) throw changed();
        }
        if (size>MAX) throw new IllegalArgumentException("本次会话最多保存 64 个变量，请先删除不用的变量");
        values.putAll(pending);
        if (!pending.isEmpty()) version++;
    }

    public Use begin(Scope scope) { return new Use(Objects.requireNonNull(scope)); }

    public final class Use {
        private final Scope scope;
        private final Map<String,Item> used = new LinkedHashMap<>();
        private int references;
        private Use(Scope scope) { this.scope=scope; }

        /** Resolve on the owner thread. Only current() is also called at the transport boundary. */
        public FlowValue resolve(String name) {
            if (++references>64) throw new IllegalArgumentException("单次请求最多引用 64 处变量");
            synchronized (VariableStore.this) {
                var item = values.get(new Key(scope,FlowValue.name(name)));
                if (item == null) throw new IllegalArgumentException("当前服务没有变量 "+name+"，请先提取或检查环境");
                var prior = used.putIfAbsent(name,item);
                if (prior != null && prior != item) throw changed();
                return item.value;
            }
        }
        public List<String> names() { return List.copyOf(used.keySet()); }
        public boolean current() {
            synchronized (VariableStore.this) {
                return used.entrySet().stream().allMatch(e -> values.get(new Key(scope,e.getKey())) == e.getValue());
            }
        }
    }

    private static IllegalArgumentException changed() {
        return new IllegalArgumentException("变量已变化，请刷新后重新核对");
    }
}
