package com.datacube.service;

import com.datacube.agent.catalog.*;
import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.RuntimeData.ToolOutput;
import com.datacube.spi.model.DbType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;

/** Synthetic host approvals only. No SQL/configuration/history files or real services. */
public final class PreviewTestFixtures {
    private PreviewTestFixtures(){}
    public static final CatalogSemantics.Provenance SOURCE=new CatalogSemantics.Provenance("SYNTHETIC_PREVIEW_SOURCE","p1",Instant.parse("2026-10-16T01:00:00Z"));
    public record Prepared(AgentCatalogService.CatalogGrant grant,String objectId,List<String> columns,ToolOutput description){}
    public static CatalogJdbcFixture jdbc(DbType db) {
        var f=new CatalogJdbcFixture(db);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(StructureJdbcRows.header(object));
            var number=StructureJdbcRows.column(object,"amount",1);if(db==DbType.ORACLE){number.put("type_name","NUMBER");number.remove("type_schema");}rows.add(number);
            var text=StructureJdbcRows.column(object,"note",3);text.put("type_name",db==DbType.ORACLE?"VARCHAR2":"character varying");if(db==DbType.ORACLE)text.remove("type_schema");text.remove("type_precision");text.remove("type_scale");text.remove("precision_radix");text.put("type_length",1024L);text.put("length_unit",db==DbType.ORACLE?"BYTES":"CHARACTERS");rows.add(text);return rows;};return f;
    }
    public static Prepared prepare(AgentCatalogService service) {
        return prepare(service,true);
    }
    public static Prepared prepare(AgentCatalogService service,boolean installSemantics) {
        return prepare(service,installSemantics,new AgentCatalogService.Permissions(true,true,true,true));
    }
    public static Prepared prepare(AgentCatalogService service,boolean installSemantics,AgentCatalogService.Permissions permissions) {
        var grant=service.authorize("catalog","s",permissions,new AgentCatalogService.Limits(200,1048576,1048576,30000));
        String object=field(grant.search("object",200).rows().getFirst(),"object_id").string();var description=grant.describe(List.of(object));var columns=field(description.rows().getFirst(),"columns");var ids=new ArrayList<String>();for(int i=0;i<columns.size();i++)ids.add(field(columns.at(i),"column_id").string());
        if(installSemantics)grant.installSemantics(new CatalogSemantics.Snapshot(SOURCE,List.of(object),List.of(),List.of()));return new Prepared(grant,object,List.copyOf(ids),description);
    }
    public static Plan plan(Prepared p,String id){return new Plan(id,p.objectId(),p.columns(),List.of(new Condition(p.columns().getFirst(),Operator.EQ,new DecimalValue(new BigDecimal("1.25")))),List.of(new Sort(p.columns().getFirst(),Direction.ASC)),Purpose.RAW_ROWS,List.of(),3);}
    public static Snapshot snapshot(Plan... plans){return new Snapshot(SOURCE,List.of(plans));}
    public static StrictJson.Value field(StrictJson.Value value,String name){return value.field(name).orElseThrow();}
}
