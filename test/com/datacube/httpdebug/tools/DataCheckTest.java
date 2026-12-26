package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.StringReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static com.datacube.httpdebug.tools.DataCheck.Kind;
import static org.junit.jupiter.api.Assertions.*;

class DataCheckTest {
    private static final DataCheck.Lookup PLAN = new DataCheck.Lookup("SCHEMA","ORDERS","ORDER_NO","STATUS",Kind.TEXT);

    @ParameterizedTest @ValueSource(strings={"","table;UPDATE","a b","x.y","a--","\"table\"","a()","a/b","a*","A\n"})
    void rejectsExpressionsBeforeOpeningConnections(String value) {
        assertThrows(IllegalArgumentException.class, () -> new DataCheck.Lookup(value,"b","c","d",Kind.TEXT));
    }

    @Test void dataSourceAndEnvironmentMustMatchAnExplicitReference() {
        var b = new ServiceBinding("A", ServiceBinding.Environment.PRODUCTION,"Order","https://example.invalid","","","","id","key");
        var db = new ConnConfig("id","DB",DbType.ORACLE,"127.0.0.1",1521,"test","user","", Map.of("environment","PRODUCTION"));
        DataCheck.validate(b,db,false);
        assertThrows(IllegalArgumentException.class, () -> DataCheck.validate(b,db,true));
        for (var props : List.of(Map.of("environment","TEST"),Map.of("environment","unknown"),Map.<String,String>of())) {
            var wrong = new ConnConfig("id","DB",db.type(),db.host(),db.port(),"test","user","",props);
            assertThrows(IllegalArgumentException.class, () -> DataCheck.validate(b,wrong,false));
        }
        assertThrows(IllegalArgumentException.class, () -> DataCheck.validate(b,null,false));
    }

    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void readOnlyQueryUsesABoundValueAndAlwaysRollsBack(DbType type) throws Exception {
        var h = new MockJdbc(21);
        String input = "SYNTHETIC ' ? ORDER";
        var observation = new DataCheck().read(h.connection(),type,PLAN,input);
        assertTrue(observation.result().contains("20 行（已截断）"));
        assertTrue(observation.result().contains("单元格已截断"));
        assertFalse(observation.result().contains("unread"));
        assertEquals("SET TRANSACTION READ ONLY", h.commands.getFirst());
        assertEquals(type == DbType.POSTGRESQL, h.commands.contains("SET LOCAL search_path = pg_catalog"));
        assertEquals(PLAN.sql(type),h.commands.getLast());
        assertFalse(h.commands.getLast().contains(input));
        assertEquals(input,h.value);
        assertEquals(21,h.max);
        assertTrue(h.rollback);
        assertTrue(h.rowsClosed);
        assertTrue(h.statementClosed);
    }

    @Test void emptyDoesNotClaimRemoteFailure() throws Exception {
        var result = new DataCheck().read(new MockJdbc(0).connection(),DbType.POSTGRESQL,PLAN,"one");
        assertTrue(result.result().contains("不能证明"));
        assertTrue(DataCheck.redisResult("string",-2).result().contains("不可见"));
        assertTrue(DataCheck.redisResult("hash",-1).result().contains("无过期时间"));
        assertThrows(IllegalArgumentException.class, () -> DataCheck.redisResult("bad\n",-1));
    }

    @Test void setupFailureAndCancellationDontFallThrough() {
        var mock = new MockJdbc(2);
        mock.failSetup = true;
        assertThrows(SQLException.class, () -> new DataCheck().read(mock.connection(),DbType.ORACLE,PLAN,"a"));
        assertTrue(mock.rollback);
        assertEquals(1,mock.commands.size());
        var check = new DataCheck();
        check.cancel();
        assertThrows(CancellationException.class, () -> check.read(mock.connection(),DbType.ORACLE,PLAN,"a"));
        assertEquals(1,mock.commands.size());
    }

    private static <T> T fake(Class<T> type, InvocationHandler call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},call));
    }

    private static class MockJdbc {
        final List<String> commands = new ArrayList<>();
        int max;
        boolean rollback, rowsClosed,statementClosed,failSetup;
        String value;
        final int rows;
        MockJdbc(int rows) { this.rows = rows; }

        Connection connection() {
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
                default -> throw new AssertionError(m);
            });
        }
    }
}
