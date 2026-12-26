package com.datacube.service;

import com.datacube.config.CredentialCipher;
import com.datacube.redis.RedisSession;
import com.datacube.redis.RedisSessionManager;
import com.datacube.spi.ConnectionFactory;
import com.datacube.spi.DatabaseProvider;
import com.datacube.spi.ProviderRegistry;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.ConnectionSafetyOptions;
import com.datacube.spi.model.DbType;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * 连接管理：按 connId 惰性建连并缓存，提供释放/关闭/测试。
 *
 * <p>经 {@link ProviderRegistry} 取对应 {@link DatabaseProvider} 的
 * {@link ConnectionFactory}；解密后的明文密码经临时 props 传给工厂，
 * 保证 provider 层不接触加密细节。
 */
public final class ConnectionManager {

    private static final Logger LOG = Logger.getLogger(ConnectionManager.class.getName());

    private final CredentialCipher cipher;
    private final RedisSessionManager redis;
    private final Function<DbType, DatabaseProvider> providerResolver;
    private final Map<String, ConnConfig> configs = new LinkedHashMap<>();
    private final Map<String, Connection> live = new HashMap<>();
    private final Map<String, Long> configVersions = new HashMap<>();
    private long nextConfigVersion;
    private final Map<String, java.util.Set<Runnable>> configListeners = new HashMap<>();
    private final Map<String, DatabaseProvider> exportProviders = new HashMap<>();
    private final Map<String, java.util.Set<Runnable>> exportListeners = new HashMap<>();
    private final Map<String, AgentIdentity> agentIdentities = new HashMap<>();

    private static final class AgentIdentity {
        final ConnConfig config;
        final DatabaseProvider provider;
        final java.util.concurrent.atomic.AtomicBoolean valid = new java.util.concurrent.atomic.AtomicBoolean(true);
        final java.util.concurrent.ConcurrentLinkedQueue<Runnable> intents = new java.util.concurrent.ConcurrentLinkedQueue<>();
        AgentIdentity(ConnConfig config, DatabaseProvider provider) { this.config=config; this.provider=provider; }
        void invalidate() {
            if(valid.getAndSet(false))for(Runnable intent:intents)try{intent.run();}catch(RuntimeException ignored){/* Intent cannot veto revocation. */}
        }
    }

    /** Host capability: no configuration or credential accessors, and no manager lock on current(). */
    public final class AgentReadTarget {
        private final AgentIdentity identity;
        private AgentReadTarget(AgentIdentity identity) { this.identity=identity; }
        public DbType type() { return identity.config.type(); }
        public boolean current() {
            if (!identity.valid.get()) return false;
            try {
                if (providerResolver.apply(type()) != identity.provider) identity.invalidate();
            } catch (RuntimeException unavailable) { identity.invalidate(); }
            return identity.valid.get();
        }
        /** Trusted host intent only: atomic stores, no JDBC, waits, user dispatch or manager locking. */
        public AutoCloseable whenInvalidated(Runnable intent) {
            Objects.requireNonNull(intent);identity.intents.add(intent);
            if(!current())intent.run(); // Add then inspect: no capture-to-subscribe gap and no manager monitor.
            return ()->identity.intents.remove(intent);
        }
        public java.util.Optional<com.datacube.spi.AgentRelationBinding> relationBinding() {
            return identity.provider instanceof com.datacube.spi.AgentRelationBinding binding
                    ? java.util.Optional.of(binding) : java.util.Optional.empty();
        }
        public Connection openDedicated() throws SQLException {
            if (!current()) throw new SQLException("Agent target changed");
            return ConnectionManager.this.openDedicated(identity.config, identity.provider);
        }
        public void readObjectNames(Connection connection,String schema,int maxRows,
                                    com.datacube.spi.SqlExecutionControl control,Runnable checkCurrent,
                                    com.datacube.spi.MetadataReader.ObjectNameConsumer consumer) throws SQLException {
            identity.provider.metadataReader(connection).visitTableAndViewNames(schema,maxRows,control,checkCurrent,consumer);
        }
        public void readObjectStructure(Connection connection,com.datacube.spi.model.TableRef object,int maxRows,
                com.datacube.spi.SqlExecutionControl control,Runnable checkCurrent,
                com.datacube.spi.MetadataReader.StructureConsumer consumer)throws SQLException {
            identity.provider.metadataReader(connection).visitObjectStructure(object,maxRows,control,checkCurrent,consumer);
        }
        public void readAgentObjectNames(Connection connection,String schema,int maxRows,
                com.datacube.spi.SqlExecutionControl control,Runnable checkCurrent,
                com.datacube.spi.MetadataReader.AgentObjectConsumer consumer)throws SQLException {
            identity.provider.metadataReader(connection).visitAgentObjectNames(schema,maxRows,control,checkCurrent,consumer);
        }
        @Override public String toString() { return "AgentReadTarget[host-owned]"; }
    }

