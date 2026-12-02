package com.datacube.agent.catalog;

import com.datacube.service.PreviewJdbcFixture;
import com.datacube.service.StructureJdbcRows;
import com.datacube.spi.*;
import com.datacube.spi.model.TableRef;
import java.lang.reflect.*;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.StampedLock;

/** A second synthetic session can rename/recreate either table. Readers pin both current names until rollback. */
public final class SyntheticRelationBinding implements AgentRelationBinding {
    private final String schema;
    private final StampedLock namespace = new StampedLock();
    private final Map<TableRef,Long> current = new HashMap<>();
    private final Map<Connection,Long> held = Collections.synchronizedMap(new IdentityHashMap<>());
    final AtomicInteger pins = new AtomicInteger();

    public static void configureKeys(PreviewJdbcFixture jdbc,boolean binding) {
        jdbc.catalog.structure=object->{
            var rows=RelationStructureReviewTest.structure(jdbc.catalog.type,object,"UK");
            rows.stream().filter(row->"KEY_MEMBER".equals(row.get("row_kind"))).forEach(row->row.put("enforcement","ENABLED"));
            return rows;
        };
        if (binding) new SyntheticRelationBinding(jdbc);
    }

    SyntheticRelationBinding(PreviewJdbcFixture jdbc) { this(jdbc,"s"); }

    public SyntheticRelationBinding(PreviewJdbcFixture jdbc,String schema) {
        this.schema=schema;
        for (String name : List.of("object0","object1")) current.put(new TableRef(schema,name),StructureJdbcRows.id(name));
        var original = jdbc.catalog.provider;
        jdbc.catalog.provider = (DatabaseProvider)Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DatabaseProvider.class, AgentRelationBinding.class}, (p,m,a) ->
                        invoke(m.getDeclaringClass() == AgentRelationBinding.class ? this : original,m,a));
        var decorate = jdbc.catalog.connectionAdapter;
        jdbc.catalog.connectionAdapter = raw -> {
            var connection = decorate.apply(raw);
            return (Connection)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{Connection.class},(p,m,a) -> {
                Object result = invoke(connection,m,a);
                if (m.getName().equals("rollback") || m.getName().equals("close")) {
                    Long stamp = held.remove(p);
                    if (stamp != null) namespace.unlockRead(stamp);
                }
                return result;
            });
        };
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try { return method.invoke(target,args); }
        catch (InvocationTargetException e) { throw e.getCause(); }
    }

    @Override public void pinRelation(Connection connection, ObjectIdentity source, ObjectIdentity target,
                                      SqlExecutionControl control, Runnable check) throws SQLException {
        check.run();
        long stamp = namespace.tryReadLock();
        if (stamp == 0) throw new SQLException("DDL in progress");
        try {
            if (!Objects.equals(current.get(source.table()),source.nativeId())
                    || !Objects.equals(current.get(target.table()),target.nativeId())) throw new ObjectChanged();
            held.put(connection,stamp);
            pins.incrementAndGet();
        } catch (Throwable e) {
            namespace.unlockRead(stamp);
            throw e;
        }
    }

    boolean replace(String name) {
        long stamp = namespace.tryWriteLock();
        if (stamp == 0) return false;
        try {
            var table = new TableRef(schema,name);
            current.compute(table,(k,v) -> Objects.requireNonNull(v) + 1);
            return true;
        } finally { namespace.unlockWrite(stamp); }
    }
}
