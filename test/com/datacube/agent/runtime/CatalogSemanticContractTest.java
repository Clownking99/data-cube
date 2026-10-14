package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.protocol.ProtocolData.ToolCall;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSemanticContractTest {
    private HostTools tools(){return new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,i->output(),SyntheticTool.GET_METRIC_DEFINITION,i->output()),Set.of());}
    @ParameterizedTest @ValueSource(strings={"\"domain\":\"OTHER\"","\"domain\":\"OBJECTS\",\"object_ids\":[\"x\"]","\"object_ids\":[\"x\"]","\"domain\":\"FIELDS\"","\"domain\":\"FIELDS\",\"object_ids\":[]","\"domain\":\"FIELDS\",\"object_ids\":[\"x\",\"x\"]","\"domain\":\"FIELDS\",\"object_ids\":[7]","\"domain\":null","\"domain\":\"FIELDS\",\"object_ids\":[\"x\"],\"status\":\"HOST_CONFIRMED\""})
    void searchDomainContractRejectsUnknownOrMixedArguments(String extra) {
        var args=json("{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"query\":\"x\","+extra+"}");
        assertEquals(RuntimeFailure.Code.ARGUMENTS,assertThrows(RuntimeFailure.class,()->tools().validate(new ToolCall(0,"i","c","search_catalog",args),profile(DEFAULT),BINDING,Set.of())).code());
    }
    @ParameterizedTest @ValueSource(strings={"","\"domain\":\"OBJECTS\",","\"domain\":\"FIELDS\",\"object_ids\":[\"x\"],"})
    void defaultObjectsAndExplicitDomainsMatchPublishedSchema(String extra) {
        var args=json("{\"scope\":\"scope1\",\"revision\":\"metadata1\","+extra+"\"query\":\"x\"}");
        assertEquals(SyntheticTool.SEARCH_CATALOG,tools().validate(new ToolCall(0,"i","c","search_catalog",args),profile(DEFAULT),BINDING,Set.of()));
        var schema=tools().definitions(profile(DEFAULT),BINDING).getFirst().parameters();assertEquals(2,schema.field("oneOf").orElseThrow().size());assertTrue(schema.field("properties").orElseThrow().field("domain").isPresent());assertTrue(schema.field("properties").orElseThrow().field("object_ids").isPresent());
    }
    @ParameterizedTest @ValueSource(strings={"status","source","revision_override"})
    void modelCannotSubmitConfirmationFields(String field) {
        var args=json("{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"metric\":\"sales\",\""+field+"\":\"HOST_CONFIRMED\"}");assertEquals(RuntimeFailure.Code.ARGUMENTS,assertThrows(RuntimeFailure.class,()->tools().validate(new ToolCall(0,"i","c","get_metric_definition",args),profile(DEFAULT),BINDING,Set.of())).code());
    }
}
