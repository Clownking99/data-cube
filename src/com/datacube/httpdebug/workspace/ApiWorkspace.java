package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.*;
import java.util.function.UnaryOperator;

import static com.datacube.httpdebug.workspace.TemplateFile.*;

/** Single local file, optimistic concurrent writer check and atomic replace. No raw request history. */
public final class ApiWorkspace {
    private static final int LIMIT = 4 * 1024 * 1024;
    private static final String FORMAT = "datacube-sites/1";
    private final Path file;
    private volatile Snapshot current;
    private volatile String diskHash;

    public record Registration(ServiceBinding service, UUID revision, Set<String> queries) {
        public Registration { queries = Set.copyOf(queries); }
        public boolean permits(ApiTemplate template) {
            return template != null && template.risk() == ServiceBinding.Risk.QUERY && queries.contains(template.fingerprint());
        }
        @Override public String toString() { return service.caption(); }
    }

    public record Snapshot(List<Registration> services, List<ApiTemplate> templates) {
        public Snapshot {
            services = List.copyOf(services);
            templates = List.copyOf(templates);
            if (services.size() > 128 || templates.size() > 256) throw new IllegalArgumentException("现场或模板数量已达上限");
            var ids = new HashSet<String>();
            for (var entry : services) if (!ids.add(entry.service.key())) throw new IllegalArgumentException("存在重复现场");
            ids.clear();
            for (var t : templates) if (!ids.add(t.key())) throw new IllegalArgumentException("模板版本已存在，请另存新版本");
        }

        public Optional<Registration> find(String key) {
            return services.stream().filter(s -> s.service.key().equals(key)).findFirst();
        }

        public Optional<ApiTemplate> lastVersion(ApiTemplate template) {
            return templates.reversed().stream().filter(t ->
                    t.group().equals(template.group()) && t.name().equals(template.name())).findFirst();
        }
    }

    public ApiWorkspace(Path file) throws IOException {
        this.file = file.toAbsolutePath().normalize();
        reload();
    }

    public Snapshot snapshot() { return current; }

    public synchronized void reload() throws IOException {
        String text = diskText();
        Snapshot parsed = text == null ? new Snapshot(List.of(), List.of(ApiTemplate.sample())) : decode(text);
        diskHash = hash(text);
        current = parsed;
    }

    public synchronized void add(ApiTemplate template) throws IOException {
        write(snapshot -> {
            var entries = new ArrayList<>(snapshot.templates);
            entries.add(template);
            return new Snapshot(snapshot.services, entries);
        });
    }

    public synchronized void addReviewed(ApiTemplate template, Snapshot reviewed) throws IOException {
        if (current != reviewed) throw new IllegalArgumentException("预览后本机目录已变化，请重新核对版本和许可");
        add(template);
    }

    /** Check the entire selection against the reviewed snapshot before a single atomic catalog update. */
    public synchronized int install(TemplateBundle bundle, Snapshot reviewed) throws IOException {
        if (current != reviewed) throw new IllegalArgumentException("预览后本机目录已变化，请重新核对联调包");
        var next = new ArrayList<>(reviewed.templates);
        for (var item : bundle.items()) {
            switch (item.status(reviewed)) {
                case CONFLICT -> throw new IllegalArgumentException("存在同版本冲突，未导入联调包");
                case NEW -> next.add(item.template());
                case SAME -> { }
            }
        }
        int added = next.size()-reviewed.templates.size();
        if (added != 0) write(snapshot -> new Snapshot(snapshot.services,next));
        else if (!diskHash.equals(hash(diskText()))) throw new IOException("工作区已变更，请重载");
        return added;
    }

    /** Any re-binding revokes old approvals even if the previous address is later restored. */
    public synchronized Registration register(ServiceBinding service, Registration replacing) throws IOException {
        Registration created = new Registration(service, UUID.randomUUID(), Set.of());
        write(snapshot -> {
            var list = new ArrayList<>(snapshot.services);
            if (!Objects.equals(snapshot.find(service.key()).orElse(null), replacing)) {
                throw new IllegalArgumentException("现场配置已变化，请重新选择或使用不同名称");
            }
            list.remove(replacing);
            list.add(created);
            return new Snapshot(list, snapshot.templates);
        });
        return created;
    }

