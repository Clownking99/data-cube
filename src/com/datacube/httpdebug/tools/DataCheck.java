package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.redis.RedisSession;
import com.datacube.service.ConnectionManager;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;

import java.io.IOException;
import java.io.Reader;
import java.math.BigDecimal;
import java.sql.*;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Host-generated read-only status lookup. No pasted SQL, commands, patterns, or shared transactions. */
public final class DataCheck {
    public enum Kind { TEXT, NUMBER }

    public record Lookup(String schema, String table, String keyColumn, String statusColumn, Kind kind) {
        public Lookup {
            for (String identifier : java.util.List.of(schema,table,keyColumn,statusColumn)) {
                if (!identifier.matches("[\\p{L}_][\\p{L}\\p{N}_$]{0,62}")) {
                    throw new IllegalArgumentException("请逐项填写简单标识符，按数据库实际大小写，不含引号或表达式");
                }
            }
            Objects.requireNonNull(kind);
        }

        public String sql(DbType type) {
            if (type != DbType.POSTGRESQL && type != DbType.ORACLE) throw new IllegalArgumentException("需要关系型连接");
            return "SELECT t.\"" + statusColumn + "\" FROM \"" + schema + "\".\"" + table
                    + "\" t WHERE t.\"" + keyColumn + "\" = ?" +
                    (type == DbType.ORACLE ? " AND ROWNUM <= 21" : " LIMIT 21");
        }
    }

    /** Closed vocabulary for optional disclosure. Never derive this by parsing the local result text. */
    public sealed interface Facts permits Rows, Cache {
        String summary();
    }

    public record Rows(DbType type, int visible, boolean moreRows, boolean clippedCell) implements Facts {
        public Rows {
            if ((type != DbType.ORACLE && type != DbType.POSTGRESQL) || visible < 0 || visible > 20
                    || moreRows && visible != 20) throw new IllegalArgumentException();
        }
        @Override public String summary() {
            return type.name()+" · 当前账号"+(moreRows ? "至少可见 21 行，已截断" : "可见 "+visible+" 行")
                    +(clippedCell ? " · 单元格已截断" : "")
                    +(visible == 0 ? "。没有可见行不能证明远端未处理。" : "。仅代表本次只读观察。");
        }
    }

    public enum Cache implements Facts {
        INVISIBLE("键不可见"), PERSISTENT("无过期时间"), EXPIRING("有过期时间");
        private final String label;
        Cache(String label) { this.label = label; }
        @Override public String summary() {
            return "Redis · 读取 TTL 时"+label+"。未读取键值，不能据此判定远端处理结果。";
        }
    }

    public record Observation(Instant time, String result, Facts facts) {
        @Override public String toString() { return time + " · 只读观察"; }
    }

    public static void validate(ServiceBinding binding, ConnConfig config, boolean redis) {
        String id = redis ? binding.redisConnection() : binding.sqlConnection();
        if (config == null || id.isEmpty() || !id.equals(config.id()) || redis != (config.type() == DbType.REDIS)) {
            throw new IllegalArgumentException("请在现场服务中关联当前数据源");
        }
        String actual = config.props().get("environment");
        boolean matches = switch (binding.environment()) {
            case PRODUCTION -> "PRODUCTION".equals(actual);
            case TEST -> "TEST".equals(actual) || "DEVELOPMENT".equals(actual);
            case STAGING -> "TEST".equals(actual);
            case UNBOUND -> false;
        };
        if (!matches) throw new IllegalArgumentException("数据源环境未标注或与现场不符，请先核对连接环境");
    }

    private final SqlExecutionControl control = new SqlExecutionControl();
    private final AtomicBoolean used = new AtomicBoolean();
    private volatile RedisSession active;
    private boolean finished;
    private CompletableFuture<Void> cancelling;

    /** Only publish cancellation from the FX thread. Driver cancellation and joins can block. */
    public synchronized void cancel() {
        if (finished || cancelling != null) return;
        control.requestCancellation();
        var done = new CompletableFuture<Void>();
        cancelling = done;
        var session = active;
        Thread.startVirtualThread(() -> {
            try {
                if (session != null) session.close();
                control.cancel();
                done.complete(null);
            } catch (Throwable error) { done.completeExceptionally(new IllegalStateException("取消未确认")); }
        });
    }

    private void finish() {
        CompletableFuture<Void> wait;
        synchronized (this) { finished = true; wait = cancelling; }
        if (wait != null) wait.join();
    }

