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
    private static final Set<String> STRUCTURE_FIELDS=Set.of("row_kind","object_token","object_kind","name","ordinal","type_name","type_schema","type_visibility","type_length","type_precision","type_scale","nullable","comment_text","constraint_token","constraint_name","key_kind","arity","validation","enforcement","deferrable","deferred","target_schema","target_name","target_column","target_visibility","target_token","length_unit","precision_radix","type_category","datetime_precision");
    private static final Set<String> NUMBER_FIELDS=Set.of("ordinal","type_length","type_precision","type_scale","arity","precision_radix","datetime_precision");
    public final DbType type;
    public final ConnectionManager manager;
    public volatile DatabaseProvider provider;
    public final List<Owner> owners=new CopyOnWriteArrayList<>();
    public final AtomicInteger opens=new AtomicInteger(),prepares=new AtomicInteger(),executes=new AtomicInteger(),
            nextCalls=new AtomicInteger(),getters=new AtomicInteger(),cancels=new AtomicInteger();
    public volatile int rows=3,maxRows,timeout,failAt=-1;
    public volatile String sql,boundSchema,kind;
    public volatile IntFunction<String> name=i->"object"+i;
    public volatile java.util.function.IntToLongFunction nativeId=i->Integer.toUnsignedLong(name.apply(i).hashCode())+1;
    public volatile java.util.function.Function<String,List<Map<String,Object>>> structure=ignored->List.of();
    public volatile java.util.function.Function<Connection,Connection> connectionAdapter=java.util.function.Function.identity();
    public volatile String boundObject;
    public final List<String> preparedSql=new CopyOnWriteArrayList<>();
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
                opens.incrementAndGet();beforeOpen.run();fail("open");var owner=new Owner();owners.add(owner);return connectionAdapter.apply(owner.connection);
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
                case "prepareStatement"->{prepares.incrementAndGet();sql=(String)a[0];preparedSql.add(sql);beforePrepare.run();fail("prepare");yield statement(sql);}
                case "close"->{closes.incrementAndGet();beforeClose.run();fail("close");closed=true;yield null;}
                case "isClosed"->closed;
                case "isValid"->!closed;
                case "toString"->"SyntheticOwnedCatalogConnection";
                default->throw new AssertionError("Unexpected connection API "+m.getName());
            });
        }
        private PreparedStatement statement(String statementSql) {
            var bindings=new String[2];
            return (PreparedStatement)Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),new Class<?>[]{PreparedStatement.class},(p,m,a)->switch(m.getName()) {
                case "setQueryTimeout"->{timeout=(int)a[0];beforeTimeout.run();fail("timeout");yield null;}
                case "setMaxRows"->{maxRows=(int)a[0];beforeLimit.run();fail("limit");yield null;}
                case "setString"->{int index=(int)a[0];if(index<1||index>2)throw new AssertionError("Exact schema/object bindings");bindings[index-1]=(String)a[1];if(index==1)boundSchema=(String)a[1];else boundObject=(String)a[1];beforeBind.run();fail("bind");yield null;}
                case "executeQuery"->{executes.incrementAndGet();beforeExecute.run();fail("execute");yield cursor(bindings[1],statementSql);}
                case "cancel"->{cancels.incrementAndGet();beforeCancel.run();fail("cancel");yield null;}
                case "close"->{statementCloses.incrementAndGet();beforeStatementClose.run();fail("statement-close");yield null;}
                case "toString"->"SyntheticCatalogStatement";
                default->throw new AssertionError("Unexpected statement API "+m.getName());
            });
        }
        private ResultSet cursor(String object,String statementSql) {
            var index=new AtomicInteger(-1);var wasNull=new AtomicBoolean();
            boolean describing=object!=null;var facts=describing?structure.apply(object):List.<Map<String,Object>>of();
            return (ResultSet)Proxy.newProxyInstance(ResultSet.class.getClassLoader(),new Class<?>[]{ResultSet.class},(p,m,a)->switch(m.getName()) {
                case "next"->{nextCalls.incrementAndGet();beforeNext.run();int i=index.incrementAndGet();if(i==failAt)throw new SQLException("SYNTHETIC_PRIVATE_READ");yield i<(describing?facts.size():rows);}
                case "getString"->{getters.incrementAndGet();beforeGet.run();fail("get");if(describing?!STRUCTURE_FIELDS.contains(a[0]):!a[0].equals(1)&&!a[0].equals(2))throw new AssertionError("Unadmitted string projection");Object value=describing?facts.get(index.get()).get((String)a[0]):a[0].equals(1)?name.apply(index.get()):kind;wasNull.set(value==null);yield value==null?null:value.toString();}
                case "getInt","getLong"->{getters.incrementAndGet();beforeGet.run();fail("get");if(describing?!NUMBER_FIELDS.contains(a[0]):!m.getName().equals("getLong")||!a[0].equals(3))throw new AssertionError("Unadmitted numeric projection");Number value;if(describing)value=(Number)facts.get(index.get()).get((String)a[0]);else value=Long.valueOf(nativeId.applyAsLong(index.get()));wasNull.set(value==null);if(m.getName().equals("getLong"))yield value==null?0L:value.longValue();yield value==null?0:value.intValue();}
                case "wasNull"->wasNull.get();
                case "close"->{resultCloses.incrementAndGet();beforeResultClose.run();fail("result-close");yield null;}
                case "toString"->"SyntheticCatalogCursor";
                default->throw new AssertionError("Unexpected cursor API "+m.getName());
            });
        }
    }
}