    /** Capture and invalidation share the existing manager monitor; invalidation only sets intent. */
    public synchronized AgentReadTarget captureAgentRead(String connectionId) {
        ConnConfig config=requireConfig(connectionId);
        if (config.type()==DbType.REDIS) throw new IllegalArgumentException("Relational target required");
        DatabaseProvider provider=provider(config);
        AgentIdentity identity=agentIdentities.get(connectionId);
        if (identity==null || !identity.valid.get() || !identity.config.equals(config) || identity.provider!=provider) {
            invalidateAgent(connectionId);
            identity=new AgentIdentity(config,provider); agentIdentities.put(connectionId,identity);
        }
        return new AgentReadTarget(identity);
    }

    private void invalidateAgent(String connectionId) {
        AgentIdentity identity=agentIdentities.remove(connectionId);
        if (identity!=null) identity.invalidate();
    }

    public ConnectionManager(CredentialCipher cipher) {
        this(cipher, ProviderRegistry::forType);
    }

    ConnectionManager(
            CredentialCipher cipher,
            Function<DbType, DatabaseProvider> providerResolver) {
        this.cipher = cipher;
        this.redis = new RedisSessionManager(cipher);
        this.providerResolver = Objects.requireNonNull(providerResolver, "providerResolver");
    }

    /** 凭据加解密器（供 UI 编辑连接时加密密码复用）。 */
    public CredentialCipher cipher() {
        return cipher;
    }

    /** 注册/更新连接配置（供 acquire 惰性建连使用）。 */
    public synchronized void register(ConnConfig cfg) {
        ConnConfig previous = configs.get(cfg.id());
        AgentIdentity agent=agentIdentities.get(cfg.id());
        if (agent!=null && (!agent.config.equals(cfg) || cfg.type()==DbType.REDIS
                || agent.provider!=providerResolver.apply(cfg.type()))) invalidateAgent(cfg.id());
        DatabaseProvider recorded = exportProviders.get(cfg.id());
        boolean providerChanged = recorded != null && (cfg.type() == DbType.REDIS
                || recorded != providerResolver.apply(cfg.type()));
        boolean changed = !cfg.equals(previous) || providerChanged;
        if (changed) {
            configVersions.put(cfg.id(), ++nextConfigVersion);
            exportProviders.remove(cfg.id());
            // Intent only; wake export cancellation before a legacy shared close can block.
            notifyExportChanged(cfg.id());
        }
        if (previous != null && !previous.equals(cfg)) release(cfg.id());
        configs.put(cfg.id(), cfg);
        if (cfg.type() == DbType.REDIS) redis.register(cfg);
        if (changed) notifyConfigChanged(cfg.id());
    }

    /** 移除配置并关闭其活动连接。 */
    public synchronized void unregister(String connId) {
        configVersions.put(connId, ++nextConfigVersion);
        exportProviders.remove(connId);
        notifyExportChanged(connId);
        release(connId);
        redis.unregister(connId);
        configs.remove(connId);
        notifyConfigChanged(connId);
    }

