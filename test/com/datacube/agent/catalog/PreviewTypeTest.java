package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.spi.model.DbType;
import java.lang.reflect.Proxy;
import java.math.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.failure;
import static org.junit.jupiter.api.Assertions.*;

class PreviewTypeTest {
    static StrictJson.Value column(DbType db,String type,Object precision,Object scale,Object time) {
        return json("type",type,"type_schema",db==DbType.POSTGRESQL?"pg_catalog":null,"type_visibility","VISIBLE","type_category","BUILTIN","length",null,"length_unit","UNKNOWN","precision",precision,"precision_radix",10,"scale",scale,"datetime_precision",time);
    }
    static Stream<Arguments> timePrecisions(){return Stream.of(DbType.ORACLE,DbType.POSTGRESQL).flatMap(db->Stream.of(0,3,6).map(p->Arguments.of(db,p)));}
    @ParameterizedTest @MethodSource("timePrecisions")
    void observedTimestampPrecisionAcceptsExactValueAndRejectsOneFractionalUnitAbove(DbType db,int p) {
        var type=PreviewType.column(db,column(db,db==DbType.ORACLE?"TIMESTAMP("+p+")":"timestamp without time zone",null,null,p));int quantum=1;for(int i=p;i<9;i++)quantum*=10;
        var at=new TimestampValue(LocalDateTime.of(2026,10,16,12,34,56,p==0?0:123*(p==3?1000000:1000)));assertEquals(at,type.normalize(at));
        int nanos=p==0?1000:at.value().getNano()+quantum/10;failure(AgentCatalogService.Code.ARGUMENTS,()->type.normalize(new TimestampValue(at.value().withNano(nanos))));
        failure(AgentCatalogService.Code.UNSUPPORTED_PREVIEW,()->PreviewType.column(db,column(db,db==DbType.ORACLE?"TIMESTAMP(6)":"timestamp without time zone",null,null,null)));
    }
    @ParameterizedTest @ValueSource(strings={"1500-02-28","1582-10-04","1582-10-05","1582-10-15","0001-01-01","9999-12-31"})
    void jdbcDatesUseExplicitUtcAndProlepticGregorianCalendar(String source)throws Exception {
        var date=LocalDate.parse(source);var type=PreviewType.column(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"date",null,null,0));var call=new ArrayList<Object[]>();
        var statement=(PreparedStatement)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{PreparedStatement.class},(proxy,method,args)->{assertEquals("setDate",method.getName());call.add(args);return null;});
        type.bind(statement,1,new DateValue(date));assertEquals(1,call.size());var args=call.getFirst();assertEquals(1,args[0]);var calendar=(GregorianCalendar)args[2];assertEquals(Long.MIN_VALUE,calendar.getGregorianChange().getTime());assertEquals("UTC",calendar.getTimeZone().getID());calendar.setTimeInMillis(((java.sql.Date)args[1]).getTime());
        assertEquals(date.getYear(),calendar.get(Calendar.YEAR));assertEquals(date.getMonthValue(),calendar.get(Calendar.MONTH)+1);assertEquals(date.getDayOfMonth(),calendar.get(Calendar.DAY_OF_MONTH));assertEquals(0,calendar.get(Calendar.HOUR_OF_DAY));
    }
    @Test void oracleDateKeepsTimeAndRejectsFractionsAndDateOnlyCoercion()throws Exception {
        var type=PreviewType.column(DbType.ORACLE,column(DbType.ORACLE,"DATE",null,null,0));var value=new TimestampValue(LocalDateTime.of(1500,2,28,12,34,56));var calls=new ArrayList<Object[]>();
        var statement=(PreparedStatement)Proxy.newProxyInstance(getClass().getClassLoader(),new Class<?>[]{PreparedStatement.class},(proxy,method,args)->{assertEquals("setTimestamp",method.getName());calls.add(args);return null;});type.bind(statement,1,type.normalize(value));
        assertEquals(value.value().toInstant(ZoneOffset.UTC),((Timestamp)calls.getFirst()[1]).toInstant());assertEquals(Long.MIN_VALUE,((GregorianCalendar)calls.getFirst()[2]).getGregorianChange().getTime());
        failure(AgentCatalogService.Code.ARGUMENTS,()->type.normalize(new TimestampValue(value.value().withNano(1000))));failure(AgentCatalogService.Code.ARGUMENTS,()->type.normalize(new DateValue(value.value().toLocalDate())));
    }
    @ParameterizedTest @ValueSource(strings={"character","CHAR","NCHAR","CLOB","BLOB","timestamp with time zone","NUMBER"})
    void unsupportedAndUnknownTypesNeverFallThroughToGenericObjects(String name) {
        var db=Set.of("CHAR","NCHAR","CLOB","BLOB","NUMBER").contains(name)?DbType.ORACLE:DbType.POSTGRESQL;
        failure(AgentCatalogService.Code.UNSUPPORTED_PREVIEW,()->PreviewType.column(db,column(db,name,null,null,null)));
    }
    @ParameterizedTest @ValueSource(strings={"null-schema","foreign-schema","unknown-unit","null-unit"})
    void malformedMetadataHasSafeCodesInsteadOfProtocolOrNullExceptions(String invalid) {
        var fields=new LinkedHashMap<String,StrictJson.Value>();var base=column(DbType.POSTGRESQL,"text",null,null,null);base.fieldNames().forEach(name->fields.put(name,base.field(name).orElseThrow()));
        String key=invalid.endsWith("schema")?"type_schema":"length_unit";fields.put(key,invalid.startsWith("null")?StrictJson.parse("null".getBytes(),4):StrictJson.text("SYNTHETIC_UNKNOWN"));
        failure(AgentCatalogService.Code.UNSUPPORTED_PREVIEW,()->PreviewType.column(DbType.POSTGRESQL,StrictJson.object(fields)));
    }
    @Test void decimalIntegerAndTextValuesHaveExactIndependentBoundaries() {
        assertNotNull(new IntegerValue(BigInteger.TEN.pow(38).subtract(BigInteger.ONE)));failure(AgentCatalogService.Code.ARGUMENTS,()->new IntegerValue(BigInteger.TEN.pow(38)));
        failure(AgentCatalogService.Code.ARGUMENTS,()->new IntegerValue(BigInteger.ONE.shiftLeft(1000000)));assertNotNull(new TextValue("雪".repeat(4096)));failure(AgentCatalogService.Code.ARGUMENTS,()->new TextValue("x".repeat(4097)));failure(AgentCatalogService.Code.ARGUMENTS,()->new TextValue("\uD800"));
        var type=PreviewType.column(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"numeric",38,2,null));assertEquals(new DecimalValue(new BigDecimal("1.20")),type.normalize(new DecimalValue(new BigDecimal("1.2"))));failure(AgentCatalogService.Code.ARGUMENTS,()->type.normalize(new DecimalValue(new BigDecimal("1.201"))));
        var pg=PreviewType.column(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"character varying",null,null,null));assertEquals(new TextValue("tail "),pg.normalize(new TextValue("tail ")));assertEquals("varchar",pg.pgCast());assertNotNull(pg.normalize(new TextValue("")));
        var oracle=PreviewType.column(DbType.ORACLE,column(DbType.ORACLE,"VARCHAR2",null,null,null));failure(AgentCatalogService.Code.ARGUMENTS,()->oracle.normalize(new TextValue("")));assertEquals(new TextValue("tail "),oracle.normalize(new TextValue("tail ")));
    }
}
