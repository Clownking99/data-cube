package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.DraftFields;
import java.util.*;
import java.util.function.Function;

import static com.datacube.httpdebug.workspace.RequestDraft.Destination;

/** Ordered local request library. A scenario owns the exact request definitions that were approved at save time. */
public record RequestCollections(List<Group> groups) {
    public static final RequestCollections EMPTY=new RequestCollections(List.of());
    public static final int MAX_STEPS=32;

    public record Entry(String name,RequestDraft draft) {
        public Entry {
            checkName(name);
            draft.inputs();
        }
        public Entry rename(String next) { return new Entry(next,draft); }
        @Override public String toString() { return draft.method()+"   "+name; }
    }

    public record Scenario(String name,List<Entry> steps) {
        public Scenario {
            checkName(name);
            steps=List.copyOf(steps);
            if (steps.isEmpty() || steps.size()>MAX_STEPS) throw new IllegalArgumentException("场景需有 1 至 32 个步骤");
            var produced=new HashSet<String>();
            Destination destination=Destination.UNBOUND;
            for (var step:steps) {
                var item=step.draft.destination();
                if (item.bound() && destination.bound() && !destination.equals(item)) {
                    throw new IllegalArgumentException("同一场景只能使用一个目标服务，请先统一各步环境");
                }
                if (item.bound()) destination=item;
                for (var capture:step.draft.checks().captures()) produced.add(capture.name());
            }
            var available=new HashSet<String>();
            for (int i=0;i<steps.size();i++) {
                var draft=steps.get(i).draft;
                for (var key:draft.inputs()) {
                    if (!available.contains(key) && produced.contains(key)) {
                        throw new IllegalArgumentException("第 "+(i+1)+" 步引用的 "+key+" 尚未提取，请调整顺序");
                    }
                    available.add(key);
                }
                for (var capture:draft.checks().captures()) available.add(capture.name());
            }
            if (available.size()>VariableStore.MAX) throw new IllegalArgumentException("场景最多使用 64 个变量");
        }
        public Scenario rename(String next) { return new Scenario(next,steps); }
        public Destination destination() {
            return steps.stream().map(e -> e.draft.destination()).filter(Destination::bound).findFirst().orElse(Destination.UNBOUND);
        }
        public List<String> inputs() {
            var names=new LinkedHashSet<String>();
            for (var step:steps) names.addAll(step.draft.inputs());
            for (var step:steps) for (var capture:step.draft.checks().captures()) names.remove(capture.name());
            return List.copyOf(names);
        }
        @Override public String toString() { return name+"   ·   "+steps.size()+" 步"; }
    }

    public record Group(String name,List<Entry> requests,List<Scenario> scenarios) {
        public Group(String name) { this(name,List.of(),List.of()); }
        public Group {
            checkName(name);
            requests=unique(requests,Entry::name);
            scenarios=unique(scenarios,Scenario::name);
        }
        public Group rename(String value) { return new Group(value,requests,scenarios); }
        public Group request(Entry before,Entry after) {
            return new Group(name,replace(requests,before,after),scenarios);
        }
        public Group move(Entry item,int delta) {
            return new Group(name,reorder(requests,item,delta),scenarios);
        }
        public Group scenario(Scenario before,Scenario after) {
            return new Group(name,requests,replace(scenarios,before,after));
        }
        public Optional<Entry> find(String key) { return requests.stream().filter(e -> e.name.equals(key)).findFirst(); }
        @Override public String toString() { return name; }
    }

    public RequestCollections {
        groups=unique(groups,Group::name);
        if (groups.size()>64 || groups.stream().mapToInt(g -> g.requests.size()).sum()>256
                || groups.stream().mapToInt(g -> g.scenarios.size()).sum()>128) {
            throw new IllegalArgumentException("本机最多 64 个集合、256 个请求和 128 个场景");
        }
        long size=0;
        for (var group:groups) {
            for (var entry:group.requests) size+=entry.draft.body().length();
            for (var scenario:group.scenarios) for (var step:scenario.steps) size+=step.draft.body().length();
            if (size>CollectionStore.LIMIT) throw new IllegalArgumentException("本机集合超出 8 MiB，请清理不需要的请求或场景");
        }
    }

    public Optional<Group> find(String name) { return groups.stream().filter(g -> g.name.equals(name)).findFirst(); }
    public RequestCollections group(Group before,Group after) { return new RequestCollections(replace(groups,before,after)); }
    public RequestCollections move(Group item,int delta) { return new RequestCollections(reorder(groups,item,delta)); }
    public RequestCollections transfer(Group from,Entry entry,Group to,Entry next,boolean copy) {
        if (from==to) return group(from,from.request(copy ? null : entry,next));
        var book=copy ? this : group(from,from.request(entry,null));
        return book.group(to,to.request(null,next));
    }

    private static void checkName(String name) {
        ServiceBinding.checkAlias(name);
        DraftFields.review(name);
    }

    private static <T> List<T> unique(List<T> items,Function<T,String> name) {
        var keys=new HashSet<String>();
        for (var item:items) if (!keys.add(name.apply(item).toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("名称已存在，请改名或明确选择覆盖原条目");
        }
        return List.copyOf(items);
    }

    private static <T> int index(List<T> list,T before) {
        for (int i=0;i<list.size();i++) if (list.get(i)==before) return i;
        throw new IllegalArgumentException("条目已更新，请重新选择");
    }

    private static <T> List<T> replace(List<T> list,T before,T after) {
        var result=new ArrayList<>(list);
        if (before==null) result.add(Objects.requireNonNull(after));
        else if (after==null) result.remove(index(list,before));
        else result.set(index(list,before),after);
        return result;
    }

    private static <T> List<T> reorder(List<T> list,T item,int delta) {
        int start=index(list,item), end=start+delta;
        if (end<0 || end>=list.size()) throw new IllegalArgumentException("已在列表边界");
        var result=new ArrayList<>(list);
        result.remove(start);
        result.add(end,item);
        return result;
    }
}
