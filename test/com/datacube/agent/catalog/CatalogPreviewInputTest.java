package com.datacube.agent.catalog;

import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.time.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.catalog.PreviewTypeTest.column;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.failure;
import static org.junit.jupiter.api.Assertions.*;

class CatalogPreviewInputTest {
    @Test void exactDecimalTextDateBooleanAndOracleDateUseTheCompilerScalarContract(){
        assertEquals(new DecimalValue(new BigDecimal("123456789012345678.10")),CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"numeric",38,2,null),"123456789012345678.10"));
        var text="  雪 \" quoted\nline  ";assertEquals(new TextValue(text),CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"text",null,null,null),text));
        assertEquals(new TextValue(""),CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"text",null,null,null),""));
        assertEquals(new DateValue(LocalDate.of(1500,2,28)),CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"date",null,null,0),"1500-02-28"));
        assertEquals(new BooleanValue(false),CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"boolean",null,null,null),"false"));
        assertEquals("TIMESTAMP",CatalogPreview.valueKind(DbType.ORACLE,column(DbType.ORACLE,"DATE",null,null,0)));
        assertEquals(new TimestampValue(LocalDateTime.of(2026,10,24,1,2,3)),CatalogPreview.parseValue(DbType.ORACLE,column(DbType.ORACLE,"DATE",null,null,0),"2026-10-24T01:02:03"));
    }
    @ParameterizedTest @ValueSource(strings={"1.201","NaN"," 1.20","1.20 ","1e100000000","PRIVATE_VALUE_SENTINEL"})
    void invalidNumericInputHasFixedCodeNoValueOrCause(String value){
        var failed=failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"numeric",18,2,null),value));assertNull(failed.getCause());assertEquals("ARGUMENTS",failed.getMessage());
    }
    @ParameterizedTest @ValueSource(strings={"2026-02-30","2026-10-24","2026-10-24T01:02:03.1","2026-10-24T01:02:03Z"})
    void oracleDateNeverDropsTimeFractionOrTimezone(String value){failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.ORACLE,column(DbType.ORACLE,"DATE",null,null,0),value));}
    @ParameterizedTest @ValueSource(strings={"TRUE"," true","false ","0","1","yes"})
    void booleanInputNeverUsesTruthyCoercion(String value){failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"boolean",null,null,null),value));}
    @Test void emptyOracleTextAndOversizedLocalValueAreRejectedWithoutTruncation(){
        failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.ORACLE,column(DbType.ORACLE,"VARCHAR2",null,null,null),""));
        failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.POSTGRESQL,column(DbType.POSTGRESQL,"text",null,null,null),"雪".repeat(4097)));
    }
    @Test void integerInputChecksExact64BitBoundsAndNeverCoercesWhitespaceOrUnicodeDigits(){
        var integer=AgentStructureSnapshot.json("type","bigint","type_schema","pg_catalog","type_visibility","VISIBLE","type_category","BUILTIN","length",null,"length_unit","UNKNOWN","precision",64,"precision_radix",2,"scale",0,"datetime_precision",null);
        for(String value:new String[]{"9223372036854775807","-9223372036854775808"})assertEquals(new IntegerValue(new BigInteger(value)),CatalogPreview.parseValue(DbType.POSTGRESQL,integer,value));
        for(String value:new String[]{"9223372036854775808","-9223372036854775809"," 1","1 ","1.0","１２３"})failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.POSTGRESQL,integer,value));
    }
    @Test void characterAndByteLengthLimitsAreTheSameAsCompilation(){
        var pg=AgentStructureSnapshot.json("type","character varying","type_schema","pg_catalog","type_visibility","VISIBLE","type_category","BUILTIN","length",1,"length_unit","CHARACTERS","precision",null,"precision_radix",null,"scale",null,"datetime_precision",null);
        assertEquals(new TextValue("𐐀"),CatalogPreview.parseValue(DbType.POSTGRESQL,pg,"𐐀"));failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.POSTGRESQL,pg,"雪雪"));
        var oracle=AgentStructureSnapshot.json("type","VARCHAR2","type_schema",null,"type_visibility","VISIBLE","type_category","BUILTIN","length",2,"length_unit","BYTES","precision",null,"precision_radix",null,"scale",null,"datetime_precision",null);
        failure(AgentCatalogService.Code.ARGUMENTS,()->CatalogPreview.parseValue(DbType.ORACLE,oracle,"雪"));assertEquals(new TextValue(" x"),CatalogPreview.parseValue(DbType.ORACLE,oracle," x"));
    }

}