    public synchronized ExportTarget captureExport(String connId) {
        ConnConfig cfg=requireConfig(connId);
        DatabaseProvider snapshot=provider(cfg);
        exportProviders.put(connId,snapshot);
        return new ExportTarget(this,cfg,snapshot,configVersions.getOrDefault(connId,-1L));
    }
    synchronized boolean exportCurrent(ExportTarget target) {
        if(!target.belongsTo(this))return false;
        ConnConfig cfg=target.config();
        return cfg.equals(configs.get(cfg.id())) && target.version()==configVersions.getOrDefault(cfg.id(),-1L)
                && target.provider()==providerResolver.apply(cfg.type());
    }
    synchronized AutoCloseable subscribeExport(ExportTarget target,Runnable intent) {
        Objects.requireNonNull(intent);
        if(!target.belongsTo(this))throw new IllegalArgumentException("Export target authority changed");
        String id=target.config().id();
        exportListeners.computeIfAbsent(id,ignored->new java.util.HashSet<>()).add(intent);
        if(!exportCurrent(target))intent.run(); // Closes the capture/subscribe window while still under the same lock.
        var removed=new java.util.concurrent.atomic.AtomicBoolean();
        return ()->{if(removed.compareAndSet(false,true))synchronized(ConnectionManager.this){
            var listeners=exportListeners.get(id);
            if(listeners!=null){listeners.remove(intent);if(listeners.isEmpty())exportListeners.remove(id);}
        }};
    }

    public synchronized ConnConfig config(String connId) {
        return configs.get(connId);
    }

    public synchronized WriteTarget writeTarget(String connId) {
        return writeTarget(requireConfig(connId));
    }

    synchronized WriteTarget writeTarget(ConnConfig snapshot) {
        if (snapshot.type() == DbType.REDIS) throw new IllegalStateException("Redis 不使用关系库写入门禁");
        long version = configVersions.getOrDefault(snapshot.id(), -1L);
        return new WriteTarget(snapshot, () -> {
            synchronized (ConnectionManager.this) {
                if (!snapshot.equals(configs.get(snapshot.id()))
                        || version != configVersions.getOrDefault(snapshot.id(), -1L)) {
                    throw new IllegalStateException(WriteTarget.CHANGED);
                }
            }
        }, callback -> {
            synchronized (ConnectionManager.this) {
                configListeners.computeIfAbsent(snapshot.id(), ignored -> new java.util.HashSet<>()).add(callback);
            }
            return () -> {
                synchronized (ConnectionManager.this) {
                    var listeners = configListeners.get(snapshot.id());
                    if (listeners != null) {
                        listeners.remove(callback);
                        if (listeners.isEmpty()) configListeners.remove(snapshot.id());
                    }
                }
            };
        }, this);
    }

    private void notifyConfigChanged(String id) {
        for (Runnable callback : java.util.List.copyOf(configListeners.getOrDefault(id, java.util.Set.of()))) {
            try { callback.run(); }
            catch (RuntimeException ignored) { LOG.fine("连接安全状态通知失败"); }
        }
    }
    private void notifyExportChanged(String id) {
        for (Runnable intent : java.util.List.copyOf(exportListeners.getOrDefault(id, java.util.Set.of()))) {
            try { intent.run(); }
            catch (RuntimeException ignored) { LOG.fine("导出目标通知失败"); }
        }
    }

    synchronized long configVersion(ConnConfig snapshot) {
        if (!snapshot.equals(configs.get(snapshot.id()))) throw new IllegalStateException(WriteTarget.CHANGED);
        return configVersions.getOrDefault(snapshot.id(), -1L);
    }

    @FunctionalInterface interface DedicatedWrite<T> {
        T run(Connection connection, DatabaseProvider provider) throws SQLException;
    }

