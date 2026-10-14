package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import com.datacube.service.SemanticTestFixtures.Prepared;
import com.datacube.spi.model.DbType;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.SemanticTestFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSemanticExactBytesTest {
    static Metric sizedMetric(Prepared p,String id,int ruleSize,String formula,List<String> dependencies) {
        String rule="r".repeat(ruleSize);return new Metric(id,"Name",List.of(),new Provenance("source","v1",METRIC_TIME),Status.HOST_CONFIRMED,
                formula,rule,rule,rule,rule,rule,rule,rule,rule,p.source(),dependencies);
    }
    @ParameterizedTest @ValueSource(ints={16384,16385})
    void completeSemanticRecordUtf8AtAndOneByteAbove(int size) {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)){var p=prepare(service);String prefix="雪\\\n\"";var empty=sizedMetric(p,"m",1600,prefix,List.of());int padding=size-SemanticJsonFixture.bytes(SemanticJsonFixture.metric(p,empty));assertTrue(padding>=0&&prefix.length()+padding<=4096,"Independent fixture padding must fit the formula: "+padding);
            var metric=sizedMetric(p,"m",1600,prefix+"x".repeat(padding),List.of());assertEquals(size,SemanticJsonFixture.bytes(SemanticJsonFixture.metric(p,metric)));
            var snapshot=new Snapshot(new Provenance("snapshot","v1",SNAPSHOT_TIME),p.objectIds(),List.of(metric),List.of());
            if(size==16384){p.grant().installSemantics(snapshot);assertEquals(com.datacube.agent.runtime.RuntimeData.FactStatus.SUCCESS,p.grant().metric("m").status());}
            else{failure(Code.SEMANTIC_LIMIT,()->p.grant().installSemantics(snapshot));p.grant().installSemantics(snapshot(p,false,null));}
        }
    }
    static Snapshot sizedSnapshot(Prepared p,List<String> formulas) {
        var metrics=new ArrayList<Metric>();var relations=new ArrayList<Relation>();
        for(int i=0;i<16;i++) {
            metrics.add(sizedMetric(p,"m"+i,1000,formulas.get(i),List.of("r"+i)));var base=relation(p,Status.HOST_CONFIRMED);String rule="r".repeat(1000);
            relations.add(new Relation("r"+i,base.provenance(),base.status(),base.members(),rule,base.cardinality(),rule,rule));
        }return new Snapshot(new Provenance("snapshot","v1",SNAPSHOT_TIME),p.objectIds(),metrics,relations);
    }
    @ParameterizedTest @ValueSource(ints={262144,262145})
    void completeSnapshotEnvelopeAtAndOneByteAbove(int size) {
        var f=jdbc(DbType.POSTGRESQL);
        try(var service=new AgentCatalogService(f.manager)){var p=prepare(service);var formulas=new ArrayList<>(Collections.nCopies(16,"x"));int empty=SemanticJsonFixture.bytes(SemanticJsonFixture.snapshot(p,sizedSnapshot(p,formulas)));int padding=size-empty;assertTrue(padding>=0&&padding<=16*4095);
            for(int i=0;i<16;i++)formulas.set(i,"x"+"x".repeat(padding/16+(i<padding%16?1:0)));var snapshot=sizedSnapshot(p,formulas);
            assertEquals(size,SemanticJsonFixture.bytes(SemanticJsonFixture.snapshot(p,snapshot)));for(var metric:snapshot.metrics())assertTrue(SemanticJsonFixture.bytes(SemanticJsonFixture.metric(p,metric))<=16384);
            if(size==262144){p.grant().installSemantics(snapshot);assertEquals(35,p.grant().input(new UserInput("synthetic"),false).context().size());}
            else{failure(Code.SEMANTIC_LIMIT,()->p.grant().installSemantics(snapshot));p.grant().installSemantics(snapshot(p,false,null));}
        }
    }
    @ParameterizedTest @ValueSource(ints={0,1})
    void completeContextSourceAndFactEnvelopeAtGrantBoundaryAndOneByteAbove(int extra) {
        var f=jdbc(DbType.POSTGRESQL);f.structure=object->List.of(com.datacube.service.StructureJdbcRows.header(object));Instant structureTime=Instant.parse("2026-10-14T01:00:00Z");
        try(var service=new AgentCatalogService(f.manager,System::nanoTime,()->{},()->structureTime)) {
            var p=prepare(service,new AgentCatalogService.Limits(200,1048576,16384-extra,30000));var metric=sizedMetric(p,"m",1400,"x",List.of());var base=new Snapshot(new Provenance("snapshot","v1",SNAPSHOT_TIME),p.objectIds(),List.of(metric),List.of());
            int padding=16384-SemanticJsonFixture.bytes(SemanticJsonFixture.context(p,base));assertTrue(padding>=0&&padding<=4095);var snapshot=new Snapshot(base.provenance(),p.objectIds(),List.of(sizedMetric(p,"m",1400,"x"+"x".repeat(padding),List.of())),List.of());
            assertEquals(16384,SemanticJsonFixture.bytes(SemanticJsonFixture.context(p,snapshot)));p.grant().installSemantics(snapshot);
            if(extra==0)assertEquals(4,p.grant().input(new UserInput("synthetic"),false).context().size());else failure(Code.RESULT_LIMIT,()->p.grant().input(new UserInput("synthetic"),false));
        }
    }
    @ParameterizedTest @ValueSource(ints={16384,16385})
    void completeRelationRecordAtAndOneByteAbove(int size) {
        var f=jdbc(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(com.datacube.service.StructureJdbcRows.header(object));for(int i=0;i<16;i++)rows.add(com.datacube.service.StructureJdbcRows.column(object,"c"+i,i+1));return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var members=new ArrayList<ColumnPair>();for(int i=0;i<16;i++)members.add(new ColumnPair(p.source().get(i),p.target().get(i)));
            var source=new Provenance("source","v1",RELATION_TIME);var baseline=new Relation("r",source,Status.HOST_CONFIRMED,members,"x",Cardinality.MANY_TO_ONE,"n".repeat(4096),"d".repeat(4096));
            int padding=size-SemanticJsonFixture.bytes(SemanticJsonFixture.relation(p,baseline));assertTrue(padding>=0&&padding<=4095);
            var relation=new Relation("r",source,Status.HOST_CONFIRMED,members,"x"+"x".repeat(padding),Cardinality.MANY_TO_ONE,baseline.nulls(),baseline.duplicates());assertEquals(size,SemanticJsonFixture.bytes(SemanticJsonFixture.relation(p,relation)));
            var snapshot=new Snapshot(new Provenance("snapshot","v1",SNAPSHOT_TIME),p.objectIds(),List.of(),List.of(relation));assertTrue(SemanticJsonFixture.bytes(SemanticJsonFixture.snapshot(p,snapshot))<262144);
            if(size==16384){p.grant().installSemantics(snapshot);assertEquals(4,p.grant().input(new UserInput("synthetic"),false).context().size());}else failure(Code.SEMANTIC_LIMIT,()->p.grant().installSemantics(snapshot));
        }
    }
}
