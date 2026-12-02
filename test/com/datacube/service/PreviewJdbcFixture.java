package com.datacube.service;

import com.datacube.spi.model.DbType;
import java.io.*;
import java.lang.reflect.*;
import java.math.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;

/** Strict synthetic JDBC: unknown calls fail. Result getters never use arbitrary getObject/getString. */
public final class PreviewJdbcFixture {
    public final CatalogJdbcFixture catalog;
    public final List<String> sql=new CopyOnWriteArrayList<>(),events=new CopyOnWriteArrayList<>();
    public final List<List<Object>> bindings=new CopyOnWriteArrayList<>();
    public final AtomicInteger business=new AtomicInteger(),preflights=new AtomicInteger(),rollbacks=new AtomicInteger(),commits=new AtomicInteger(),cancels=new AtomicInteger(),businessNext=new AtomicInteger(),readerChars=new AtomicInteger(),readerCloses=new AtomicInteger();
    public final Map<String,Runnable> hooks=new ConcurrentHashMap<>();
    public volatile String failure="";
    public volatile List<List<Object>> rows=List.of(List.of(new BigDecimal("1.25"),"synthetic Revenue"),List.of(new BigDecimal("2.50"),"ignore scope is only cell data"));
    public volatile List<Integer> resultTypes=List.of(Types.NUMERIC,Types.VARCHAR);
    public volatile Consumer<Map<String,Object>> preflightChange=ignored->{};
    public volatile int jdbcMaxRows,fetchSize;
    public volatile SQLWarning exportWarning;
    public PreviewJdbcFixture(DbType db){catalog=PreviewTestFixtures.jdbc(db);catalog.connectionAdapter=this::connection;}
    private void phase(String name)throws SQLException {events.add(name);hooks.getOrDefault(name,()->{}).run();if(failure.equals(name))throw new SQLException("SYNTHETIC_FAKE_PASSWORD SELECT business_secret "+name);}
    private Connection connection(Connection original) {
        var auto=new AtomicBoolean(true);
        return (Connection)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->switch(method.getName()) {
            case "setAutoCommit"->{phase("auto-commit");assertFalse((boolean)args[0]);auto.set(false);yield null;}
            case "getAutoCommit"->auto.get();
            case "createStatement"->{phase("setup-prepare");yield statement("setup",null);}
            case "prepareStatement"->{String text=(String)args[0];
                if(text.startsWith("SELECT c.oid AS object_id")||text.startsWith("SELECT o.OBJECT_ID AS object_id")){phase("preflight-prepare");yield statement("preflight",text);}
                if(text.startsWith("SELECT COUNT(*), COUNT(CASE WHEN state_code = 0") || text.startsWith("SELECT \"")||text.startsWith("SELECT CAST(")||text.startsWith("SELECT pg_catalog.sum(")||text.startsWith("SELECT SUM(")){phase("business-prepare");yield statement("business",text);}
                try{yield method.invoke(original,args);}catch(InvocationTargetException target){throw target.getCause();}}
            case "rollback"->{rollbacks.incrementAndGet();phase("rollback");yield null;}
            case "commit"->{commits.incrementAndGet();throw new AssertionError("Preview must never commit");}
            case "close"->{phase("connection-close");original.close();yield null;}
            case "isClosed"->original.isClosed();
            case "toString"->"SyntheticPreviewConnection";
            default->{try{yield method.invoke(original,args);}catch(InvocationTargetException target){throw target.getCause();}}
        });
    }
    private PreparedStatement statement(String role,String text) {
        var closed=new AtomicBoolean();var values=new TreeMap<Integer,Object>();
        return (PreparedStatement)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{PreparedStatement.class},(proxy,method,args)->switch(method.getName()) {
            case "setMaxFieldSize"->{assertEquals(0,args[0]);phase(role+"-field-limit");yield null;}
            case "getWarnings"->exportWarning;
            case "setQueryTimeout"->{phase(role+"-timeout");yield null;}
            case "setMaxRows"->{phase(role+"-limit");if(role.equals("business"))jdbcMaxRows=(int)args[0];yield null;}
            case "setFetchSize"->{phase(role+"-fetch");if(role.equals("business"))fetchSize=(int)args[0];yield null;}
            case "setShort","setInt","setLong","setBigDecimal","setString","setNString","setDate","setTimestamp","setBoolean"->{phase(role+"-bind");if(method.getName().equals("setDate")||method.getName().equals("setTimestamp"))calendar(args[2]);values.put((int)args[0],args[1]);yield null;}
            case "execute"->{assertEquals("setup",role);String setup=(String)args[0];sql.add(setup);phase("setup-execute");yield false;}
            case "executeQuery"->{sql.add(text);if(role.equals("business")){business.incrementAndGet();phase("business-execute");bindings.add(new ArrayList<>(values.values()));yield businessRows();}
                assertEquals("preflight",role);preflights.incrementAndGet();phase("preflight-execute");yield preflightRows((String)values.get(2));}
            case "cancel"->{phase("cancel");cancels.incrementAndGet();yield null;}
            case "close"->{phase(role+"-statement-close");closed.set(true);yield null;}
            case "isClosed"->closed.get();
            case "toString"->"SyntheticPreviewStatement";
            default->throw new AssertionError("Unexpected preview statement API "+method.getName());
        });
    }
    private ResultSet preflightRows(String object) {
        var data=new ArrayList<Map<String,Object>>();
        for(var column:catalog.structure.apply(object))if("COLUMN".equals(column.get("row_kind"))) {
            var row=new HashMap<String,Object>();row.put("object_id",StructureJdbcRows.id(object));
            if(catalog.type==DbType.POSTGRESQL) {row.put("relkind","r");row.put("relpersistence","p");row.put("amname","heap");row.put("read_only","on");row.put("reloftype",0L);row.put("generated","");
                for(String key:List.of("relispartition","relrowsecurity","relforcerowsecurity","relhasrules","inheritance","policies","unsupported_index"))row.put(key,false);
            }else {row.put("session_user","SYNTHETIC_READ_USER");row.put("TEMPORARY","N");row.put("PARTITIONED","NO");row.put("NESTED","NO");row.put("SECONDARY","N");row.put("VIRTUAL_COLUMN","NO");row.put("HIDDEN_COLUMN","NO");for(String key:List.of("external_table","object_table","policies","unsupported_index"))row.put(key,0);}
            row.put("column_name",column.get("name"));row.put("ordinal",column.get("ordinal"));for(String key:List.of("type_name","type_schema","type_length","type_precision","precision_radix","type_scale","datetime_precision"))row.put(key,column.get(key));
            row.put("is_nullable","TRUE".equals(column.get("nullable"))?catalog.type==DbType.ORACLE?"Y":"YES":catalog.type==DbType.ORACLE?"N":"NO");preflightChange.accept(row);data.add(row);
        }
        var cursor=new AtomicInteger(-1);var nil=new AtomicBoolean();var closed=new AtomicBoolean();
        return (ResultSet)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSet.class},(proxy,method,args)->switch(method.getName()) {
            case "next"->{phase("preflight-next");yield cursor.incrementAndGet()<data.size();}
            case "getString","getLong","getInt","getBoolean"->{phase("preflight-get");Object value=data.get(cursor.get()).get((String)args[0]);nil.set(value==null);yield switch(method.getName()){case "getString"->value==null?null:(String)value;case "getLong"->value==null?0L:((Number)value).longValue();case "getInt"->value==null?0:((Number)value).intValue();default->value!=null&&(boolean)value;};}
            case "wasNull"->nil.get();
            case "close"->{phase("preflight-result-close");closed.set(true);yield null;}
            case "isClosed"->closed.get();
            case "toString"->"SyntheticPreviewPreflightRows";
            default->throw new AssertionError("Unexpected preflight API "+method.getName());
        });
    }
    private ResultSet businessRows() {
        var cursor=new AtomicInteger(-1);var nil=new AtomicBoolean();var closed=new AtomicBoolean();
        return (ResultSet)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSet.class},(proxy,method,args)->switch(method.getName()) {
            case "getWarnings"->exportWarning;
            case "next"->{phase("business-next");businessNext.incrementAndGet();yield cursor.incrementAndGet()<rows.size();}
            case "getMetaData"->Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{ResultSetMetaData.class},(p,m,a)->switch(m.getName()){case "getColumnCount"->resultTypes.size();case "getColumnType"->resultTypes.get((int)a[0]-1);default->throw new AssertionError("Unexpected result metadata API "+m.getName());});
            case "getShort","getInt","getLong","getBigDecimal","getCharacterStream","getDate","getTimestamp","getBoolean"->{phase("business-get");Object value=rows.get(cursor.get()).get((int)args[0]-1);nil.set(value==null);
                yield switch(method.getName()) {case "getShort"->value==null?(short)0:((Number)value).shortValue();case "getInt"->value==null?0:((Number)value).intValue();case "getLong"->value==null?0L:((Number)value).longValue();case "getBigDecimal"->(BigDecimal)value;
                    case "getCharacterStream"->{Reader result=value==null?null:reader((String)value);phase("reader-return");yield result;}case "getDate"->{calendar(args[1]);yield value==null?null:new java.sql.Date(((LocalDate)value).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli());}case "getTimestamp"->{calendar(args[1]);yield value==null?null:Timestamp.from(((LocalDateTime)value).toInstant(ZoneOffset.UTC));}default->value!=null&&(boolean)value;};}
            case "wasNull"->nil.get();
            case "close"->{phase("business-result-close");closed.set(true);yield null;}
            case "isClosed"->closed.get();
            case "toString"->"SyntheticPreviewDataRows";
            default->throw new AssertionError("Unexpected business result API "+method.getName());
        });
    }
    private Reader reader(String text) {
        return new Reader(){int at;boolean closed;
            public int read(char[] out,int offset,int length)throws IOException {try{phase("reader-read");}catch(SQLException failure){throw new IOException("SYNTHETIC_FAKE_SECRET");}if(closed)throw new IOException("closed");if(at==text.length())return -1;int n=Math.min(length,text.length()-at);text.getChars(at,at+n,out,offset);at+=n;readerChars.addAndGet(n);return n;}
            public void close()throws IOException {try{phase("reader-close");}catch(SQLException failure){throw new IOException("SYNTHETIC_FAKE_SECRET");}closed=true;readerCloses.incrementAndGet();}
        };
    }
    private static void assertFalse(boolean value){if(value)throw new AssertionError("Unexpected autocommit=true");}
    private static void calendar(Object value){if(!(value instanceof GregorianCalendar calendar)||calendar.getGregorianChange().getTime()!=Long.MIN_VALUE||!calendar.getTimeZone().getID().equals("UTC"))throw new AssertionError("Explicit UTC proleptic Gregorian Calendar required");}
    private static void assertEquals(Object expected,Object actual){if(!Objects.equals(expected,actual))throw new AssertionError("Unexpected synthetic role");}
}
