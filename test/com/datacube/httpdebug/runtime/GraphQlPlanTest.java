package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.*;
import java.net.http.HttpHeaders;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.datacube.httpdebug.runtime.ResponsePlan.*;

class GraphQlPlanTest {
    private static Report report(String data) {
        var plan=new ResponsePlan(List.of(new Rule(Source.STATUS,"",Operator.EQ,"200")),
                List.of(new Extraction(Source.JSON,"/data/id","order")),Mode.ANY);
        return plan.evaluate(new RequestRecipe.ResponseRule("/data/id","7"),200,HttpHeaders.of(Map.of(),(k,v)->true),
                JsonMessage.parse(data),true,20,32,RequestRecipe.BodyType.GRAPHQL,null);
    }

    @Test void http200PartialGraphQlDataCannotPublishOrConfirmSuccess() {
        var ok=report("{\"data\":{\"id\":7}}");
        assertTrue(ok.canSave());
        assertEquals(RequestRecipe.Business.ACCEPTED,ok.business());
        var error=report("{\"data\":{\"id\":7},\"errors\":[{\"path\":[\"list\",0,\"qty\"],\"message\":\"private-example\"}]}");
        assertTrue(error.graphQl().partial());
        assertEquals(List.of("/data/list/0/qty"),error.graphQl().locations());
        assertEquals(Verdict.FAIL,error.overall());
        assertFalse(error.graphQl().toString().contains("private-example"));
        assertEquals(RequestRecipe.Business.UNKNOWN,error.business());
        assertFalse(error.mayExtract());
        assertNull(error.candidates().getFirst().value());
        for (var text:List.of("{}","{\"data\":null}","{\"data\":{\"id\":7},\"errors\":[]}",
                "{\"data\":{\"id\":7},\"hasNext\":true}","{\"data\":[1]}")) {
            var bad=report(text);
            assertFalse(bad.graphQl().valid());
            assertFalse(bad.mayExtract());
            assertEquals(Verdict.UNKNOWN,bad.overall());
        }
    }
}
