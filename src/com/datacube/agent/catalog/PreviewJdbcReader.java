package com.datacube.agent.catalog;

import com.datacube.agent.protocol.ProtocolException;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.HostTools;
import com.datacube.agent.runtime.RuntimeData.ToolOutput;
import com.datacube.service.ConnectionManager;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.DbType;
import java.io.*;
import java.math.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import static com.datacube.agent.catalog.AgentCatalogService.Code;
import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.BoundSemantics.field;

/** One finite single-table preview. All potentially blocking work belongs to the existing owner. */
final class PreviewJdbcReader {
    private PreviewJdbcReader(){}
    @FunctionalInterface interface Close {void run()throws Exception;}
    @FunctionalInterface interface Closed {boolean get()throws Exception;}
    interface Resource {}
    interface Owner {
        void check();SqlExecutionControl control();Resource own(Close action,Closed probe);void close(Resource resource)throws SQLException;
    }
    @FunctionalInterface interface Output {ToolOutput build(List<StrictJson.Value> rows,boolean complete,String reason);}
    private static final class CellLimit extends RuntimeException {CellLimit(){super(null,null,false,false);}}
    static ToolOutput execute(Owner owner,ConnectionManager.AgentReadTarget target,BoundPreviewPlans.Approved plan,
                              int cap,int rowBytes,int envelopeBytes,Output output,Runnable changed)throws SQLException {
        Connection connection = beginReadOnly(owner, target, false);
        preflight(owner, connection, plan.db(), plan.schema(), plan.table(), plan.nativeId(), plan.referenced().values(), changed);
        owner.check();
        var statement=connection.prepareStatement(plan.sqlFor(cap),ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY);var lease=owner.own(statement::close,statement::isClosed);owner.check();
        SqlExecutionControl.Activation activation=null;
        try {
            activation=owner.control().activate(statement,15);owner.check();statement.setMaxRows(cap+1);owner.check();statement.setFetchSize(Math.min(64,cap+1));owner.check();
            for(int i=0;i<plan.bindings().size();i++){owner.check();var binding=plan.bindings().get(i);binding.type().bind(statement,i+1,binding.value());owner.check();}
            owner.control().ensureNotCancelled(activation);owner.check();var rows=statement.executeQuery();var rowLease=owner.own(rows::close,rows::isClosed);
            try{owner.check();return read(owner,rows,plan,cap,rowBytes,envelopeBytes,output);}
            finally{owner.close(rowLease);}
        }finally{try{owner.close(lease);}finally{if(activation!=null)owner.control().release(activation);}}
    }
    static Connection beginReadOnly(Owner owner, ConnectionManager.AgentReadTarget target, boolean consistentSnapshot) throws SQLException {
        owner.check();
        Connection connection = target.openDedicated();
        owner.own(connection::close, connection::isClosed);
        owner.check();
        connection.setAutoCommit(false);
        owner.own(connection::rollback, () -> false);
        owner.check();
        if (connection.getAutoCommit()) throw denied();
        for (String sql : PreviewPreflight.setup(target.type())) {
            if (consistentSnapshot && target.type() == DbType.POSTGRESQL && sql.equals("SET TRANSACTION READ ONLY")) {
                sql = "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY";
            }
            fixed(owner, connection, sql);
        }
        return connection;
    }
    private static void fixed(Owner owner,Connection connection,String sql)throws SQLException {
        owner.check();var statement=connection.createStatement(ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY);var lease=owner.own(statement::close,statement::isClosed);owner.check();SqlExecutionControl.Activation activation=null;
        try{activation=owner.control().activate(statement,15);owner.check();owner.control().ensureNotCancelled(activation);if(statement.execute(sql))throw denied();owner.check();}
        finally{try{owner.close(lease);}finally{if(activation!=null)owner.control().release(activation);}}
    }
    static void preflight(Owner owner, Connection connection, DbType db, String schema, String table, long nativeIdExpected,
                          Collection<BoundPreviewPlans.Column> columns, Runnable changed) throws SQLException {
        owner.check();if(connection.getAutoCommit())throw denied();owner.check();
        var statement=connection.prepareStatement(PreviewPreflight.sql(db),ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY);var lease=owner.own(statement::close,statement::isClosed);owner.check();SqlExecutionControl.Activation activation=null;
        try {
            activation=owner.control().activate(statement,15);statement.setMaxRows(514);owner.check();statement.setFetchSize(64);owner.check();statement.setString(1,schema);owner.check();statement.setString(2,table);owner.check();owner.control().ensureNotCancelled(activation);
            var rows=statement.executeQuery();var rowLease=owner.own(rows::close,rows::isClosed);var observed=new HashSet<String>();var ordinals=new HashSet<Integer>();int count=0;
            try {
                owner.check();
                while(next(owner,rows)) {
                    if(++count>512)throw denied();owner.check();long nativeId=rows.getLong("object_id");owner.check();if(rows.wasNull()||nativeId!=nativeIdExpected)changed(changed);
                    if(db==DbType.POSTGRESQL) {
                        exact(owner,rows,"relkind","r");exact(owner,rows,"relpersistence","p");exact(owner,rows,"amname","heap");exact(owner,rows,"read_only","on");
                        for(String key:List.of("relispartition","relrowsecurity","relforcerowsecurity","relhasrules","inheritance","policies","unsupported_index")){owner.check();boolean unsafe=rows.getBoolean(key);owner.check();if(rows.wasNull()||unsafe)throw denied();}
                        owner.check();long typed=rows.getLong("reloftype");owner.check();if(rows.wasNull()||typed!=0)throw denied();
                        exact(owner,rows,"generated","");
                    }else {
                        String user=text(owner,rows,"session_user");if(user==null||user.equals("SYS"))throw denied();
                        exact(owner,rows,"TEMPORARY","N");exact(owner,rows,"PARTITIONED","NO");exact(owner,rows,"NESTED","NO");exact(owner,rows,"SECONDARY","N");
                        if(text(owner,rows,"IOT_TYPE")!=null||text(owner,rows,"CLUSTER_NAME")!=null)throw denied();
                        for(String key:List.of("external_table","object_table","policies","unsupported_index")){owner.check();int unsafe=rows.getInt(key);owner.check();if(rows.wasNull()||unsafe!=0)throw denied();}
                        exact(owner,rows,"VIRTUAL_COLUMN","NO");exact(owner,rows,"HIDDEN_COLUMN","NO");
                    }
                    String name=text(owner,rows,"column_name");owner.check();int ordinal=rows.getInt("ordinal");owner.check();if(rows.wasNull()||ordinal<1||!ordinals.add(ordinal)||name==null)throw denied();
                    BoundPreviewPlans.Column expected=columns.stream().filter(column->column.name().equals(name)).findFirst().orElse(null);
                    if(expected!=null){if(!observed.add(expected.id()))changed(changed);verifyColumn(owner,rows,db,expected,ordinal,changed);}
                }
                if(count==0||observed.size()!=columns.size())changed(changed);
            }finally{owner.close(rowLease);}
        }finally{try{owner.close(lease);}finally{if(activation!=null)owner.control().release(activation);}}
    }
    private static void verifyColumn(Owner owner,ResultSet rows,DbType db,BoundPreviewPlans.Column expected,int ordinal,Runnable changed)throws SQLException {
        var before=expected.observed();if(field(before,"ordinal").integer().intValueExact()!=ordinal)changed(changed);
        if(db==DbType.POSTGRESQL&&text(owner,rows,"domain_name")!=null)changed(changed);
        String type=text(owner,rows,"type_name"),schema=text(owner,rows,"type_schema"),nullable=text(owner,rows,"is_nullable");
        nullable="YES".equals(nullable)||"Y".equals(nullable)?"TRUE":"NO".equals(nullable)||"N".equals(nullable)?"FALSE":"UNKNOWN";
        var length=number(owner,rows,"type_length");String unit=length==null?"UNKNOWN":db==DbType.ORACLE?"BYTES":"CHARACTERS";
        var current=json("type",type,"type_schema",schema,"type_visibility","VISIBLE","type_category","BUILTIN","length",length,"length_unit",unit,
                "precision",number(owner,rows,"type_precision"),"precision_radix",number(owner,rows,"precision_radix"),"scale",number(owner,rows,"type_scale"),"datetime_precision",number(owner,rows,"datetime_precision"),"nullable",nullable);
        for(String key:current.fieldNames())if(!field(current,key).equals(field(before,key)))changed(changed);
        if(!PreviewType.column(db,current).equals(expected.type()))changed(changed);
    }
    private static ToolOutput read(Owner owner,ResultSet rows,BoundPreviewPlans.Approved plan,int cap,int rowBytes,int envelopeBytes,Output output)throws SQLException {
        verifyResultTypes(owner,rows,plan);
        var retained=new ArrayList<StrictJson.Value>();int bytes=2;String reason=null;boolean has=next(owner,rows);
        while(has) {
            if(retained.size()==cap){reason="ROW_LIMIT";break;}var values=new ArrayList<StrictJson.Value>();
            try{for(int i=0;i<plan.readProjection().size();i++)values.add(cell(owner,rows,i+1,plan.readProjection().get(i).type(),Math.min(16384,Math.min(rowBytes-bytes,envelopeBytes))));}
            catch(CellLimit over){reason="CELL_BYTES";break;}
            var row=plan.plan().aggregate()==null?StrictJson.array(values):BoundAggregate.finish(plan,values);int encoded;try{encoded=row.utf8(rowBytes).length;}catch(RuntimeException over){reason="ROW_BYTES";break;}
            int extra=encoded+(retained.isEmpty()?0:1);if(extra>rowBytes-bytes){reason="ROW_BYTES";break;}bytes+=extra;retained.add(row);has=next(owner,rows);
        }
        boolean complete=reason==null&&!has;ToolOutput result;
        for(;;){owner.check();result=output.build(List.copyOf(retained),complete,reason);
            try{HostTools.outputEnvelope(result).utf8(envelopeBytes);return result;}catch(RuntimeException over){if(retained.isEmpty())throw AgentCatalogService.fail(Code.RESULT_LIMIT);retained.removeLast();complete=false;reason="ENVELOPE_BYTES";}
        }
    }
    static void verifyResultTypes(Owner owner, ResultSet rows, BoundPreviewPlans.Approved plan) throws SQLException {
        owner.check();
        var metadata=rows.getMetaData();
        if (metadata.getColumnCount()!=plan.readProjection().size()) throw denied();
        for (int i=0;i<plan.readProjection().size();i++) {
            owner.check();
            if (!jdbcType(plan.readProjection().get(i).type(),metadata.getColumnType(i+1))) throw denied();
        }
        owner.check();
    }

