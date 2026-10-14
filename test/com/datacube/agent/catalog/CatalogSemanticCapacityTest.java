package com.datacube.agent.catalog;

import com.datacube.agent.catalog.AgentCatalogService.*;
import com.datacube.agent.catalog.CatalogSemantics.*;
import com.datacube.agent.protocol.ProtocolData.UserInput;
import com.datacube.service.SemanticTestFixtures.Prepared;
import com.datacube.spi.model.DbType;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static com.datacube.agent.catalog.AgentCatalogServiceTest.*;
import static com.datacube.service.SemanticTestFixtures.*;
import static com.datacube.service.StructureJdbcRows.header;
import static com.datacube.service.StructureJdbcRows.column;
import static org.junit.jupiter.api.Assertions.*;

class CatalogSemanticCapacityTest {
    static Metric m(Prepared p,String id,List<String> aliases,List<ColumnRef> refs,List<String> dependencies) {
        return new Metric(id,"Name",aliases,new Provenance("source","v1",METRIC_TIME),Status.HOST_CONFIRMED,"f","g","t","z","i","e","d","n","u",refs,dependencies);
    }
    static Relation r(Prepared p,String id,int members) {
        var pairs=new ArrayList<ColumnPair>();for(int i=0;i<members;i++)pairs.add(new ColumnPair(p.source().get(i),p.target().get(i)));
        return new Relation(id,new Provenance("source","v1",RELATION_TIME),Status.HOST_CONFIRMED,pairs,"g",Cardinality.MANY_TO_ONE,"n","d");
    }
    static java.util.stream.Stream<Arguments> limits(){return java.util.stream.Stream.of("metrics","relations","aliases","columns","dependencies","members").flatMap(kind->java.util.stream.Stream.of(Arguments.of(kind,false),Arguments.of(kind,true)));}
    @ParameterizedTest @MethodSource("limits")
    void typedIndependentCountLimitsAtAndAbove(String kind,boolean above) {
        var f=jdbc(DbType.POSTGRESQL);f.structure=object->{var rows=new ArrayList<Map<String,Object>>();rows.add(header(object));for(int i=0;i<64;i++)rows.add(column(object,"c"+i,i+1));return rows;};
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);int limit=switch(kind){case "aliases"->8;case "columns"->64;case "members"->32;default->16;};int count=limit+(above?1:0);
            org.junit.jupiter.api.function.Executable install=()->{
                var metrics=new ArrayList<Metric>();var relations=new ArrayList<Relation>();
                switch(kind) {
                    case "metrics"->{for(int i=0;i<count;i++)metrics.add(m(p,"m"+i,List.of(),p.source().subList(0,2),List.of()));}
                    case "relations"->{for(int i=0;i<count;i++)relations.add(r(p,"r"+i,1));}
                    case "aliases"->metrics.add(m(p,"m",java.util.stream.IntStream.range(0,count).mapToObj(i->"alias"+i).toList(),p.source().subList(0,2),List.of()));
                    case "columns"->{var refs=new ArrayList<>(p.source());if(above)refs.add(p.target().getFirst());metrics.add(m(p,"m",List.of(),refs,List.of()));}
                    case "dependencies"->metrics.add(m(p,"m",List.of(),p.source().subList(0,2),java.util.stream.IntStream.range(0,count).mapToObj(i->"missing-r"+i).toList()));
                    default->relations.add(r(p,"r",count));
                }
                p.grant().installSemantics(new Snapshot(new Provenance("snapshot","v1",SNAPSHOT_TIME),p.objectIds(),metrics,relations));
            };
            if(above){failure(Code.ARGUMENTS,install);p.grant().installSemantics(snapshot(p,false,null));}
            else{assertDoesNotThrow(install);assertFalse(p.grant().input(new UserInput("synthetic"),false).context().isEmpty());}
        }
    }
    @Test void twentySelectedObjectsSixteenMetricsSixteenRelationsProduceFiftyThreeContexts() {
        var f=jdbc(DbType.POSTGRESQL);f.rows=20;
        try(var service=new AgentCatalogService(f.manager)) {
            var p=prepare(service);var all=p.grant().search("object",200).rows().stream().map(row->field(row,"object_id").string()).toList();p.grant().describe(all);
            var metrics=new ArrayList<Metric>();var relations=new ArrayList<Relation>();for(int i=0;i<16;i++){metrics.add(m(p,"m"+i,List.of(),p.source(),List.of("r"+i)));relations.add(r(p,"r"+i,2));}
            p.grant().installSemantics(new Snapshot(new Provenance("snapshot","v1",SNAPSHOT_TIME),all,metrics,relations));assertEquals(53,p.grant().input(new UserInput("synthetic"),false).context().size());
        }
    }
    @ParameterizedTest @ValueSource(ints={20,21})
    void selectionCountIsBoundedBeforeInstallation(int count) {
        var ids=java.util.stream.IntStream.range(0,count).mapToObj(i->UUID.randomUUID().toString()).toList();
        if(count==20)assertEquals(20,new Snapshot(new Provenance("source","v1",SNAPSHOT_TIME),ids,List.of(),List.of()).selectedObjectIds().size());
        else failure(Code.ARGUMENTS,()->new Snapshot(new Provenance("source","v1",SNAPSHOT_TIME),ids,List.of(),List.of()));
    }
    static java.util.stream.Stream<Arguments> textLimits(){return java.util.stream.Stream.of(Arguments.of("id",128),Arguments.of("source",512),Arguments.of("description",4096)).flatMap(value->java.util.stream.Stream.of(Arguments.of(value.get()[0],value.get()[1],false),Arguments.of(value.get()[0],value.get()[1],true)));}
    @ParameterizedTest @MethodSource("textLimits")
    void unicodeTextCountsUtf16UnitsAndAllowsNewlinesOnlyInDescriptions(String kind,int limit,boolean above) {
        String value="雪".repeat(limit+(above?1:0));org.junit.jupiter.api.function.Executable create=()->{
            if(kind.equals("source"))new Provenance(value,"v1",SNAPSHOT_TIME);
            else if(kind.equals("id"))new ColumnRef(value,"id");
            else new Relation("r",new Provenance("source","v1",SNAPSHOT_TIME),Status.CANDIDATE,List.of(new ColumnPair(new ColumnRef("a","b"),new ColumnRef("c","d"))),value,Cardinality.UNKNOWN,null,null);
        };if(above)failure(Code.ARGUMENTS,create);else assertDoesNotThrow(create);
        assertDoesNotThrow(()->new Relation("r",new Provenance("source","v1",SNAPSHOT_TIME),Status.CANDIDATE,List.of(new ColumnPair(new ColumnRef("a","b"),new ColumnRef("c","d"))),"ordinary\ntext",Cardinality.UNKNOWN,null,null));
    }
    @ParameterizedTest @ValueSource(strings={"blank","control","surrogate","incomplete-confirmed"})
    void invalidOrIncompleteDeclarationsCannotBeConfirmed(String invalid) {
        if(invalid.equals("incomplete-confirmed"))failure(Code.ARGUMENTS,()->new Metric("m","Name",List.of(),new Provenance("s","v",METRIC_TIME),Status.HOST_CONFIRMED,"","g","t","z","i","e","d","n","u",List.of(),List.of()));
        else{String value=switch(invalid){case "blank"->" ";case "control"->"name\n";default->"\uD800";};failure(Code.ARGUMENTS,()->new Provenance(value,"v1",SNAPSHOT_TIME));}
    }
    @ParameterizedTest @ValueSource(strings={"unknown-cardinality","duplicate-columns","duplicate-dependencies"})
    void independentConfirmationAndDependencyGuardsRejectInvalidHostRecords(String invalid) {
        var source=new Provenance("s","v1",METRIC_TIME);var ref=new ColumnRef("object","column");
        if(invalid.equals("unknown-cardinality"))failure(Code.ARGUMENTS,()->new Relation("r",source,Status.HOST_CONFIRMED,List.of(new ColumnPair(ref,new ColumnRef("other","c"))),"grain",Cardinality.UNKNOWN,"nulls","duplicates"));
        else failure(Code.ARGUMENTS,()->new Metric("m","Name",List.of(),source,Status.HOST_CONFIRMED,"f","g","t","z","i","e","d","n","u",invalid.equals("duplicate-columns")?List.of(ref,ref):List.of(ref),invalid.equals("duplicate-dependencies")?List.of("r","r"):List.of()));
    }
    static java.util.stream.Stream<Arguments> metricTextLimits(){return java.util.stream.Stream.of("version","display","alias","formula").flatMap(kind->java.util.stream.Stream.of(Arguments.of(kind,false),Arguments.of(kind,true)));}
    @ParameterizedTest @MethodSource("metricTextLimits")
    void metricSpecificTextEntrypointsAtAndAbove(String kind,boolean above) {
        int max=kind.equals("formula")?4096:128;String text="雪".repeat(max+(above?1:0));var source=new Provenance("s","v1",METRIC_TIME);
        org.junit.jupiter.api.function.Executable create=()->new Metric("m",kind.equals("display")?text:"Name",kind.equals("alias")?List.of(text):List.of(),kind.equals("version")?new Provenance("s",text,METRIC_TIME):source,Status.HOST_CONFIRMED,kind.equals("formula")?text:"f","g","t","z","i","e","d","n","u",List.of(),List.of());
        if(above)failure(Code.ARGUMENTS,create);else assertDoesNotThrow(create);
    }
}
