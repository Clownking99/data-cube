package com.datacube.agent.catalog;

import com.datacube.agent.catalog.CatalogSemantics.Provenance;
import java.util.*;
import static com.datacube.agent.catalog.PreviewJsonFixture.*;

/** Independent closed-plan public JSON; placeholder UUID/hash strings have exact fixed wire lengths. */
final class PreviewPlanJsonFixture {
    static Map<String,Object> source(Provenance p){return map("label",p.label(),"version",p.version(),"observed_at",p.observedAt().toString());}
    static Map<String,Object> publicPlan(List<String> names,String id) {
        var columns=new ArrayList<Map<String,Object>>();for(String name:names)columns.add(map("column_id",REF,"name",name,"type","numeric","value_kind","DECIMAL"));
        return map("query_id",id,"purpose","RAW_ROWS","metric_ids",List.of(),"object_id",REF,"observation_id",REF,"projection",columns,"conditions",List.of(),"order",List.of(),"max_rows",3,"bindings_sent",false);
    }
    static Map<String,Object> record(List<String> names,String id,Provenance p) {
        String sql="SELECT "+String.join(", ",names.stream().map(name->"\""+name.replace("\"","\"\"")+"\"").toList())+" FROM \"s\".\"object0\" LIMIT 4";
        var raw=map("plan",publicPlan(names,id),"source",source(p),"schema","s","table","object0","sql",sql,"bindings",List.of(),"semantic_snapshot_identity",REF);
        return map("description",raw,"fingerprint","0".repeat(64));
    }
    static Map<String,Object> snapshot(List<String> names,List<String> ids,Provenance p) {
        var manifest=map("kind","PREVIEW_PLAN_MANIFEST","source",source(p),"semantic_snapshot_identity",REF,"plans",ids.stream().map(id->publicPlan(names,id)).toList(),"bindings_sent",false,
                "notice","Host approved finite single-table previews; parameter values are omitted; RAW_ROWS does not verify business metrics");
        return map("source",source(p),"semantic_snapshot_identity",REF,"plans",ids.stream().map(id->record(names,id,p)).toList(),"manifest",manifest);
    }
}
