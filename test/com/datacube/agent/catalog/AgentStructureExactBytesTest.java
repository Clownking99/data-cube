package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.spi.model.DbType;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.agent.catalog.AgentStructureServiceTest.*;
import static com.datacube.service.StructureJdbcRows.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentStructureExactBytesTest {
    static final Instant OBSERVED=Instant.parse("2026-10-14T00:00:00Z");
    static final String UUID="12345678-1234-1234-1234-123456789012";
    static final JsonMapper INDEPENDENT=JsonMapper.builder().build();
    // Independent public wire fixture. No production encoder or canonical-meter helper computes expected sizes.
    static Map<String,Object> expectedObject(String object,List<String> comments) {
        var columns=new ArrayList<Map<String,Object>>();
        for(int i=0;i<comments.size();i++) {
            var column=new LinkedHashMap<String,Object>();column.put("column_id",UUID);column.put("name","c"+(i+1));column.put("ordinal",i+1);
            column.put("type","numeric");column.put("type_schema","pg_catalog");column.put("type_visibility","VISIBLE");column.put("type_category","BUILTIN");column.put("type_semantics","CATALOG_ONLY");
            column.put("length",null);column.put("length_unit","UNKNOWN");column.put("precision",18);column.put("precision_radix",10);column.put("scale",2);column.put("datetime_precision",null);column.put("nullable","FALSE");column.put("comment",comments.get(i));column.put("comment_complete",true);columns.add(column);
        }
        var row=new LinkedHashMap<String,Object>();row.put("object_id",UUID);row.put("schema","s");row.put("name",object);row.put("kind","TABLE");row.put("observation_id",UUID);row.put("observed_at",OBSERVED.toString());
        row.put("observation_boundary","PER_OBJECT_STATEMENT");row.put("structure_status","DATABASE_DECLARED");row.put("column_visibility","CURRENT_ACCOUNT_VISIBLE");row.put("columns",columns);row.put("keys",List.of());return row;
    }
    static List<Map<String,Object>> exact(String object,int bytes) {
        var comments=new ArrayList<>(Collections.nCopies(64,""));int empty=INDEPENDENT.writeValueAsBytes(expectedObject(object,comments)).length;
        int padding=bytes-empty;assertTrue(padding>=0);int each=padding/64,last=padding%64;assertTrue(each+(last>0?1:0)<=4096);
        for(int i=0;i<64;i++)comments.set(i,"x".repeat(each+(i<last?1:0)));
        assertEquals(bytes,INDEPENDENT.writeValueAsBytes(expectedObject(object,comments)).length);
        var rows=new ArrayList<Map<String,Object>>();rows.add(header(object));for(int i=0;i<64;i++){var row=column(object,"c"+(i+1),i+1);row.put("comment_text",comments.get(i));rows.add(row);}return rows;
    }
    @ParameterizedTest @ValueSource(ints={262144,262145})
    void exactObjectUtf8BoundaryAndOneByteBeyond(int bytes) {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->exact(object,bytes);
        try(var service=new AgentCatalogService(f.manager,System::nanoTime,()->{},()->OBSERVED)) {
            var g=grant(service);var id=ids(g.search("object",200)).getFirst();
            if(bytes==262144){var result=g.describe(List.of(id));assertEquals(262144,g.retainedStructureBytes());assertEquals(64,field(result.rows().getFirst(),"columns").size());}
            else{failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(id)));assertEquals(0,g.retainedDescriptions());assertEquals(0,g.retainedStructureBytes());}
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1})
    void exactGrantBoundaryAndOneByteBeyondKeepThePriorCache(int extra) {
        var f=fixture(DbType.POSTGRESQL);f.rows=5;f.structure=object->exact(object,object.equals("object4")?48576+extra:250000);
        try(var service=new AgentCatalogService(f.manager,System::nanoTime,()->{},()->OBSERVED)) {
            var g=grant(service);var ids=ids(g.search("object",200));for(int i=0;i<4;i++)g.describe(List.of(ids.get(i)));assertEquals(1000000,g.retainedStructureBytes());
            if(extra==0){g.describe(List.of(ids.get(4)));assertEquals(1048576,g.retainedStructureBytes());assertEquals(5,g.retainedDescriptions());}
            else{failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(ids.get(4))));assertEquals(1000000,g.retainedStructureBytes());assertEquals(4,g.retainedDescriptions());}
        }
    }
    @Test void repeatedIncomingFactIsChargedBeforeDuplicateMetadataRejection() {
        var f=fixture(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(header(object));
            for(int i=1;i<=61;i++){var row=column(object,"c"+i,i);row.put("comment_text","x".repeat(4096));rows.add(row);}rows.add(new HashMap<>(rows.get(1)));return rows;};
        try(var service=new AgentCatalogService(f.manager)){var g=grant(service);var id=ids(g.search("object",200)).getFirst();f.nextCalls.set(0);failure(Code.STRUCTURE_LIMIT,()->g.describe(List.of(id)));assertEquals(63,f.nextCalls.get(),"Budget rejects the duplicate before a further next/end-of-result or duplicate-shape check");assertEquals(0,g.retainedDescriptions());}
    }
}
