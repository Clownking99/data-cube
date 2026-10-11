package com.datacube.service;

import com.datacube.config.DraftTestCipher;
import com.datacube.spi.*;
import com.datacube.spi.model.*;
import com.datacube.provider.oracle.OracleMetadataReader;
import com.datacube.provider.postgres.PgMetadataReader;
import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.IntFunction;

/** Synthetic JDBC only. Unknown API calls fail, rather than defaulting to an accidental success. */
public final class CatalogJdbcFixture {
    public final DbType type;
    public final ConnectionManager manager;
    public volatile DatabaseProvider provider;
    public final List<Owner> owners=new CopyOnWriteArrayList<>();
    public final AtomicInteger opens=new AtomicInteger(),prepares=new AtomicInteger(),executes=new AtomicInteger(),
            nextCalls=new AtomicInteger(),getters=new AtomicInteger(),cancels=new AtomicInteger();
    public volatile int rows=3,maxRows,timeout,failAt=-1;
    public volatile String sql,boundSchema,kind;
    public volatile IntFunction<String> name=i->"object"+i;
    public volatile String failure="";
    public volatile Runnable beforeResolve=()->{};
    public volatile MetadataReader metadata;
    public volatile Runnable beforeOpen=()->{},beforePrepare=()->{},beforeTimeout=()->{},beforeLimit=()->{},beforeBind=()->{},
            beforeExecute=()->{},beforeNext=()->{},beforeGet=()->{},beforeCancel=()->{},beforeClose=()->{},beforeStatementClose=()->{},beforeResultClose=()->{};
    public CatalogJdbcFixture(DbType type) {
        this.type=type;kind=type==DbType.ORACLE?"TABLE":"BASE TABLE";provider=newProvider();
        manager=new ConnectionManager(DraftTestCipher.create(),ignored->{beforeResolve.run();return provider;});manager.register(config("original"));
    }
    public ConnConfig config(String database) {
        return new ConnConfig("catalog","SYNTHETIC_PRIVATE_LABEL",type,"SYNTHETIC_PRIVATE_HOST",1,database,
                "SYNTHETIC_PRIVATE_USER","",Map.of("private","SYNTHETIC_PRIVATE_PROP"));
    }
    public DatabaseProvider newProvider() {
        ConnectionFactory factory=new ConnectionFactory() {
            public void ensureDriverLoaded() { throw new AssertionError("No driver load"); }
            public Connection open(ConnConfig config)throws SQLException {
                opens.incrementAndGet();beforeOpen.run();fail("open");var owner=new Owner();owners.add(owner);return owner.connection;
            }
            public String test(ConnConfig config) { throw new AssertionError("No real connection probe"); }
        };
        return (DatabaseProvider)Proxy.newProxyInstance(DatabaseProvider.class.getClassLoader(),new Class<?>[]{DatabaseProvider.class},(p,m,a)->switch(m.getName()) {
            case "type"->type;
            case "connectionFactory"->factory;
            case "metadataReader"->metadata!=null?metadata:type==DbType.ORACLE?new OracleMetadataReader((Connection)a[0]):new PgMetadataReader((Connection)a[0]);
            case "toString"->"SyntheticCatalogProvider";
            default->throw new AssertionError("Unexpected provider API "+m.getName());
        });
    }
    private void fail(String phase)throws SQLException {
        if(failure.equals(phase+"-runtime"))throw new IllegalStateException("SYNTHETIC_PRIVATE_JDBC_"+phase);
        if(failure.equals(phase))throw new SQLException("SYNTHETIC_PRIVATE_JDBC_"+phase);
    }
    public final class Owner {
        public final AtomicInteger closes=new AtomicInteger(),statementCloses=new AtomicInteger(),resultCloses=new AtomicInteger();
        public final Connection connection;
        public volatile boolean closed;
        Owner() {
            connection=(Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(p,m,a)->switch(m.getName()) {
                case "prepareStatement"->{prepares.incrementAndGet();sql=(String)a[0];beforePrepare.run();fail("prepare");yield statement();}
                case "close"->{closes.incrementAndGet();beforeClose.run();fail("close");closed=true;yield null;}
                case "isClosed"->closed;
                case "isValid"->!closed;
                case "toString"->"SyntheticOwnedCatalogConnection";
                default->throw new AssertionError("Unexpected connection API "+m.getName());
            });
        }
        private PreparedStatement statement() {
            return (PreparedStatement)Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(p,m,a)->switch(m.getName()) {
                case "setQueryTimeout"->{timeout=(int)a[0];beforeTimeout.run();fail("timeout");yield null;}
                case "setMaxRows"->{maxRows=(int)a[0];beforeLimit.run();fail("limit");yield null;}
                case "setString"->{if(!a[0].equals(1))throw new AssertionError("One schema binding");boundSchema=(String)a[1];beforeBind.run();fail("bind");yield null;}
                case "executeQuery"->{executes.incrementAndGet();beforeExecute.run();fail("execute");yield cursor();}
                case "cancel"->{cancels.incrementAndGet();beforeCancel.run();fail("cancel");yield null;}
                case "close"->{statementCloses.incrementAndGet();beforeStatementClose.run();fail("statement-close");yield null;}
                case "toString"->"SyntheticCatalogStatement";
                default->throw new AssertionError("Unexpected statement API "+m.getName());
            });
        }
        private ResultSet cursor() {
            var index=new AtomicInteger(-1);
            return (ResultSet)Proxy.newProxyInstance(ResultSet.class.getClassLoader(),new Class<?>[]{ResultSet.class},(p,m,a)->switch(m.getName()) {
                case "next"->{nextCalls.incrementAndGet();beforeNext.run();int i=index.incrementAndGet();if(i==failAt)throw new SQLException("SYNTHETIC_PRIVATE_READ");yield i<rows;}
                case "getString"->{getters.incrementAndGet();beforeGet.run();yield a[0].equals(1)?name.apply(index.get()):kind;}
                case "close"->{resultCloses.incrementAndGet();beforeResultClose.run();fail("result-close");yield null;}
                case "toString"->"SyntheticCatalogCursor";
                default->throw new AssertionError("Unexpected cursor API "+m.getName());
            });
        }
    }
}