    public synchronized void remove(Registration entry) throws IOException {
        write(snapshot -> {
            var list = new ArrayList<>(snapshot.services);
            if (!list.remove(entry)) throw new IllegalArgumentException("现场配置已变化");
            return new Snapshot(list, snapshot.templates);
        });
    }

    public synchronized Registration allowQuery(Registration entry, ApiTemplate template, boolean allow) throws IOException {
        if (!isCurrent(entry) || !current.templates.contains(template) || template.risk() != ServiceBinding.Risk.QUERY
                || entry.service.environment() != ServiceBinding.Environment.PRODUCTION) {
            throw new IllegalArgumentException("请选择已登记的生产现场和本机查询模板");
        }
        var grants = new LinkedHashSet<>(entry.queries);
        if (allow) grants.add(template.fingerprint());
        else grants.remove(template.fingerprint());
        var updated = new Registration(entry.service, UUID.randomUUID(), grants);
        write(snapshot -> {
            var list = new ArrayList<>(snapshot.services);
            list.set(list.indexOf(entry), updated);
            return new Snapshot(list, snapshot.templates);
        });
        return updated;
    }

    public boolean isCurrent(Registration entry) {
        return entry != null && current.find(entry.service.key()).filter(entry::equals).isPresent();
    }

    /** A transport worker calls this after confirmation and just before dispatch. */
    public boolean validOnDisk(Registration entry) {
        if (!isCurrent(entry)) return false;
        try { return hash(diskText()).equals(diskHash) && isCurrent(entry); }
        catch (IOException | RuntimeException failure) { return false; }
    }

    /** Quick/test callers cannot address a registered production service using a different label.
     * Compare only literal origins and decoded path segments. Never resolve hostnames to guess aliases. */
    public void checkDestination(Registration entry, ServiceBinding service, RequestRecipe request) {
        if (entry != null && (!isCurrent(entry) || !entry.service.equals(service))) {
            throw new IllegalArgumentException("现场已变化，请重新绑定");
        }
        if (service.environment() == ServiceBinding.Environment.PRODUCTION) {
            if (entry == null) throw new IllegalArgumentException("请选择已登记的生产服务");
            return;
        }
        var target = service.destination(request);
        for (var item : current.services()) {
            if (item.service.environment() != ServiceBinding.Environment.PRODUCTION) continue;
            var production = java.net.URI.create(item.service.baseUrl());
            if (port(production) != port(target) || !host(production).equals(host(target))) continue;
            String root = production.getPath().toLowerCase(Locale.ROOT);
            String path = target.getPath().toLowerCase(Locale.ROOT);
            if (entry == null || root.isEmpty() || path.equals(root) || path.startsWith(root+"/")) {
                throw new IllegalArgumentException("目标与已登记的生产服务重合，请选择生产现场和已核准的查询模板");
            }
        }
    }

    private static int port(java.net.URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : uri.getScheme().equals("https") ? 443 : 80;
    }

