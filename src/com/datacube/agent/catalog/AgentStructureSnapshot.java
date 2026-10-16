package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson;
import com.datacube.spi.model.AgentStructureRow;
import com.datacube.spi.model.TableInfo;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import static com.datacube.agent.catalog.AgentCatalogService.Code;

/** One-object builder. Nothing retained here becomes a capability until the whole request commits. */
final class AgentStructureSnapshot {
    static final int MAX_COLUMNS=512,MAX_KEYS=128,MAX_MEMBERS=32,MAX_ROWS=8192,MAX_BYTES=256*1024;
    record Target(String id,long databaseId) { @Override public String toString(){return "VisibleTarget[host-bound]";} }
    record Description(StrictJson.Value row,int bytes,Instant observedAt) { @Override public String toString(){return "ObjectDescription[observed]";} }
    private record Column(String id,String name,int ordinal,String type,String typeSchema,String typeVisibility,
                          String category,Long length,String lengthUnit,Integer precision,Integer radix,Integer scale,Integer datetimePrecision,String nullable,String comment) {
        @Override public String toString(){return "ColumnDescription[data]";}
    }
    private record Member(String source,String targetObject,String targetColumn) { @Override public String toString(){return "KeyMember[data]";} }
    private static final class Key {
        final String name,kind,validation,enforcement,deferrable,deferred;final int arity;
        final SortedMap<Integer,Member> members=new TreeMap<>();boolean redacted;
        Key(AgentStructureRow row) {
            name=row.constraintName();kind=row.keyKind();arity=row.arity();validation=state(row.validation(),"VALIDATED","NOT_VALIDATED");
            enforcement=state(row.enforcement(),"ENABLED","DISABLED");deferrable=truth(row.deferrable());deferred=truth(row.deferred());
        }
        boolean matches(AgentStructureRow row) {
            return name.equals(row.constraintName())&&kind.equals(row.keyKind())&&arity==row.arity()
                    &&validation.equals(state(row.validation(),"VALIDATED","NOT_VALIDATED"))&&enforcement.equals(state(row.enforcement(),"ENABLED","DISABLED"))
                    &&deferrable.equals(truth(row.deferrable()))&&deferred.equals(truth(row.deferred()));
        }
        @Override public String toString(){return "DeclaredKey[data]";}
    }
    private final String id,schema,name;private final TableInfo.Kind kind;private final long databaseId;
    private final Map<String,Target> targets;private final Runnable changed;private final boolean postgres;
    private final java.util.function.Supplier<Instant> observationClock;
    private final Map<String,Column> columns=new LinkedHashMap<>();private final Set<Integer> ordinals=new HashSet<>();
    private final Map<String,Key> keys=new LinkedHashMap<>();
    private int headers,rows,bytes;
    AgentStructureSnapshot(String id,String schema,String name,TableInfo.Kind kind,long databaseId,Map<String,Target> targets,Runnable changed,boolean postgres,java.util.function.Supplier<Instant> observationClock) {
        this.id=id;this.schema=schema;this.name=name;this.kind=kind;this.databaseId=databaseId;this.targets=targets;this.changed=changed;this.postgres=postgres;
        this.observationClock=observationClock;
    }
    void accept(AgentStructureRow row) {
        if(row==null||row.kind()==null)throw reject(Code.INVALID_METADATA);
        if(++rows>MAX_ROWS)throw reject(Code.STRUCTURE_LIMIT);
        long observedId;
        try{observedId=nativeId(row.objectToken());}catch(AgentCatalogService.Failure invalid){changed();return;}
        if(!kind.name().equals(row.objectKind())||observedId!=databaseId)changed();
        // Charge every incoming fact, including repeated facts, before installing any builder entry.
        int cost=canonicalBytes(row);if(cost>MAX_BYTES-bytes)throw reject(Code.STRUCTURE_LIMIT);bytes+=cost;
        switch(row.kind()) {
            case OBJECT->{if(++headers!=1||!name.equals(row.name()))changed();}
            case COLUMN->column(row);
            case KEY_MEMBER->key(row);
        }
    }
    private void column(AgentStructureRow row) {
        identifier(row.name());if(row.ordinal()==null||row.ordinal()<1||!ordinals.add(row.ordinal())||columns.containsKey(row.name()))throw reject(Code.INVALID_METADATA);
        if(columns.size()==MAX_COLUMNS)throw reject(Code.STRUCTURE_LIMIT);
        boolean visible="VISIBLE".equals(row.typeVisibility())&&(row.typeSchema()==null||row.typeSchema().equals(schema)||postgres&&row.typeSchema().equals("pg_catalog"));
        String type=null,typeSchema=null,category="REDACTED";
        if(visible) {
            identifier(row.typeName());type=row.typeName();typeSchema=row.typeSchema();
            category=state(row.typeCategory(),"BUILTIN","USER_DEFINED","ARRAY","DOMAIN");
        }else if(!"REDACTED".equals(row.typeVisibility())&&row.typeSchema()==null)throw reject(Code.INVALID_METADATA);
        if(row.length()!=null&&row.length()<0||row.precision()!=null&&row.precision()<0
                ||row.precisionRadix()!=null&&row.precisionRadix()!=2&&row.precisionRadix()!=10||row.datetimePrecision()!=null&&(row.datetimePrecision()<0||row.datetimePrecision()>9))throw reject(Code.INVALID_METADATA);
        if(row.comment()!=null)comment(row.comment());
        if(40>MAX_BYTES-bytes)throw reject(Code.STRUCTURE_LIMIT);bytes+=40; // Generated column ID length prefix + UUID UTF-8.
        var column=new Column(UUID.randomUUID().toString(),row.name(),row.ordinal(),type,typeSchema,visible?"VISIBLE":"REDACTED",category,
                visible?row.length():null,visible?state(row.lengthUnit(),"BYTES","CHARACTERS","BITS"):"UNKNOWN",visible?row.precision():null,
                visible?row.precisionRadix():null,visible?row.scale():null,visible?row.datetimePrecision():null,truth(row.nullable()),row.comment());
        columns.put(column.name(),column);
    }
    private void key(AgentStructureRow row) {
        identifier(row.constraintName());identifier(row.constraintToken());
        if(!Set.of("PK","UK","FK").contains(row.keyKind())||row.arity()==null||row.arity()<1||row.ordinal()==null||row.ordinal()<1)throw reject(Code.INVALID_METADATA);
        if(row.arity()>MAX_MEMBERS||row.ordinal()>MAX_MEMBERS)throw reject(Code.STRUCTURE_LIMIT);
        if(row.ordinal()>row.arity())throw reject(Code.INVALID_METADATA);
        identifier(row.name());var key=keys.get(row.constraintToken());
        if(key==null){if(keys.size()==MAX_KEYS)throw reject(Code.STRUCTURE_LIMIT);key=new Key(row);keys.put(row.constraintToken(),key);}
        if(!key.matches(row)||key.members.containsKey(row.ordinal()))throw reject(Code.INVALID_METADATA);
        String targetId=null,targetColumn=null;
        if(key.kind.equals("FK")) {
            Target target=row.targetSchema()!=null&&row.targetSchema().equals(schema)?targets.get(row.targetName()):null;
            boolean visible="VISIBLE".equals(row.targetVisibility())&&target!=null&&row.targetToken()!=null
                    &&targetMatches(row.targetToken(),target.databaseId())&&row.targetColumn()!=null;
            if(visible){identifier(row.targetColumn());targetId=target.id();targetColumn=row.targetColumn();}
            else key.redacted=true;
        }
        key.members.put(row.ordinal(),new Member(row.name(),targetId,targetColumn));
    }
    Description finish() {
        if(headers!=1)changed();
        var columnRows=new ArrayList<StrictJson.Value>();
        for(Column c:columns.values().stream().sorted(Comparator.comparingInt(Column::ordinal)).toList()) {
            columnRows.add(json("column_id",c.id(),"name",c.name(),"ordinal",c.ordinal(),"type",c.type(),"type_schema",c.typeSchema(),
                    "type_visibility",c.typeVisibility(),"type_category",c.category(),"type_semantics","CATALOG_ONLY", "length",c.length(),"length_unit",c.lengthUnit(),
                    "precision",c.precision(),"precision_radix",c.radix(),"scale",c.scale(),"datetime_precision",c.datetimePrecision(),"nullable",c.nullable(),"comment",c.comment(),"comment_complete",true));
        }
        var keyRows=new ArrayList<StrictJson.Value>();
        for(Key key:keys.values()) {
            if(key.members.size()!=key.arity)throw reject(Code.INVALID_METADATA);
            var memberRows=new ArrayList<StrictJson.Value>();var unique=new HashSet<String>();var targetColumns=new HashSet<String>();String targetObject=null;
            for(int position=1;position<=key.arity;position++) {
                var member=key.members.get(position);if(member==null||!columns.containsKey(member.source())||!unique.add(member.source()))throw reject(Code.INVALID_METADATA);
                if(!key.redacted&&key.kind.equals("FK")) {
                    if(member.targetColumn()==null||!targetColumns.add(member.targetColumn()))throw reject(Code.INVALID_METADATA);
                    if(targetObject!=null&&!targetObject.equals(member.targetObject()))throw reject(Code.INVALID_METADATA);targetObject=member.targetObject();
                }
                memberRows.add(json("position",position,"column_id",columns.get(member.source()).id(),
                        "target_column",key.redacted?null:member.targetColumn()));
            }
            keyRows.add(json("name",key.name,"kind",key.kind,"status","DATABASE_DECLARED","validation",key.validation,"enforcement",key.enforcement,
                    "deferrable",key.deferrable,"initially_deferred",key.deferred,"target_visibility",key.kind.equals("FK")?key.redacted?"REDACTED":"VISIBLE":"NONE",
                    "target_object_id",key.redacted?null:targetObject,"members",StrictJson.array(memberRows)));
        }
        var observed=Objects.requireNonNull(observationClock.get());var row=json("object_id",id,"schema",schema,"name",name,"kind",kind.name(),
                "observation_id",UUID.randomUUID().toString(),"observed_at",observed.toString(),"observation_boundary","PER_OBJECT_STATEMENT",
                "structure_status","DATABASE_DECLARED","column_visibility","CURRENT_ACCOUNT_VISIBLE","columns",StrictJson.array(columnRows),"keys",StrictJson.array(keyRows));
        int encoded;
        try{encoded=row.utf8(MAX_BYTES).length;}catch(RuntimeException over){throw reject(Code.STRUCTURE_LIMIT);}
        return new Description(row,Math.max(bytes,encoded),observed);
    }
    private void changed(){changed.run();throw reject(Code.CHANGED);}
    private static int canonicalBytes(AgentStructureRow r) {
        int bytes=5;String[] values={r.objectToken(),r.objectKind(),r.name(),r.typeName(),r.typeSchema(),r.typeVisibility(),r.nullable(),r.comment(),
                r.constraintToken(),r.constraintName(),r.keyKind(),r.validation(),r.enforcement(),r.deferrable(),r.deferred(),r.targetSchema(),r.targetName(),r.targetColumn(),r.targetVisibility(),r.targetToken(),r.lengthUnit(),r.typeCategory()};
        for(int index=0;index<values.length;index++){String value=values[index];if(value!=null) {
            if(index==7)comment(value);else identifier(value);
            bytes+=4+value.getBytes(StandardCharsets.UTF_8).length;
        }}
        for(Number value:new Number[]{r.ordinal(),r.length(),r.precision(),r.scale(),r.arity(),r.precisionRadix(),r.datetimePrecision()})if(value!=null)bytes+=8;
        return bytes;
    }
    private static void comment(String value) {
        if(value.length()>4096||value.codePoints().anyMatch(c->c>=0xD800&&c<=0xDFFF))throw reject(value.length()>4096?Code.STRUCTURE_LIMIT:Code.INVALID_METADATA);
    }
    private static void identifier(String value) {AgentCatalogService.identity(value);}
    private static long nativeId(String value) {
        try {if(value==null||!value.matches("[1-9][0-9]{0,18}"))throw new NumberFormatException();return Long.parseLong(value);}
        catch(RuntimeException invalid){throw reject(Code.INVALID_METADATA);}
    }
    private static boolean targetMatches(String value,long expected) {try{return nativeId(value)==expected;}catch(AgentCatalogService.Failure invalid){return false;}}
    private static String truth(String value){return state(value,"TRUE","FALSE");}
    private static String state(String value,String...known){return value!=null&&Arrays.asList(known).contains(value)?value:"UNKNOWN";}
    static StrictJson.Value json(Object...fields) {
        var result=new LinkedHashMap<String,StrictJson.Value>();
        for(int i=0;i<fields.length;i+=2) {
            Object value=fields[i+1];StrictJson.Value node=value instanceof StrictJson.Value v?v:value==null?StrictJson.parse("null".getBytes(StandardCharsets.UTF_8),4)
                    :value instanceof Number||value instanceof Boolean?StrictJson.parse(value.toString().getBytes(StandardCharsets.UTF_8),128):StrictJson.text((String)value);
            result.put((String)fields[i],node);
        }return StrictJson.object(result);
    }
    private static AgentCatalogService.Failure reject(Code code){return AgentCatalogService.fail(code);}
}
