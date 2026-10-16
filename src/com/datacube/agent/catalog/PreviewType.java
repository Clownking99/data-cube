package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.BoundSemantics.field;
import static com.datacube.agent.catalog.PreviewPlans.*;

/** Explicit scalar allowlist. Provider adapters must not infer types from arbitrary Object values. */
record PreviewType(Kind kind,int precision,int scale,String pgCast,boolean national,boolean oracle) {
    enum Kind { INT16, INT32, INT64, DECIMAL, TEXT, DATE, TIMESTAMP, BOOLEAN }
    static PreviewType column(DbType db,StrictJson.Value column) {
        try{return classify(db,column);}catch(RuntimeException invalid){throw unsupported();}
    }
    private static PreviewType classify(DbType db,StrictJson.Value column) {
        if(!field(column,"type_visibility").string().equals("VISIBLE")||!field(column,"type_category").string().equals("BUILTIN"))throw unsupported();
        String type=field(column,"type").string();boolean oracle=db==DbType.ORACLE;
        if(db!=DbType.ORACLE&&db!=DbType.POSTGRESQL)throw unsupported();
        if(!oracle&&!field(column,"type_schema").string().equals("pg_catalog")||oracle&&!field(column,"type_schema").isNull())throw unsupported();
        String unit=field(column,"length_unit").string();var length=field(column,"length");
        if(!Set.of("BYTES","CHARACTERS","UNKNOWN").contains(unit)||length.isNull()&&!unit.equals("UNKNOWN")||!length.isNull()&&(unit.equals("UNKNOWN")||length.integer().signum()<1))throw unsupported();
        if(!oracle) {
            return switch(type) {
                case "smallint"->integer(column,Kind.INT16,16,"int2");
                case "integer"->integer(column,Kind.INT32,32,"int4");
                case "bigint"->integer(column,Kind.INT64,64,"int8");
                case "numeric"->decimal(column,false);
                case "character varying"->new PreviewType(Kind.TEXT,0,0,"varchar",false,false);
                case "text"->new PreviewType(Kind.TEXT,0,0,"text",false,false);
                case "date"->new PreviewType(Kind.DATE,0,0,"date",false,false);
                case "timestamp without time zone"->new PreviewType(Kind.TIMESTAMP,0,timePrecision(column),"timestamp",false,false);
                case "boolean"->new PreviewType(Kind.BOOLEAN,0,0,"bool",false,false);
                default->throw unsupported();
            };
        }
        if(type.equals("NUMBER"))return decimal(column,true);
        if(Set.of("VARCHAR2","NVARCHAR2").contains(type))return new PreviewType(Kind.TEXT,0,0,null,type.startsWith("N"),true);
        if(type.equals("DATE")){if(timePrecision(column)!=0)throw unsupported();return new PreviewType(Kind.TIMESTAMP,0,0,null,false,true);}
        if(type.matches("TIMESTAMP(?:\\([0-6]\\))?")){
            int p=timePrecision(column);if(!type.equals("TIMESTAMP")&&p!=type.charAt(10)-'0')throw unsupported();return new PreviewType(Kind.TIMESTAMP,0,p,null,false,true);
        }
        throw unsupported();
    }
    private static PreviewType integer(StrictJson.Value column,Kind kind,int bits,String cast) {
        if(field(column,"precision").integer().intValueExact()!=bits||field(column,"precision_radix").integer().intValueExact()!=2||field(column,"scale").integer().signum()!=0)throw unsupported();
        return new PreviewType(kind,bits,0,cast,false,false);
    }
    private static int timePrecision(StrictJson.Value column) {
        try{int p=field(column,"datetime_precision").integer().intValueExact();if(p<0||p>6)throw unsupported();return p;}
        catch(RuntimeException invalid){throw unsupported();}
    }
    private static PreviewType decimal(StrictJson.Value column,boolean oracle) {
        try {
            int p=field(column,"precision").integer().intValueExact(),s=field(column,"scale").integer().intValueExact();
            if(p<1||p>38||s<0||s>p||field(column,"precision_radix").integer().intValueExact()!=10)throw unsupported();
            return new PreviewType(Kind.DECIMAL,p,s,oracle?null:"numeric",false,oracle);
        }catch(RuntimeException invalid){throw unsupported();}
    }
    Value normalize(Value value) {
        try {
            switch(kind) {
                case INT16,INT32,INT64->{if(!(value instanceof IntegerValue number))throw bad();int bits=kind==Kind.INT16?16:kind==Kind.INT32?32:64;if(number.value().bitLength()>bits-1)throw bad();return number;}
                case DECIMAL->{BigDecimal number=value instanceof IntegerValue integer&&scale==0?new BigDecimal(integer.value()):value instanceof DecimalValue decimal?decimal.value():null;
                    if(number==null)throw bad();number=number.setScale(scale,RoundingMode.UNNECESSARY);if(number.precision()>precision)throw bad();return new DecimalValue(number);}
                case TEXT->{if(!(value instanceof TextValue text)||oracle&&text.value().isEmpty())throw bad();return text;}
                case DATE->{if(!(value instanceof DateValue))throw bad();return value;}
                case TIMESTAMP->{int quantum=1;for(int i=scale;i<9;i++)quantum*=10;if(!(value instanceof TimestampValue stamp)||stamp.value().getNano()%quantum!=0)throw bad();return stamp;}
                case BOOLEAN->{if(!(value instanceof BooleanValue))throw bad();return value;}
            }
        }catch(ArithmeticException invalid){throw bad();}throw bad();
    }
    void bind(PreparedStatement statement,int index,Value value)throws SQLException {
        switch(kind) {
            case INT16->statement.setShort(index,((IntegerValue)value).value().shortValueExact());
            case INT32->statement.setInt(index,((IntegerValue)value).value().intValueExact());
            case INT64->statement.setLong(index,((IntegerValue)value).value().longValueExact());
            case DECIMAL->statement.setBigDecimal(index,((DecimalValue)value).value());
            case TEXT->{if(national)statement.setNString(index,((TextValue)value).value());else statement.setString(index,((TextValue)value).value());}
            case DATE->statement.setDate(index,new java.sql.Date(((DateValue)value).value().atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()),utc());
            case TIMESTAMP->statement.setTimestamp(index,Timestamp.from(((TimestampValue)value).value().toInstant(ZoneOffset.UTC)),utc());
            case BOOLEAN->statement.setBoolean(index,((BooleanValue)value).value());
        }
    }
    StrictJson.Value binding(Value value) {
        String text=switch(value){case IntegerValue number->number.value().toString();case DecimalValue number->number.value().toPlainString();case TextValue string->string.value();case DateValue date->date.value().toString();case TimestampValue stamp->stamp.value().toString();case BooleanValue bool->Boolean.toString(bool.value());};
        return json("kind",kind.name(),"precision",precision,"scale",scale,"national",national,"value",text);
    }
    static Calendar utc(){var calendar=new GregorianCalendar(TimeZone.getTimeZone("UTC"),Locale.ROOT);calendar.setGregorianChange(new java.util.Date(Long.MIN_VALUE));calendar.clear();calendar.setLenient(false);return calendar;}
    static AgentCatalogService.Failure unsupported(){return AgentCatalogService.fail(AgentCatalogService.Code.UNSUPPORTED_PREVIEW);}
    @Override public String toString(){return "PreviewType[allowlisted]";}
}