    private void check() {
        if (control.cancellationRequested() || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    public static void validateValue(Lookup lookup, String value) {
        boolean redis = lookup == null;
        if (value == null || value.isBlank() || value.length() > 512 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("请提供 1 至 512 个字符的精确业务值");
        }
        if (redis && (value.contains("*") || value.contains("?"))) {
            throw new IllegalArgumentException("只支持精确 Redis 键");
        }
        if (!redis && lookup.kind() == Kind.NUMBER && !value.matches("-?[0-9]{1,38}(?:\\.[0-9]{1,18})?")) {
            throw new IllegalArgumentException("数值参数格式错误");
        }
    }

    public Observation run(ConnectionManager manager, ServiceBinding binding, ConnConfig target,
                           Lookup lookup, String value, BooleanSupplier valid)
            throws SQLException, IOException {
        if (!used.compareAndSet(false,true)) throw new IllegalStateException("本次核对已经执行");
        boolean redis = lookup == null;
        validate(binding,target,redis);
        validateValue(lookup,value);
        try {
            check();
            if (!valid.getAsBoolean() || !target.equals(manager.config(target.id()))) throw new IllegalStateException("连接已变化");
            Observation result;
            if (redis) {
                var session = manager.openCheckedRedisSession(target);
                active = session;
                try {
                    check();
                    if (!valid.getAsBoolean() || !target.equals(manager.config(target.id()))) throw new IllegalStateException();
                    String type = session.type(value);
                    check();
                    if (!valid.getAsBoolean() || !target.equals(manager.config(target.id()))) throw new IllegalStateException();
                    long ttl = session.ttl(value);
                    check();
                    result = redisResult(type,ttl);
                } finally { active = null; manager.closeRedisSession(session); }
            } else {
                try (var connection = manager.openDedicated(target)) {
                    if (!valid.getAsBoolean() || !target.equals(manager.config(target.id()))) throw new IllegalStateException();
                    result = read(connection, target.type(), lookup, value);
                }
            }
            check();
            if (!valid.getAsBoolean() || !target.equals(manager.config(target.id()))) throw new IllegalStateException("绑定已变化");
            return result;
        } finally { finish(); }
    }

    static Observation redisResult(String type, long ttl) {
        if (type == null || !type.matches("[a-zA-Z0-9_-]{1,64}") || ttl < -2) {
            throw new IllegalArgumentException("Redis 无法确认返回值");
        }
        return new Observation(Instant.now(),"TYPE  "+type+"\nTTL  "+
                (ttl == -2 ? "读取 TTL 时键不可见" : ttl == -1 ? "无过期时间" : ttl+" 秒")
                + "\n两次独立读取，期间状态可能变化。未读取键值。",
                ttl == -2 ? Cache.INVISIBLE : ttl == -1 ? Cache.PERSISTENT : Cache.EXPIRING);
    }

    private void configure(Connection c, String text) throws SQLException {
        check();
        try (Statement setup = c.createStatement()) {
            var owner = control.activate(setup,10);
            try {
                control.ensureNotCancelled(owner);
                if (setup.execute(text)) throw new SQLException("UNEXPECTED_SETUP_RESULT");
            } finally { control.release(owner); }
        }
    }

    Observation read(Connection c, DbType type, Lookup lookup, String value) throws SQLException, IOException {
        String sql = lookup.sql(type);
        check();
        c.setAutoCommit(false);
        try {
            if (c.getAutoCommit()) throw new SQLException("TRANSACTION_REQUIRED");
            configure(c,"SET TRANSACTION READ ONLY");
            if (type == DbType.POSTGRESQL) configure(c,"SET LOCAL search_path = pg_catalog");
            check();
            if (c.getAutoCommit()) throw new SQLException("READ_ONLY_TRANSACTION_REQUIRED");
            try (PreparedStatement s = c.prepareStatement(sql,ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY)) {
                s.setMaxRows(21);
                s.setFetchSize(21);
                if (lookup.kind() == Kind.NUMBER) s.setBigDecimal(1,new BigDecimal(value));
                else s.setString(1,value);
                var owner = control.activate(s,10);
                try {
                    if (!control.timeoutSupported()) throw new SQLException("QUERY_TIMEOUT_REQUIRED");
                    control.ensureNotCancelled(owner);
                    try (var rows = s.executeQuery()) { return inspect(rows,type); }
                } finally { control.release(owner); }
            }
        } finally { c.rollback(); }
    }

    private Observation inspect(ResultSet rows, DbType type) throws SQLException, IOException {
        var result = new StringBuilder();
        int count = 0;
        boolean clipped = false;
        boolean clippedCell = false;
        while (rows.next()) {
            check();
            if (count == 20) { clipped = true; break; }
            result.append(++count).append("   ");
            try (Reader reader = rows.getCharacterStream(1)) {
                if (reader == null) result.append("NULL");
                else {
                    var text = new StringBuilder();
                    while (text.length() <= 512) {
                        int ch = reader.read();
                        if (ch < 0) break;
                        text.append(Character.isISOControl(ch) ? ' ' : (char)ch);
                    }
                    if (text.length() > 512) {
                        clippedCell = true;
                        int end = Character.isHighSurrogate(text.charAt(511)) ? 511 : 512;
                        text.setLength(end);
                        text.append("…（单元格已截断）");
                    }
                    result.append(text);
                }
            }
            result.append('\n');
        }
        check();
        return new Observation(Instant.now(), "当前账号可见 "+count+" 行"+(clipped ? "（已截断）" : "")
                + "\n" + result + (count == 0 ? "没有可见行不能证明远端未处理。" : "仅代表本次只读观察。"),
                new Rows(type,count,clipped,clippedCell));
    }
}
