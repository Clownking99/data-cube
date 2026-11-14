package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.catalog.AgentCatalogService.Limits;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.HostTools;
import com.datacube.agent.runtime.PreviewToolProbe;
import com.datacube.agent.runtime.RuntimeData.*;
import com.datacube.agent.runtime.RuntimeFailure;
import com.datacube.service.PreviewJdbcFixture;
import com.datacube.service.StructureJdbcRows;
import com.datacube.spi.model.DbType;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.PreviewTestFixtures.field;
import static org.junit.jupiter.api.Assertions.*;

/** A3.2 P1: closed draft validation, verdict semantics and publication-owned proposal slot. Synthetic JDBC only. */
class AgentPreviewProposalTest {
    static final Budget BUDGET=new Budget(200,1048576,16384,1048576,4194304,32,8,30000,32768);
    static final AgentProfile PROFILE=new AgentProfile("proposal-host",Set.of(SyntheticTool.values()),true,true,BUDGET);
    private record Bundle(CatalogGrant grant,CatalogScope scope,String objectId,List<String> columns,StrictJson.Value row) {}
    private Bundle apply(AgentCatalogService service) {return apply(service,LIMITS);}
    private Bundle apply(AgentCatalogService service,Limits limits) {
        var grant=service.authorize("catalog","s",new Permissions(true,true),limits);
        var id=grant.listObjects().getFirst().id();var description=grant.describe(List.of(id));
        var row=description.rows().getFirst();var columns=field(row,"columns");
        var ids=new ArrayList<String>();for(int i=0;i<columns.size();i++)ids.add(field(columns.at(i),"column_id").string());
        var scope=grant.applyObjects(List.of(id),"synthetic host","v1",PROFILE);
        return new Bundle(grant,scope,id,List.copyOf(ids),row);
    }
    private static StrictJson.Value draft(String objectId,List<String> projection,List<StrictJson.Value> conditions,List<StrictJson.Value> order,int maxRows) {
        var pairs=new ArrayList<Object>(List.of("object_id",objectId,"projection",StrictJson.array(projection.stream().map(StrictJson::text).toList())));
        if(conditions!=null)pairs.addAll(List.of("conditions",StrictJson.array(conditions)));
        if(order!=null)pairs.addAll(List.of("order",StrictJson.array(order)));
        pairs.addAll(List.of("max_rows",maxRows));return AgentStructureSnapshot.json(pairs.toArray());
    }
    private static StrictJson.Value condition(String columnId,String operator,Object value) {
        return value==null?AgentStructureSnapshot.json("column_id",columnId,"operator",operator):AgentStructureSnapshot.json("column_id",columnId,"operator",operator,"value",value);
    }
    private static StrictJson.Value sort(String columnId,String direction){return AgentStructureSnapshot.json("column_id",columnId,"direction",direction);}
    private static boolean bool(StrictJson.Value value){return Boolean.TRUE.equals(value.toJava());}
    private static String text(StrictJson.Value value){return new String(value.utf8(1048576),StandardCharsets.UTF_8);}

    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void acceptedProposalPublishesOnlyAfterAcceptAndNeverReadsBusinessOrInstallsPlans(DbType db)throws Exception {
        var f=new PreviewJdbcFixture(db);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant());
            var contexts=b.scope().contexts();int opens=f.catalog.opens.get();
            probe.afterExecute=()->assertTrue(b.scope().previewProposal().isEmpty(),"staged only; nothing published mid-call");
            var output=probe.propose(draft(b.objectId(),b.columns(),List.of(condition(b.columns().getFirst(),"EQ","1.250"),condition(b.columns().get(1),"IS_NULL",null)),List.of(sort(b.columns().getFirst(),"DESC")),3));
            assertEquals(FactStatus.SUCCESS,output.status());assertEquals(Sensitivity.METADATA,output.source().sensitivity());assertEquals(Completeness.COMPLETE,output.source().completeness());
            assertEquals(b.scope().binding().scope(),output.source().scope());assertEquals(b.scope().binding().revision(),output.source().revision());
            assertTrue(output.rows().isEmpty());assertTrue(output.resultHandles().isEmpty());
            var payload=output.payload();assertTrue(bool(field(payload,"accepted")));assertEquals("PENDING_USER_REVIEW",field(payload,"status").string());
            assertFalse(bool(field(payload,"bindings_sent")));assertEquals(b.objectId(),field(payload,"object_id").string());assertEquals("object0",field(payload,"object_name").string());
            assertEquals(3,field(payload,"max_rows").integer().intValueExact());
            assertEquals("amount",field(payload,"projection").at(0).string());assertEquals("note",field(payload,"projection").at(1).string());
            var proposal=b.scope().previewProposal().orElseThrow();
            assertEquals(field(payload,"proposal_id").string(),proposal.proposalId());assertTrue(proposal.proposalId().matches("[0-9a-f-]{36}"));
            assertEquals("s",proposal.schema());assertEquals("object0",proposal.objectName());
            assertEquals(field(b.row(),"observation_id").string(),proposal.observationId());assertEquals(Instant.parse(field(b.row(),"observed_at").string()),proposal.observedAt());
            assertEquals(b.scope().binding(),proposal.binding());assertEquals(3,proposal.maxRows());
            assertEquals(List.of("amount","note"),proposal.projection());
            assertEquals(new CatalogPreview.Proposal.Condition("amount",PreviewPlans.Operator.EQ,"1.25"),proposal.conditions().getFirst());
            assertEquals(new CatalogPreview.Proposal.Condition("note",PreviewPlans.Operator.IS_NULL,null),proposal.conditions().get(1));
            assertEquals(List.of(new CatalogPreview.Proposal.Sort("amount",PreviewPlans.Direction.DESC)),proposal.order());
            var echo=field(payload,"conditions");assertEquals(2,echo.size());
            assertEquals(Set.of("column_name","operator"),echo.at(0).fieldNames());assertEquals("amount",field(echo.at(0),"column_name").string());assertEquals("EQ",field(echo.at(0),"operator").string());
            assertEquals("IS_NULL",field(echo.at(1),"operator").string());assertFalse(echo.at(1).field("value").isPresent());
            assertEquals("DESC",field(field(payload,"order").at(0),"direction").string());
            String wire=text(payload)+text(HostTools.outputEnvelope(output));
            assertFalse(wire.contains("\"1.250\""));assertFalse(wire.contains("\"1.25\""));assertFalse(wire.contains("SELECT "));
            assertFalse(proposal.toString().contains("1.25"));assertFalse(proposal.conditions().getFirst().toString().contains("1.25"));
            assertSame(contexts,b.scope().contexts(),"proposal never enters the sealed model context");
            assertEquals(opens,f.catalog.opens.get());assertEquals(0,f.business.get());assertEquals(0,f.preflights.get());assertTrue(f.sql.isEmpty());
            failure(Code.AUTHORIZATION,b.grant()::reviewPreviewPlans);
            assertEquals(List.of("search_catalog","describe_objects","get_metric_definition","propose_preview"),b.scope().definitions().stream().map(ToolDefinition::name).toList());
            var without=new AgentProfile("no-propose",Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS),true,true,BUDGET);
            assertFalse(b.scope().tools().definitions(without,b.scope().binding()).stream().anyMatch(d->d.name().equals("propose_preview")));
            settled(service);
        }
    }

    @ParameterizedTest @MethodSource("rejections")
    void semanticRejectionsAreSuccessVerdictsThatPublishNothingAndDoNotPoisonTheRun(DbType db,String mode)throws Exception {
        var f=new PreviewJdbcFixture(db);
        if(mode.equals("view")){f.catalog.kind="VIEW";var base=f.catalog.structure;f.catalog.structure=object->{var rows=new ArrayList<>(base.apply(object));for(var row:rows)row.put("object_kind","VIEW");return rows;};}
        if(mode.startsWith("unsupported")){var base=f.catalog.structure;f.catalog.structure=object->{var rows=new ArrayList<>(base.apply(object));var bad=StructureJdbcRows.column(object,"payload",2);bad.put("type_name",db==DbType.ORACLE?"BLOB":"bytea");if(db==DbType.ORACLE)bad.remove("type_schema");rows.add(bad);return rows;};}
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant());int opens=f.catalog.opens.get();
            var amount=b.columns().getFirst();var note=b.columns().getLast();var bad=mode.startsWith("unsupported")?b.columns().get(1):UUID.randomUUID().toString();
            StrictJson.Value draft;Code reason;String pointer;
            switch(mode) {
                case "object"->{draft=draft(UUID.randomUUID().toString(),b.columns(),null,null,3);reason=Code.AUTHORIZATION;pointer="object_id";}
                case "view"->{draft=draft(b.objectId(),b.columns(),null,null,3);reason=Code.UNSUPPORTED_PREVIEW;pointer="object_id";}
                case "projection-column"->{draft=draft(b.objectId(),List.of(UUID.randomUUID().toString()),null,null,3);reason=Code.AUTHORIZATION;pointer="projection[0]";}
                case "condition-column"->{draft=draft(b.objectId(),List.of(amount),List.of(condition(UUID.randomUUID().toString(),"EQ","1")),null,3);reason=Code.AUTHORIZATION;pointer="conditions[0].column_id";}
                case "order-column"->{draft=draft(b.objectId(),List.of(amount),null,List.of(sort(UUID.randomUUID().toString(),"ASC")),3);reason=Code.AUTHORIZATION;pointer="order[0].column_id";}
                case "value-parse"->{draft=draft(b.objectId(),List.of(amount),List.of(condition(amount,"EQ","not-a-number")),null,3);reason=Code.ARGUMENTS;pointer="conditions[0].value";}
                case "value-length"->{draft=draft(b.objectId(),List.of(note),List.of(condition(note,"EQ","x".repeat(1025))),null,3);reason=Code.ARGUMENTS;pointer="conditions[0].value";}
                case "unsupported-projection"->{draft=draft(b.objectId(),List.of(amount,bad),null,null,3);reason=Code.UNSUPPORTED_PREVIEW;pointer="projection[1]";}
                case "unsupported-condition"->{draft=draft(b.objectId(),List.of(amount),List.of(condition(bad,"EQ","x")),null,3);reason=Code.UNSUPPORTED_PREVIEW;pointer="conditions[0].column_id";}
                case "unsupported-order"->{draft=draft(b.objectId(),List.of(amount),null,List.of(sort(bad,"ASC")),3);reason=Code.UNSUPPORTED_PREVIEW;pointer="order[0].column_id";}
                default->throw new AssertionError(mode);
            }
            var output=probe.propose(draft);
            assertEquals(FactStatus.SUCCESS,output.status());assertEquals(Completeness.COMPLETE,output.source().completeness());assertEquals(Sensitivity.METADATA,output.source().sensitivity());
            var payload=output.payload();assertFalse(bool(field(payload,"accepted")));assertEquals(reason.name(),field(payload,"reason").string());assertEquals(pointer,field(payload,"field").string());
            assertFalse(field(payload,"notice").string().isBlank());assertFalse(payload.field("proposal_id").isPresent());assertTrue(output.rows().isEmpty());
            assertTrue(b.scope().previewProposal().isEmpty());assertEquals(opens,f.catalog.opens.get());assertEquals(0,f.business.get());assertTrue(f.sql.isEmpty());
            var corrected=probe.propose(draft(b.objectId(),List.of(amount),null,null,1));
            assertEquals(FactStatus.SUCCESS,corrected.status());
            if(mode.equals("view")){assertFalse(bool(field(corrected.payload(),"accepted")));assertEquals("UNSUPPORTED_PREVIEW",field(corrected.payload(),"reason").string());assertTrue(b.scope().previewProposal().isEmpty());}
            else {assertTrue(bool(field(corrected.payload(),"accepted")));assertTrue(b.scope().previewProposal().isPresent());}
            settled(service);
        }
    }
    static List<Arguments> rejections() {
        var modes=List.of("object","view","projection-column","condition-column","order-column","value-parse","value-length","unsupported-projection","unsupported-condition","unsupported-order");
        var cases=new ArrayList<Arguments>();for(var db:List.of(DbType.POSTGRESQL,DbType.ORACLE))for(var mode:modes)cases.add(Arguments.of(db,mode));return cases;
    }

    @ParameterizedTest @ValueSource(strings={"extra-field","missing-object","not-object","empty-projection","dup-projection","projection-33","rows-0","rows-201","rows-string","operator-like","null-with-value","eq-without-value","value-number","value-4097","order-dup","order-direction","order-9","conditions-33"})
    void protocolViolationsFailClosedBeforeTheHandlerRuns(String mode)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant());int opens=f.catalog.opens.get();
            var amount=b.columns().getFirst();StrictJson.Value draft;
            switch(mode) {
                case "extra-field"->draft=AgentStructureSnapshot.json("object_id",b.objectId(),"projection",StrictJson.array(List.of(StrictJson.text(amount))),"max_rows",3,"sql","SELECT 1");
                case "missing-object"->draft=AgentStructureSnapshot.json("projection",StrictJson.array(List.of(StrictJson.text(amount))),"max_rows",3);
                case "not-object"->draft=StrictJson.text("draft");
                case "empty-projection"->draft=draft(b.objectId(),List.of(),null,null,3);
                case "dup-projection"->draft=draft(b.objectId(),List.of(amount,amount),null,null,3);
                case "projection-33"->{var ids=new ArrayList<String>();for(int i=0;i<33;i++)ids.add(UUID.randomUUID().toString());draft=draft(b.objectId(),ids,null,null,3);}
                case "rows-0"->draft=draft(b.objectId(),List.of(amount),null,null,0);
                case "rows-201"->draft=draft(b.objectId(),List.of(amount),null,null,201);
                case "rows-string"->draft=AgentStructureSnapshot.json("object_id",b.objectId(),"projection",StrictJson.array(List.of(StrictJson.text(amount))),"max_rows","3");
                case "operator-like"->draft=draft(b.objectId(),List.of(amount),List.of(condition(amount,"LIKE","1")),null,3);
                case "null-with-value"->draft=draft(b.objectId(),List.of(amount),List.of(condition(amount,"IS_NULL","1")),null,3);
                case "eq-without-value"->draft=draft(b.objectId(),List.of(amount),List.of(condition(amount,"EQ",null)),null,3);
                case "value-number"->draft=draft(b.objectId(),List.of(amount),List.of(condition(amount,"EQ",5)),null,3);
                case "value-4097"->draft=draft(b.objectId(),List.of(amount),List.of(condition(amount,"EQ","x".repeat(4097))),null,3);
                case "order-dup"->draft=draft(b.objectId(),List.of(amount),null,List.of(sort(amount,"ASC"),sort(amount,"DESC")),3);
                case "order-direction"->draft=draft(b.objectId(),List.of(amount),null,List.of(sort(amount,"SIDEWAYS")),3);
                case "order-9"->{var sorts=new ArrayList<StrictJson.Value>();for(int i=0;i<9;i++)sorts.add(sort(UUID.randomUUID().toString(),"ASC"));draft=draft(b.objectId(),List.of(amount),null,sorts,3);}
                case "conditions-33"->{var conditions=new ArrayList<StrictJson.Value>();for(int i=0;i<33;i++)conditions.add(condition(amount,"EQ","1"));draft=draft(b.objectId(),List.of(amount),conditions,null,3);}
                default->throw new AssertionError(mode);
            }
            assertEquals(RuntimeFailure.Code.ARGUMENTS,assertThrows(RuntimeFailure.class,()->probe.propose(draft)).code());
            assertTrue(b.scope().previewProposal().isEmpty());assertEquals(opens,f.catalog.opens.get());assertEquals(0,f.business.get());assertTrue(f.sql.isEmpty());assertTrue(b.grant().current());
            settled(service);
        }
    }

    @ParameterizedTest @ValueSource(ints={1,3,4})
    void grantRowCapIsAVerdictBoundaryWhileTheProtocolCapStaysClosed(int rows)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service,new Limits(3,1048576,1048576,30000));var probe=new PreviewToolProbe(service,b.grant());
            var output=probe.propose(draft(b.objectId(),List.of(b.columns().getFirst()),null,null,rows));
            if(rows<=3){assertTrue(bool(field(output.payload(),"accepted")));assertEquals(rows,b.scope().previewProposal().orElseThrow().maxRows());}
            else {assertEquals(FactStatus.SUCCESS,output.status());assertFalse(bool(field(output.payload(),"accepted")));assertEquals("ARGUMENTS",field(output.payload(),"reason").string());assertEquals("max_rows",field(output.payload(),"field").string());assertTrue(b.scope().previewProposal().isEmpty());}
            assertEquals(0,f.business.get());settled(service);
        }
    }

    @Test void booleanConditionsAcceptOnlyEqualityAndNullaryOperators()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);var base=f.catalog.structure;
        f.catalog.structure=object->{var rows=new ArrayList<>(base.apply(object));var flag=StructureJdbcRows.column(object,"flag",2);flag.put("type_name","boolean");rows.add(flag);return rows;};
        try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant());var flag=b.columns().get(1);
            var ok=probe.propose(draft(b.objectId(),List.of(flag),List.of(condition(flag,"EQ","true")),null,1));
            assertTrue(bool(field(ok.payload(),"accepted")));assertEquals("true",b.scope().previewProposal().orElseThrow().conditions().getFirst().valueText());
            var nullary=probe.propose(draft(b.objectId(),List.of(flag),List.of(condition(flag,"IS_NULL",null)),null,1));
            assertTrue(bool(field(nullary.payload(),"accepted")));
            for(var operator:List.of("LT","LE","GT","GE")) {
                var rejected=probe.propose(draft(b.objectId(),List.of(flag),List.of(condition(flag,operator,"true")),null,1));
                assertEquals(FactStatus.SUCCESS,rejected.status());assertFalse(bool(field(rejected.payload(),"accepted")));
                assertEquals("UNSUPPORTED_PREVIEW",field(rejected.payload(),"reason").string());assertEquals("conditions[0].operator",field(rejected.payload(),"field").string());
            }
            var ne=probe.propose(draft(b.objectId(),List.of(flag),List.of(condition(flag,"NE","false")),null,1));assertTrue(bool(field(ne.payload(),"accepted")));
            var parse=probe.propose(draft(b.objectId(),List.of(flag),List.of(condition(flag,"EQ","yes")),null,1));
            assertFalse(bool(field(parse.payload(),"accepted")));assertEquals("ARGUMENTS",field(parse.payload(),"reason").string());assertEquals("conditions[0].value",field(parse.payload(),"field").string());
            assertEquals(0,f.business.get());settled(service);
        }
    }

    @Test void singleSlotKeepsOnlyTheLatestAcceptedProposalAndRejectionsNeverClearIt()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant());
            probe.propose(draft(b.objectId(),List.of(b.columns().getFirst()),null,null,1));var first=b.scope().previewProposal().orElseThrow();
            probe.propose(draft(b.objectId(),b.columns(),null,null,2));var second=b.scope().previewProposal().orElseThrow();
            assertNotEquals(first.proposalId(),second.proposalId());assertEquals(2,second.maxRows());assertEquals(b.columns().size(),second.projection().size());
            var rejected=probe.propose(draft(UUID.randomUUID().toString(),b.columns(),null,null,3));assertFalse(bool(field(rejected.payload(),"accepted")));
            assertSame(second,b.scope().previewProposal().orElseThrow(),"a rejected draft never clears the pending proposal");
            assertFalse(b.scope().dismissPreviewProposal(first),"a stale card cannot clear its replacement");assertSame(second,b.scope().previewProposal().orElseThrow());
            assertTrue(b.scope().dismissPreviewProposal(second));assertTrue(b.scope().previewProposal().isEmpty());assertFalse(b.scope().dismissPreviewProposal(second));
            assertTrue(b.grant().current());assertEquals(0,f.business.get());settled(service);
        }
    }

    @Test void unacceptedPublicationDiscardsOnRejectAndAcceptAfterClosePublishesNothing()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant());probe.autoAccept=false;
            probe.propose(draft(b.objectId(),b.columns(),null,null,1));assertTrue(b.scope().previewProposal().isEmpty());
            probe.rejectLast();assertTrue(b.scope().previewProposal().isEmpty());
            probe.propose(draft(b.objectId(),b.columns(),null,null,2));probe.acceptLast();assertTrue(b.scope().previewProposal().isEmpty(),"accepting a tool receipt is not run settlement");
            probe.settleLastSuccessfully();assertEquals(2,b.scope().previewProposal().orElseThrow().maxRows());
            probe.propose(draft(b.objectId(),b.columns(),null,null,3));b.grant().close();
            assertThrows(RuntimeFailure.class,probe::acceptLast);assertFalse(b.scope().valid());assertTrue(b.scope().previewProposal().isEmpty());
            assertEquals(0,f.business.get());
        }
    }

    @ParameterizedTest @ValueSource(strings={"close","reauthorize","provider"})
    void invalidationDropsThePendingProposalWithoutAba(String mode)throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant());
            probe.propose(draft(b.objectId(),b.columns(),null,null,1));assertTrue(b.scope().previewProposal().isPresent());
            switch(mode) {case "close"->b.grant().close();case "reauthorize"->service.authorize("catalog","s",new Permissions(true,true),LIMITS).close();default->f.catalog.provider=f.catalog.newProvider();}
            assertFalse(b.scope().valid());assertTrue(b.scope().previewProposal().isEmpty());assertEquals(0,f.business.get());
        }
    }

    @Test void runtimeEnvelopeBudgetRejectsTheFactAndDiscardsTheStagedProposal()throws Exception {
        var f=new PreviewJdbcFixture(DbType.POSTGRESQL);try(var service=new AgentCatalogService(f.catalog.manager)) {
            var b=apply(service);var probe=new PreviewToolProbe(service,b.grant(),new Budget(200,1048576,16384,64,4194304,32,8,30000,32768));
            assertEquals(RuntimeFailure.Code.ENVELOPE_LIMIT,assertThrows(RuntimeFailure.class,()->probe.propose(draft(b.objectId(),b.columns(),null,null,1))).code());
            assertTrue(b.scope().previewProposal().isEmpty());assertTrue(b.grant().current());assertEquals(0,f.business.get());settled(service);
        }
    }
}