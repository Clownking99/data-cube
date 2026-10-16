package com.datacube.agent.catalog;

import com.datacube.agent.runtime.RuntimeData.Binding;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.service.PreviewTestFixtures.Prepared;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;
import static com.datacube.service.PreviewTestFixtures.*;

/** Independent public wire fixture: never uses HostTools.outputEnvelope or a production byte meter. */
final class PreviewJsonFixture {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final Instant TIME=Instant.parse("2026-10-16T02:00:00Z");
    static final String REF="12345678-1234-1234-1234-123456789012";
    static Map<String,Object> map(Object... fields){var result=new LinkedHashMap<String,Object>();for(int i=0;i<fields.length;i+=2)result.put((String)fields[i],fields[i+1]);return result;}
    static int bytes(Object value){return JSON.writeValueAsBytes(value).length;}
    static Map<String,Object> cell(String kind,Object value){return map("kind",kind,"value",value);}
    static List<Object> row(String text){return List.of(cell("DECIMAL","1.25"),cell("TEXT",text));}
    static Map<String,Object> envelope(Prepared p,StrictJson.Value review,Binding binding,List<? extends List<Object>> rows,boolean complete,String reason,String ref) {
        var plan=field(review,"plans").at(0);var columns=new ArrayList<Map<String,Object>>();var actualColumns=field(p.description().rows().getFirst(),"columns");
        for(int i=0;i<actualColumns.size();i++){var column=actualColumns.at(i);columns.add(map("column_id",field(column,"column_id").string(),"name",field(column,"name").string(),"type",field(column,"type").string(),"value_kind",i==0?"DECIMAL":"TEXT"));}
        var source=map("label",SOURCE.label(),"version",SOURCE.version(),"observed_at",SOURCE.observedAt().toString());
        var payload=map("query_id","p","result_ref",ref,"plan_fingerprint",field(plan,"fingerprint").string(),"purpose","RAW_ROWS","object_id",p.objectId(),
                "structure_observation_id",field(p.description().rows().getFirst(),"observation_id").string(),"semantic_snapshot_identity",field(review,"semantic_snapshot_identity").string(),
                "plan_source",source,"query_observed_at",TIME.toString(),"observation_boundary","SINGLE_QUERY_IN_READ_ONLY_TRANSACTION","columns",columns,"retained_rows",rows.size(),"total_rows",complete?rows.size():null,"complete",complete,"truncated",!complete,"truncated_reason",reason);
        return map("source",map("scope",binding.scope(),"revision",binding.revision(),"observedAt",TIME.toString(),"sensitivity","PREVIEW","completeness",complete?"COMPLETE":"TRUNCATED"),
                "fact",map("status","SUCCESS","complete",complete,"payload",payload,"rows",rows,"handles",List.of(ref)));
    }
}
