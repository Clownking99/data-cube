package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.runtime.PreviewToolProbe;
import com.datacube.service.*;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.sql.Types;
import java.time.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.service.PreviewTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PreviewScalarReadTest {
    static Stream<Arguments> scalars(){return Stream.of(
            Arguments.of(DbType.POSTGRESQL,"smallint",16,0,null,Types.SMALLINT,new IntegerValue(BigInteger.ONE),(short)-32768,"-32768"),
            Arguments.of(DbType.POSTGRESQL,"integer",32,0,null,Types.INTEGER,new IntegerValue(BigInteger.ONE),Integer.MAX_VALUE,Integer.toString(Integer.MAX_VALUE)),
            Arguments.of(DbType.POSTGRESQL,"bigint",64,0,null,Types.BIGINT,new IntegerValue(BigInteger.ONE),Long.MIN_VALUE,Long.toString(Long.MIN_VALUE)),
            Arguments.of(DbType.ORACLE,"NUMBER",38,0,null,Types.NUMERIC,new IntegerValue(BigInteger.ONE),new BigDecimal("99999999999999999999999999999999999999"),"99999999999999999999999999999999999999"),
            Arguments.of(DbType.POSTGRESQL,"date",null,null,0,Types.DATE,new DateValue(LocalDate.of(1500,2,28)),LocalDate.of(1500,2,28),"1500-02-28"),
            Arguments.of(DbType.ORACLE,"DATE",null,null,0,Types.DATE,new TimestampValue(LocalDateTime.of(1582,10,5,12,34,56)),LocalDateTime.of(1582,10,5,12,34,56),"1582-10-05T12:34:56"),
            Arguments.of(DbType.ORACLE,"TIMESTAMP(3)",null,3,3,Types.TIMESTAMP,new TimestampValue(LocalDateTime.of(2026,10,16,12,34,56,123000000)),LocalDateTime.of(2026,10,16,12,34,56,123000000),"2026-10-16T12:34:56.123"),
            Arguments.of(DbType.POSTGRESQL,"timestamp without time zone",null,null,6,Types.TIMESTAMP,new TimestampValue(LocalDateTime.of(2026,10,16,12,34,56,123456000)),LocalDateTime.of(2026,10,16,12,34,56,123456000),"2026-10-16T12:34:56.123456"),
            Arguments.of(DbType.POSTGRESQL,"boolean",null,null,null,Types.BIT,new BooleanValue(false),true,"true"));}
    @ParameterizedTest @MethodSource("scalars")
    void explicitTypedBindingsAndGettersKeepExactNumericTemporalAndBooleanSemantics(DbType db,String name,Integer precision,Integer scale,Integer time,int jdbc,Value binding,Object returned,String expected)throws Exception {
        var f=new PreviewJdbcFixture(db);f.catalog.structure=object->{var column=StructureJdbcRows.column(object,"value",1);column.put("type_name",name);if(db==DbType.ORACLE)column.remove("type_schema");column.put("type_precision",precision);column.put("type_scale",scale);column.put("datetime_precision",time);Integer radix=null;if(jdbc==Types.SMALLINT||jdbc==Types.INTEGER||jdbc==Types.BIGINT)radix=2;else if(jdbc==Types.NUMERIC)radix=10;column.put("precision_radix",radix);return List.of(StructureJdbcRows.header(object),column);};f.resultTypes=List.of(jdbc);f.rows=List.of(Collections.singletonList(returned),Collections.singletonList(null));
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            if(jdbc==Types.DATE||jdbc==Types.TIMESTAMP||jdbc==Types.BIT)assertNull(assertDoesNotThrow(()->f.catalog.structure.apply("object0")).get(1).get("precision_radix"),"Nullable fixture construction must not unbox null before JDBC");
            var p=prepare(service);var plan=new Plan("p",p.objectId(),p.columns(),List.of(new Condition(p.columns().getFirst(),Operator.EQ,binding)),List.of(),Purpose.RAW_ROWS,List.of(),3);p.grant().installPreviewPlans(snapshot(plan));var result=new PreviewToolProbe(service,p.grant()).preview("p");var value=field(result.rows().getFirst().at(0),"value");String actual=jdbc==Types.BIT?new String(value.utf8(8),java.nio.charset.StandardCharsets.UTF_8):value.string();assertEquals(expected,actual);assertTrue(field(result.rows().getLast().at(0),"value").isNull());assertEquals(1,f.bindings.getFirst().size());assertEquals(1,f.business.get());assertEquals(0,f.commits.get());
        }
    }
}