    static byte[] exportRecord(Owner owner,ResultSet rows,BoundPreviewPlans.Approved plan,int maxBytes) throws SQLException {
        var record=new ByteArrayOutputStream();
        record.write('[');
        for (int i=0;i<plan.projection().size();i++) {
            if (i>0) record.write(',');
            int remaining=maxBytes-record.size()-2; // closing bracket and LF
            try {
                var value=cell(owner,rows,i+1,plan.projection().get(i).type(),remaining);
                record.writeBytes(value.utf8(remaining));
            } catch (ProtocolException invalid) {
                if (invalid.code()!=ProtocolException.Code.LIMIT) throw denied();
                throw new com.datacube.export.TableExportFailure(com.datacube.export.TableExportFailure.Kind.LIMIT);
            } catch (CellLimit over) {
                throw new com.datacube.export.TableExportFailure(com.datacube.export.TableExportFailure.Kind.LIMIT);
            }
        }
        record.write(']');
        record.write('\n');
        return record.toByteArray();
    }

    private static boolean jdbcType(PreviewType type,int jdbc) {
        return switch(type.kind()) {case INT16->jdbc==Types.SMALLINT;case INT32->jdbc==Types.INTEGER;case INT64->jdbc==Types.BIGINT;case DECIMAL->jdbc==Types.NUMERIC||jdbc==Types.DECIMAL;case TEXT->type.national()?jdbc==Types.NVARCHAR:jdbc==Types.VARCHAR;case DATE->jdbc==Types.DATE;case TIMESTAMP->jdbc==Types.TIMESTAMP||type.oracle()&&type.scale()==0&&jdbc==Types.DATE;case BOOLEAN->jdbc==Types.BOOLEAN||jdbc==Types.BIT;};
    }
    private static StrictJson.Value cell(Owner owner,ResultSet rows,int index,PreviewType type,int cap)throws SQLException {
        if(cap<1)throw new CellLimit();owner.check();Object value;
        switch(type.kind()) {
            case INT16->{short number=rows.getShort(index);owner.check();value=rows.wasNull()?null:Short.toString(number);}
            case INT32->{int number=rows.getInt(index);owner.check();value=rows.wasNull()?null:Integer.toString(number);}
            case INT64->{long number=rows.getLong(index);owner.check();value=rows.wasNull()?null:Long.toString(number);}
            case DECIMAL->{BigDecimal number=rows.getBigDecimal(index);owner.check();if(number==null)value=null;else{
                if(number.unscaledValue().bitLength()>127||number.precision()>38||number.scale() < -38||number.scale()>38)throw denied();
                try{number=number.setScale(type.scale(),RoundingMode.UNNECESSARY);}catch(ArithmeticException invalid){throw denied();}if(number.precision()>type.precision())throw denied();value=number.toPlainString();}}
            case TEXT->{Reader reader=rows.getCharacterStream(index);if(reader==null){owner.check();value=null;}else{var lease=owner.own(reader::close,()->false);
                try{owner.check();value=textCell(owner,reader,cap);}finally{owner.close(lease);}}}
            case DATE->{var date=rows.getDate(index,PreviewType.utc());owner.check();if(date==null)value=null;else{LocalDate local=Instant.ofEpochMilli(date.getTime()).atOffset(ZoneOffset.UTC).toLocalDate();PreviewPlans.year(local.getYear());value=local.toString();}}
            case TIMESTAMP->{var stamp=rows.getTimestamp(index,PreviewType.utc());owner.check();if(stamp==null)value=null;else{var local=stamp.toInstant().atOffset(ZoneOffset.UTC).toLocalDateTime();type.normalize(new PreviewPlans.TimestampValue(local));value=local.toString();}}
            case BOOLEAN->{boolean bool=rows.getBoolean(index);owner.check();value=rows.wasNull()?null:bool;}
            default->throw denied();
        }
        owner.check();var result=json("kind",type.kind().name(),"value",value);try{result.utf8(cap);}catch(RuntimeException over){throw new CellLimit();}return result;
    }
    private static String textCell(Owner owner,Reader reader,int cap)throws SQLException {
        var text=new StringBuilder();char[] buffer=new char[Math.min(1024,cap+1)];int bytes=0;char high=0;
        try{for(;;){owner.check();int n=reader.read(buffer);owner.check();if(n<0)break;if(n==0)continue;
            for(int i=0;i<n;i++){char c=buffer[i];if(high!=0){if(!Character.isLowSurrogate(c))throw denied();bytes+=4;high=0;}
                else if(Character.isHighSurrogate(c)){high=c;text.append(c);continue;}else if(Character.isLowSurrogate(c))throw denied();else bytes+=c<128?1:c<2048?2:3;
                if(bytes>cap)throw new CellLimit();text.append(c);}}
        }catch(IOException invalid){throw new SQLException("Preview text read failed");}if(high!=0)throw denied();return text.toString();
    }
    private static boolean next(Owner owner,ResultSet rows)throws SQLException {owner.check();boolean next=rows.next();owner.check();return next;}
    private static String text(Owner owner,ResultSet rows,String key)throws SQLException {owner.check();String value=rows.getString(key);owner.check();if(value!=null&&(value.length()>1024||value.codePoints().anyMatch(c->c>=0xD800&&c<=0xDFFF)))throw denied();return value;}
    private static Long number(Owner owner,ResultSet rows,String key)throws SQLException {owner.check();long value=rows.getLong(key);owner.check();return rows.wasNull()?null:value;}
    private static void exact(Owner owner,ResultSet rows,String key,String expected)throws SQLException {if(!expected.equals(text(owner,rows,key)))throw denied();}
    private static void changed(Runnable changed){changed.run();throw AgentCatalogService.fail(Code.CHANGED);}
    private static AgentCatalogService.Failure denied(){return AgentCatalogService.fail(Code.UNSUPPORTED_PREVIEW);}
}
