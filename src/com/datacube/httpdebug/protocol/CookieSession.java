package com.datacube.httpdebug.protocol;

import java.net.URI;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/** One request tab and one exact HTTPS service. Only metadata is returned to the editor. */
public final class CookieSession {
    public static final int LIMIT = 32;
    private static final Pattern NAME = Pattern.compile("[!#$%&'*+.^_|~\u0060A-Za-z0-9-]{1,128}");
    private final Map<Key,Entry> entries = new LinkedHashMap<>();
    private final AtomicLong version = new AtomicLong();
    private String base;
    private boolean enabled;

    public record Key(String name, String path) {}
    public record Info(Key key, boolean selected, Instant until, String flags, boolean matches) {}
    public record Result(int stored, int deleted, int ignored) {}
    record Entry(Key key, String value, Instant until, String flags, boolean selected) {
        boolean expired(Instant now) { return until != null && !now.isBefore(until); }
        Entry select(boolean active) { return new Entry(key,value,until,flags,active); }
        @Override public String toString() { return "[本页 Cookie]"; }
    }

    /** A response delta may only be applied to the same tab and unchanged generation, after release. */
    public static final class Updates {
        private final AtomicLong owner;
        private final long generation;
        private final List<Entry> data;
        private final int ignored;

        private Updates(Plan plan, List<Entry> data, int ignored) {
            owner = plan.owner;
            generation = plan.generation;
            this.data = List.copyOf(data);
            this.ignored = ignored;
        }

        @Override public String toString() { return "[Cookie 更新]"; }
    }

    /** Immutable selection for preflight and dispatch. Any edit or expiry invalidates its approval. */
    public static final class Plan {
        public static final Plan OFF = new Plan();
        private final String base, path, header;
        private final AtomicLong owner;
        private final long generation;
        private final int count;
        private final Instant firstExpiry;

        private Plan() {
            base = path = header = "";
            owner = null;
            generation = count = 0;
            firstExpiry = null;
        }

        private Plan(CookieSession jar, String path, List<Entry> matching) {
            this.base = jar.base;
            this.path = path;
            this.owner = jar.version;
            this.generation = owner.get();
            count = matching.size();
            var pairs = new StringJoiner("; ");
            for (Entry item : matching) pairs.add(item.key.name+"="+item.value);
            header = pairs.toString();
            if (header.length() > 8192) throw new IllegalArgumentException("Cookie 请求头超过 8192 字节，请停用部分条目");
            firstExpiry = matching.stream().map(Entry::until).filter(Objects::nonNull).min(Instant::compareTo).orElse(null);
        }

        public boolean enabled() { return this != OFF; }
        public int count() { return count; }
        public boolean valid(Instant now) {
            return !enabled() || owner.get() == generation && (firstExpiry == null || now.isBefore(firstExpiry));
        }
        public boolean covers(String service, String target) {
            return !enabled() || base.equals(service) && path.equals(fullPath(service,target));
        }
        String header(String target, Instant now) {
            if (enabled() && (!valid(now) || !path.equals(pathOnly(target)))) {
                throw new IllegalArgumentException("Cookie 已到期、被更改或路径不一致，请重新核对");
            }
            return header;
        }
        public Updates received(List<String> lines, Instant now) {
            if (!enabled() || lines.isEmpty()) return null;
            String host = URI.create(base).getHost();
            List<Entry> data = new ArrayList<>();
            int ignored = 0;
            for (String line : lines) {
                try { data.add(ResponseCookie.parse(line,host,path,now)); }
                catch (IllegalArgumentException malformed) { ignored++; }
            }
            return new Updates(this,data,ignored);
        }
        @Override public String toString() { return "本页 Cookie · "+count+" 项"; }
    }

    public boolean enabled() { return enabled; }
    public boolean hasState() { return base != null; }
    public void enable(String service) {
        if (service == null || !service.startsWith("https://") || URI.create(service).getHost() == null) {
            throw new IllegalArgumentException("请先指定 HTTPS 服务，再启用本页 Cookie");
        }
        if (base != null && !base.equals(service)) throw new IllegalArgumentException("Cookie 所属服务已变化，请先清空凭据");
        base = service;
        enabled = true;
        version.incrementAndGet();
    }
    public void pause() { enabled = false; version.incrementAndGet(); }
    public void reset() { clear(); enabled = false; base = null; }
    public void clear() { entries.clear(); version.incrementAndGet(); }
    public void remove(Key key) { entries.remove(key); version.incrementAndGet(); }
    public void select(Key key, boolean selected) {
        var old = entries.get(key);
        if (old == null) throw new IllegalArgumentException("Cookie 已失效，请刷新");
        entries.put(key,old.select(selected));
        version.incrementAndGet();
    }

