package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.datacube.agent.runtime.RuntimeData.*;
import static com.datacube.agent.runtime.RuntimeHarness.*;
import static com.datacube.agent.runtime.RuntimeFailure.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class HostToolsTest {
    private HostTools all(){var map=new EnumMap<SyntheticTool,HostTools.Tool>(SyntheticTool.class);for(var tool:SyntheticTool.values())map.put(tool,i->output());return new HostTools(map,Set.of("approved"));}
    private ToolCall call(String name,String args){return new ToolCall(0,"item","call",name,json(args));}
    @ParameterizedTest @ValueSource(strings={"{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"query\":\"x\",\"sql\":\"select\"}","{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"limit\":1}","{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"query\":7}","{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"query\":\"x\",\"limit\":1.5}","{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"query\":\"x\",\"limit\":201}"})
    void strictArguments(String args){assertEquals(ARGUMENTS,assertThrows(RuntimeFailure.class,()->all().validate(call("search_catalog",args),profile(DEFAULT),BINDING,Set.of())).code());}
    @Test void modelCannotGrantPermissionOrChangeScope(){
        var tools=all();var empty=new AgentProfile("empty",Set.of(),true,true,DEFAULT);
        assertTrue(tools.definitions(empty,BINDING).isEmpty());
        assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->tools.validate(call("search_catalog",RuntimeFixtures.args("query","x")),empty,BINDING,Set.of())).code());
        assertEquals(SOURCE,assertThrows(RuntimeFailure.class,()->tools.validate(call("search_catalog",RuntimeFixtures.args("query","x").replace("metadata1","metadata2")),profile(DEFAULT),BINDING,Set.of())).code());
    }
    @Test void previewAndJobRequireHostIssuedAuthority(){
        var tools=all();var preview=call("preview_query",RuntimeFixtures.args("query_id","approved"));var job=call("get_job_status",RuntimeFixtures.args("job_id","host_job"));
        assertEquals(SyntheticTool.PREVIEW_QUERY,tools.validate(preview,profile(DEFAULT),BINDING,Set.of()));
        assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->tools.validate(call("preview_query",RuntimeFixtures.args("query_id","unapproved")),profile(DEFAULT),BINDING,Set.of())).code());
        assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->tools.validate(job,profile(DEFAULT),BINDING,Set.of())).code());
        assertEquals(SyntheticTool.GET_JOB_STATUS,tools.validate(job,profile(DEFAULT),BINDING,Set.of("host_job")));
        for(var p:List.of(new AgentProfile("p",Set.of(SyntheticTool.values()),false,true,DEFAULT),new AgentProfile("p",Set.of(SyntheticTool.values()),true,false,DEFAULT))){
            assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->tools.validate(job,p,BINDING,Set.of("host_job"))).code());
            assertFalse(tools.definitions(p,BINDING).stream().anyMatch(d->d.name().equals("get_job_status")));
        }
    }
    @Test void describeRejectsDuplicatesAndEmptyArrays(){for(var ids:List.of("[]","[\"a\",\"a\"]","[1]"))assertEquals(ARGUMENTS,assertThrows(RuntimeFailure.class,()->all().validate(call("describe_objects","{\"scope\":\"scope1\",\"revision\":\"metadata1\",\"object_ids\":"+ids+"}"),profile(DEFAULT),BINDING,Set.of())).code());}
    @Test void invocationMustBelongAndRecheckAtActualEntry()throws Exception{
        var count=new AtomicInteger();var checks=new AtomicInteger();var tools=search(i->{count.incrementAndGet();return output();});var lease=new Object();
        var invocation=new HostTools.Invocation(UUID.randomUUID(),1,BINDING,call("search_catalog",RuntimeFixtures.args("query","x")),lease,checks::incrementAndGet,()->false);
        assertEquals(AUTHORIZATION,assertThrows(RuntimeFailure.class,()->tools.execute(SyntheticTool.SEARCH_CATALOG,invocation,new Object())).code());assertEquals(0,count.get());
        tools.execute(SyntheticTool.SEARCH_CATALOG,invocation,lease);assertEquals(1,count.get());assertEquals(1,checks.get());
    }
    @Test void serializedRowBytesIncludeUnicodeNullEscapesBracketsAndCommas(){
        var rows=List.of(json("null"),json("\"雪\\n\\\"\""));var output=new ToolOutput(source(Sensitivity.METADATA,Completeness.TRUNCATED),FactStatus.ERROR,json("{}"),rows);
        int exact=RuntimeFixtures.bytes("[null,\"雪\\n\\\"\"]").length;
        var prepared=HostTools.result(output,BINDING,profile(DEFAULT),SyntheticTool.SEARCH_CATALOG,2,exact);
        assertEquals(exact,prepared.rowBytes());assertEquals(json("false"),prepared.value().field("complete").orElseThrow());assertEquals("ERROR",prepared.value().field("status").orElseThrow().string());
        assertEquals(ROW_LIMIT,assertThrows(RuntimeFailure.class,()->HostTools.result(output,BINDING,profile(DEFAULT),SyntheticTool.SEARCH_CATALOG,2,exact-1)).code());
        assertEquals(ROW_LIMIT,assertThrows(RuntimeFailure.class,()->HostTools.result(output,BINDING,profile(DEFAULT),SyntheticTool.SEARCH_CATALOG,1,exact)).code());
    }
    @Test void envelopeBudgetAndSourceCannotBeDowngraded(){
        var b=new Budget(200,16384,16384,50,65536,8,4,5000,32768);
        assertEquals(ENVELOPE_LIMIT,assertThrows(RuntimeFailure.class,()->HostTools.result(output(),BINDING,profile(b),SyntheticTool.SEARCH_CATALOG,200,16384)).code());
        assertEquals(SOURCE,assertThrows(RuntimeFailure.class,()->HostTools.result(output(),BINDING,profile(DEFAULT),SyntheticTool.PREVIEW_QUERY,200,16384)).code());
        var publicOut=new ToolOutput(source(Sensitivity.PUBLIC,Completeness.COMPLETE),FactStatus.SUCCESS,json("{}"),List.of());
        assertEquals(SOURCE,assertThrows(RuntimeFailure.class,()->HostTools.result(publicOut,BINDING,profile(DEFAULT),SyntheticTool.GET_JOB_STATUS,200,16384)).code());
    }
    @Test void scopeIdentityInvalidatesEvenWhenLabelsAreEqual(){try(var authority=new ScopeAuthority(BINDING)){var lease=authority.lease(BINDING);assertTrue(authority.isCurrent(lease));authority.replace(BINDING);assertFalse(authority.isCurrent(lease));assertTrue(authority.isCurrent(authority.lease(BINDING)));}}
    @Test void immutableJsonAccessorsKeepExactNumbersAndRejectWrongTypes(){
        var fields=new HashMap<String,StrictJson.Value>();var values=new ArrayList<StrictJson.Value>();values.add(json("123456789012345678901234567890"));fields.put("items",StrictJson.array(values));var value=StrictJson.object(fields);fields.clear();values.clear();
        assertEquals(Set.of("items"),value.fieldNames());assertEquals(new java.math.BigInteger("123456789012345678901234567890"),value.field("items").orElseThrow().at(0).integer());
        assertTrue(value.field("absent").isEmpty());assertThrows(ProtocolException.class,value::integer);assertThrows(ProtocolException.class,()->value.at(0));assertThrows(ProtocolException.class,()->json("1.5").integer());assertThrows(ProtocolException.class,()->StrictJson.text("\uD800"));
    }
    @Test void hostConstructedTreesCannotBypassParserStructuralLimits(){
        var nested=json("null");for(int i=0;i<32;i++)nested=StrictJson.array(List.of(nested));var exact=nested;
        assertEquals(ProtocolException.Code.LIMIT,assertThrows(ProtocolException.class,()->StrictJson.array(List.of(exact))).code());
        assertEquals(262144,StrictJson.text("x".repeat(262144)).string().length());assertEquals(ProtocolException.Code.LIMIT,assertThrows(ProtocolException.class,()->StrictJson.text("x".repeat(262145))).code());
        assertEquals(Set.of("x".repeat(256)),StrictJson.object(Map.of("x".repeat(256),json("null"))).fieldNames());assertEquals(ProtocolException.Code.LIMIT,assertThrows(ProtocolException.class,()->StrictJson.object(Map.of("x".repeat(257),json("null")))).code());
    }
}
