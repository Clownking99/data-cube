package com.datacube.httpdebug.tools;

import java.io.StringReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Dedicated synthetic driver shared by protocol and desktop follow-up tests. */
public final class LookupJdbcFixture {
    private static <T> T fake(Class<T> type, InvocationHandler call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},call));
    }

    final List<String> commands = new ArrayList<>();
    int max;
    boolean rollback, rowsClosed,statementClosed,failSetup;
    String value;
    final int rows;
    public LookupJdbcFixture(int rows) { this.rows = rows; }

    public boolean closed() { return closed; }
    public boolean rolledBack() { return rollback; }
    public Object parameter() { return value; }
    private boolean closed;

    public Connection connection() {
        var index = new AtomicInteger();
        ResultSet data = fake(ResultSet.class,(p,m,a) -> switch(m.getName()) {
            case "next" -> index.incrementAndGet() <= rows;
            case "getCharacterStream" -> new StringReader(index.get()==21 ? "unread" : "X".repeat(600));
            case "close" -> { rowsClosed = true; yield null; }
            default -> throw new AssertionError(m);
        });
        Statement setup = fake(Statement.class,(p,m,a) -> switch (m.getName()) {
            case "setQueryTimeout", "close" -> null;
            case "execute" -> {
                commands.add((String)a[0]);
                if(failSetup) throw new SQLException();
                yield false;
            }
            default -> throw new AssertionError(m);
        });
        PreparedStatement select = fake(PreparedStatement.class,(p,m,a) -> switch (m.getName()) {
            case "setQueryTimeout","setFetchSize" -> null;
            case "setMaxRows" -> { max = (int)a[0]; yield null; }
            case "setString" -> { assertEquals(1,a[0]); value = (String)a[1]; yield null; }
            case "executeQuery" -> data;
            case "close" -> { statementClosed=true; yield null; }
            default -> throw new AssertionError(m);
        });
        return fake(Connection.class,(p,m,a) -> switch(m.getName()) {
            case "setAutoCommit" -> { assertEquals(false,a[0]); yield null; }
            case "getAutoCommit" -> false;
            case "createStatement" -> setup;
            case "prepareStatement" -> { commands.add((String)a[0]); yield select; }
            case "rollback" -> { rollback=true; yield null; }
            case "close" -> { closed=true; yield null; }
            default -> throw new AssertionError(m);
        });
    }
}