    <T> WriteOperation<T> prepareWrite(WriteTarget target, String operation, String scope,
                                     DedicatedWrite<T> action) {
        if (!target.belongsTo(this)) throw new IllegalArgumentException("写入目标不属于当前连接管理器");
        return new WriteOperation<>(target, operation, scope, revalidate -> {
            revalidate.run();
            DatabaseProvider provider = provider(target.config());
            try (Connection connection = openDedicated(target.config(), provider)) {
                revalidate.run();
                if (!connection.getAutoCommit()) {
                    throw new SQLException("新写入连接必须处于自动提交模式");
                }
                revalidate.run();
                return action.run(connection, provider);
            }
        });
    }

    /** 该 connId 当前是否持有活动连接（供 UI 判断是否可断开）。 */
    public synchronized boolean isConnected(String connId) {
        return live.containsKey(connId) || redis.isConnected(connId);
    }

    /** 该 connId 对应的 provider。 */
    public synchronized DatabaseProvider provider(String connId) {
        return provider(requireConfig(connId));
    }

    /** Resolves a provider from one immutable config snapshot without consulting the registry. */
    DatabaseProvider provider(ConnConfig configSnapshot) {
        ConnConfig cfg = Objects.requireNonNull(configSnapshot, "configSnapshot");
        if (cfg.type() == DbType.REDIS) {
            throw new IllegalStateException("Redis 不使用 JDBC DatabaseProvider");
        }
        return providerResolver.apply(cfg.type());
    }

    /** 惰性建连并按 connId 缓存；已有有效连接直接复用。 */
    public synchronized Connection acquire(String connId) throws SQLException {
        ConnConfig cfg = requireConfig(connId);
        if (cfg.type() == DbType.REDIS) {
            throw new IllegalStateException("Redis 连接不能通过 JDBC acquire 获取；请使用 acquireRedis");
        }
        Connection existing = live.get(connId);
        if (existing != null && isValid(existing)) {
            return existing;
        }
        if (existing != null) {
            closeQuietly(existing);
            live.remove(connId);
        }
        DatabaseProvider provider = providerResolver.apply(cfg.type());
        Connection conn = provider.connectionFactory().open(withPlainPassword(cfg));
        live.put(connId, conn);
        return conn;
    }

    /** 创建不进入共享缓存、由调用方独占并负责关闭的 JDBC 连接。 */
    public Connection openDedicated(String connId) throws SQLException {
        ConnConfig cfg;
        synchronized (this) {
            cfg = requireConfig(connId);
        }
        return openDedicated(cfg);
    }

    /**
     * Opens a caller-owned connection from one immutable config snapshot without consulting the
     * mutable connection registry.
     */
    public Connection openDedicated(ConnConfig configSnapshot) throws SQLException {
        ConnConfig cfg = Objects.requireNonNull(configSnapshot, "configSnapshot");
        if (cfg.type() == DbType.REDIS) {
            throw new IllegalStateException("Redis 连接不能创建 JDBC 编辑器会话");
        }
        DatabaseProvider provider = provider(cfg);
        return openDedicated(cfg, provider);
    }

    /** 为 SQL 编辑器创建一个拥有独立 JDBC 连接生命周期的新会话。 */
    public synchronized JdbcEditorSession openEditorSession(String connId) {
        return openEditorSession(requireConfig(connId));
    }

    /**
     * Creates an editor session from one immutable config snapshot without consulting the registry.
     * Provider, credentials, safety policy and SQL runner are all derived from that same snapshot.
     */
    public synchronized JdbcEditorSession openEditorSession(ConnConfig configSnapshot) {
        ConnConfig cfg = Objects.requireNonNull(configSnapshot, "configSnapshot");
        if (cfg.type() == DbType.REDIS) {
            throw new IllegalStateException("Redis 不使用 JDBC DatabaseProvider");
        }
        DatabaseProvider provider = provider(cfg);
        return openEditorSession(cfg, provider);
    }