    public void put(String name, String value, String path, Instant until, Instant now) {
        if (!enabled) throw new IllegalArgumentException("请先启用本页 Cookie");
        prune(now);
        var key = checked(name,value,path);
        if (name.startsWith("__Host-") && !path.equals("/")) throw new IllegalArgumentException("__Host- 的路径必须为 /");
        if (until != null && !now.isBefore(until)) throw new IllegalArgumentException("Cookie 有效期已过");
        if (entries.size() >= LIMIT && !entries.containsKey(key)) throw new IllegalArgumentException("本页 Cookie 最多 32 项");
        var old = entries.get(key);
        entries.put(key,new Entry(key,value,until,"手填 · 仅 HTTPS",old == null || old.selected));
        version.incrementAndGet();
    }

    public Result apply(Updates update, Instant now) {
        if (!enabled || update == null || update.owner != version || update.generation != version.get()) return null;
        prune(now);
        int stored = 0, deleted = 0, ignored = update.ignored;
        for (Entry item : update.data) {
            var old = entries.get(item.key);
            if (item.expired(now)) {
                entries.remove(item.key);
                deleted++;
            } else if (old == null && entries.size() >= LIMIT) {
                ignored++;
            } else {
                entries.put(item.key,old == null ? item : item.select(old.selected));
                stored++;
            }
        }
        version.incrementAndGet();
        return new Result(stored,deleted,ignored);
    }

    public List<Info> list(String target, Instant now) {
        prune(now);
        String path = base == null || target == null ? "" : fullPath(base,target);
        return entries.values().stream().map(e -> new Info(e.key,e.selected,e.until,e.flags,
                matches(path,e.key.path))).toList();
    }

    public Plan plan(String service, String target, Instant now) {
        if (!enabled) return Plan.OFF;
        if (!base.equals(service)) throw new IllegalArgumentException("Cookie 所属服务已变化，请重新核对");
        prune(now);
        String path = fullPath(service,target);
        // Stable sort retains creation order for equal paths. Replacing an existing key keeps its slot.
        return new Plan(this,path,entries.values().stream().filter(e -> e.selected && matches(path,e.key.path))
                .sorted(Comparator.comparingInt((Entry e) -> e.key.path.length()).reversed()).toList());
    }

    private void prune(Instant now) {
        if (entries.values().removeIf(e -> e.expired(now))) version.incrementAndGet();
    }

    private static boolean matches(String path, String prefix) {
        return path.equals(prefix) || path.startsWith(prefix) &&
                (prefix.endsWith("/") || path.charAt(prefix.length()) == '/');
    }

    private static String fullPath(String base, String target) {
        return URI.create(base).getRawPath()+pathOnly(target);
    }

    private static String pathOnly(String target) {
        int q = target.indexOf('?');
        return q < 0 ? target : target.substring(0,q);
    }

    static Key checked(String name, String value, String path) {
        if (!NAME.matcher(name).matches()) throw new IllegalArgumentException("Cookie 名称请用 1 至 128 个有效的 ASCII 字符");
        if (name.length()+1+value.length() > 4096) throw new IllegalArgumentException("每项 Cookie 名值最多 4096 字节");
        String raw = value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1,value.length()-1) : value;
        if (raw.chars().anyMatch(c -> c < 33 || c > 126 || c == '"' || c == ',' || c == ';' || c == '\\')) {
            throw new IllegalArgumentException("Cookie 值含非法字符，请只填单项原始值");
        }
        if (!path.startsWith("/") || path.length() > 1024 || path.chars().anyMatch(c -> c < 33 || c > 126
                || c == ';' || c == '?' || c == '#' || c == '\\')) {
            throw new IllegalArgumentException("Cookie 路径需以 / 开头，不含查询串，最多 1024 字节");
        }
        return new Key(name,path);
    }
}