    private static String host(java.net.URI uri) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0,host.length()-1);
        try { return java.net.InetAddress.ofLiteral(host).getHostAddress(); }
        catch (IllegalArgumentException e) { return host; }
    }

    /** Re-read the registry even for a quick request, since a production entry may have been added. */
    public boolean validDestination(Registration entry, ServiceBinding service, RequestRecipe request) {
        try {
            String expected = diskHash;
            checkDestination(entry,service,request);
            if (!hash(diskText()).equals(expected) || !expected.equals(diskHash)) return false;
            checkDestination(entry,service,request);
            return true;
        } catch (IOException | RuntimeException failure) { return false; }
    }

    public final class QueryPermit {
        private final Registration entry;
        private final ApiTemplate template;
        private QueryPermit(Registration entry, ApiTemplate template) {
            this.entry = entry;
            this.template = template;
        }
        public boolean covers(ServiceBinding service, RequestRecipe draft) {
            return !draft.slots().active() && entry.service.equals(service) && isCurrent(entry)
                    && entry.permits(template) && template.matches(draft);
        }
        public boolean valid() { return validOnDisk(entry); }
    }

    public QueryPermit permit(Registration entry, ApiTemplate template) {
        if (!isCurrent(entry) || !current.templates.contains(template) || !entry.permits(template)) {
            throw new IllegalArgumentException("该模板版本未获此现场的查询许可");
        }
        return new QueryPermit(entry, template);
    }

    private void write(UnaryOperator<Snapshot> change) throws IOException {
        Snapshot next = change.apply(current);
        String text = encode(next);
        byte[] bytes = JsonMessage.utf8(text, LIMIT);
        if (!decode(text).equals(next)) throw new IOException("工作区回读不一致");
        Path parent = file.getParent();
        Files.createDirectories(parent);
        Path lock = file.resolveSibling(file.getFileName() + ".lock");
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var held = channel.tryLock()) {
            if (held == null || !diskHash.equals(hash(diskText()))) throw new IOException("工作区已变更，请重载");
            Path staging = Files.createTempFile(parent, "api-", ".tmp");
            try {
                Files.write(staging, bytes, StandardOpenOption.TRUNCATE_EXISTING);
                Files.move(staging, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(staging); }
            diskHash = hash(text);
            current = next;
        } catch (OverlappingFileLockException e) {
            throw new IOException("工作区正由其他窗口保存");
        }
    }

    private String diskText() throws IOException {
        return Files.notExists(file, LinkOption.NOFOLLOW_LINKS) ? null : loadLocal(file, LIMIT);
    }

    private static String hash(String text) {
        return text == null ? "missing" : SignatureRule.sha256(JsonMessage.utf8(text, LIMIT));
    }

    private static String encode(Snapshot snapshot) {
        var root = JsonMessage.JSON.createObjectNode();
        root.put("format", FORMAT);
        var services = root.putArray("services");
        for (var r : snapshot.services) {
            var b = r.service;
            var row = services.addObject().put("site",b.site()).put("environment",b.environment().name())
                    .put("name",b.service()).put("url",b.baseUrl()).put("proxy",b.proxy())
                    .put("caFile",b.caFile()).put("caHash",b.caSha256()).put("sqlId",b.sqlConnection())
                    .put("redisId",b.redisConnection()).put("revision",r.revision.toString());
            var grants = row.putArray("queries");
            r.queries.stream().sorted().forEach(grants::add);
        }
        var templates = root.putArray("templates");
        for (var t : snapshot.templates) templates.add(document(t));
        return root.toString();
    }

    private static Snapshot decode(String text) throws IOException {
        try {
            var root = JsonMessage.parse(text,LIMIT);
            exact(root,"format","services","templates");
            if (!FORMAT.equals(value(root,"format")) || !root.get("services").isArray() || !root.get("templates").isArray()) {
                throw new IllegalArgumentException();
            }
            var templates = new ArrayList<ApiTemplate>();
            var known = new HashSet<String>();
            for (JsonNode t : root.get("templates")) {
                ApiTemplate template = parse(t);
                templates.add(template);
                if (template.risk() == ServiceBinding.Risk.QUERY) known.add(template.fingerprint());
            }
            var services = new ArrayList<Registration>();
            for (JsonNode n : root.get("services")) {
                exact(n,"site","environment","name","url","proxy","caFile","caHash","sqlId","redisId","revision","queries");
                var b = new ServiceBinding(value(n,"site"),ServiceBinding.Environment.valueOf(value(n,"environment")),
                        value(n,"name"),value(n,"url"),value(n,"proxy"),value(n,"caFile"),value(n,"caHash"),
                        value(n,"sqlId"),value(n,"redisId"));
                var grants = list(n,"queries");
                if (!known.containsAll(grants) || !grants.isEmpty() && b.environment() != ServiceBinding.Environment.PRODUCTION) {
                    throw new IllegalArgumentException();
                }
                services.add(new Registration(b, UUID.fromString(value(n,"revision")), Set.copyOf(grants)));
            }
            return new Snapshot(services,templates);
        } catch (RuntimeException e) {
            throw new IOException("工作区格式错误，未加载或覆盖");
        }
    }
}
