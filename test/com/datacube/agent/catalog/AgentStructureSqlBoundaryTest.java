package com.datacube.agent.catalog;

import com.datacube.spi.model.DbType;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.agent.catalog.AgentStructureServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentStructureSqlBoundaryTest {
    @ParameterizedTest @EnumSource(value=DbType.class,names={"ORACLE","POSTGRESQL"})
    void onlyFixedCatalogProjectionsUseTrustedNamespacesAndBoundTargets(DbType type) {
        var f=fixture(type);
        try(var service=new AgentCatalogService(f.manager)) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();g.describe(List.of(id));assertEquals(2,f.preparedSql.size());
            for(String sql:f.preparedSql) {
                if(type==DbType.ORACLE) {
                    assertFalse(java.util.regex.Pattern.compile("(?<!SYS\\.)\\bALL_(?:OBJECTS|TAB_COLUMNS|COL_COMMENTS|CONSTRAINTS|CONS_COLUMNS)\\b").matcher(sql).find());
                    assertTrue(sql.contains("SYS.ALL_OBJECTS"));assertTrue(sql.contains("SUBOBJECT_NAME IS NULL"));
                }else {
                    assertFalse(java.util.regex.Pattern.compile("::(?!pg_catalog\\.)[A-Za-z_]").matcher(sql).find());
                    String withoutOperators=sql.replace("OPERATOR(pg_catalog.=)","").replace("OPERATOR(pg_catalog.<>)","");
                    assertFalse(withoutOperators.contains("="));assertFalse(withoutOperators.contains("<>"));
                    assertFalse(java.util.regex.Pattern.compile("\\bIN\\s*\\(",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(sql).find());
                    assertFalse(java.util.regex.Pattern.compile("\\bCASE\\s+(?!WHEN\\b)",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(sql).find());
                    assertTrue(sql.contains("information_schema.tables"));
                }
                for(String forbidden:List.of("set_config","pg_get_expr","pg_get_constraintdef","format_type","column_default","data_default","search_condition"))assertFalse(sql.toLowerCase(Locale.ROOT).contains(forbidden));
            }
            assertEquals("s",f.boundSchema);assertEquals("object0",f.boundObject);
        }
    }
}