    JdbcEditorSession openEditorSession(ConnConfig cfg, DatabaseProvider provider) {
        Objects.requireNonNull(cfg, "configSnapshot");
        Objects.requireNonNull(provider, "providerSnapshot");
        ConnectionSafetyOptions safety = ConnectionSafetyOptions.from(cfg);
        return new JdbcEditorSession(cfg.id(), safety,
                () -> openDedicated(cfg, provider), provider.sqlRunner(), writeTarget(cfg));
    }

    /** 释放指定连接。 */
    public synchronized void release(String connId) {
        invalidateAgent(connId); // Before a legacy shared close can block while holding the monitor.
        Connection conn = live.remove(connId);
        if (conn != null) closeQuietly(conn);
        redis.release(connId);
    }

    /** 关闭全部活动连接（应用退出时调用）。 */
    public synchronized void closeAll() {
        for (AgentIdentity identity:agentIdentities.values()) identity.invalidate();
        agentIdentities.clear();
        for (Connection c : live.values()) closeQuietly(c);
        live.clear();
        redis.closeAll();
    }

    /**
     * 测试连接（不缓存）。
     *
     * @return {@code null} 表示成功；否则返回错误消息。
     */
    public String test(ConnConfig cfg) {
        if (cfg.type() == DbType.REDIS) return redis.test(cfg);
        DatabaseProvider provider = providerResolver.apply(cfg.type());
        return provider.connectionFactory().test(withPlainPassword(cfg));
    }

    /** 获取按连接 ID 缓存的 Redis 会话（供连接树等短操作使用）。 */
    public RedisSession acquireRedis(String connId) {
        ConnConfig cfg = requireConfig(connId);
        if (cfg.type() != DbType.REDIS) throw new IllegalStateException("不是 Redis 连接: " + connId);
        return redis.acquire(connId);
    }

    /** 为键浏览器/控制台标签创建 DB 隔离的 Redis 会话，调用方负责关闭。 */
    public RedisSession openRedisSession(String connId, int database) {
        ConnConfig cfg = requireConfig(connId);
        if (cfg.type() != DbType.REDIS) throw new IllegalStateException("不是 Redis 连接: " + connId);
        return redis.openSession(connId, database);
    }

    /** Open a dedicated Redis read session only for the unchanged site binding. */
    public RedisSession openCheckedRedisSession(ConnConfig expected) {
        if (expected.type() != DbType.REDIS || !expected.equals(config(expected.id()))) {
            throw new IllegalStateException("Redis 连接已变化");
        }
        return redis.openCheckedSession(expected);
    }

    /** 关闭并解除一个独立 Redis 标签会话的生命周期跟踪。 */
    public void closeRedisSession(RedisSession session) {
        redis.closeIndependent(session);
    }

    // ---------- 内部 ----------

    private synchronized ConnConfig requireConfig(String connId) {
        ConnConfig cfg = configs.get(connId);
        if (cfg == null) throw new IllegalStateException("未注册的连接: " + connId);
        return cfg;
    }

    /** 将解密后的明文密码放入临时 props（key {@code __plainPassword}）。 */
    private ConnConfig withPlainPassword(ConnConfig cfg) {
        String plain = cipher.decrypt(cfg.encryptedPassword());
        Map<String, String> props = new HashMap<>(cfg.props());
        props.put("__plainPassword", plain);
        return new ConnConfig(cfg.id(), cfg.name(), cfg.type(), cfg.host(), cfg.port(),
                cfg.database(), cfg.username(), cfg.encryptedPassword(), props);
    }

    public Connection openDedicated(ConnConfig cfg, DatabaseProvider provider) throws SQLException {
        return provider.connectionFactory().open(withPlainPassword(cfg));
    }

    private static boolean isValid(Connection c) {
        try {
            return !c.isClosed() && c.isValid(2);
        } catch (SQLException e) {
            return false;
        }
    }

    private static void closeQuietly(Connection c) {
        try {
            c.close();
        } catch (SQLException e) {
            LOG.fine("关闭连接异常");
        }
    }
}
