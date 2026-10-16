package com.datacube.provider.jdbc;

import com.datacube.spi.MetadataReader;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.AgentStructureRow;
import com.datacube.spi.model.TableRef;
import java.sql.*;
import java.util.Objects;

/** Common owned JDBC loop; the two provider SQL constants contain the complete admitted projection. */
public final class AgentStructureReader {
    private AgentStructureReader(){}
    public static void visit(Connection connection,String sql,TableRef object,int maxRows,SqlExecutionControl control,
                             Runnable check,MetadataReader.StructureConsumer consumer)throws SQLException {
        Objects.requireNonNull(object);Objects.requireNonNull(control);Objects.requireNonNull(check);Objects.requireNonNull(consumer);
        if(object.schema()==null||object.name()==null||maxRows<1)throw new IllegalArgumentException("Exact object and bounded rows required");
        check.run();
        try(var statement=connection.prepareStatement(sql)) {
            var activation=control.activate(statement,15);
            try {
                statement.setMaxRows(maxRows);statement.setString(1,object.schema());statement.setString(2,object.name());
                check.run();control.ensureNotCancelled(activation);
                try(var rows=statement.executeQuery()) {
                    for(int count=0;count<maxRows;count++) {
                        check.run();control.ensureNotCancelled(activation);if(!rows.next())break;
                        check.run();control.ensureNotCancelled(activation);
                        var row=new AgentStructureRow(kind(rows.getString("row_kind")),rows.getString("object_token"),rows.getString("object_kind"),
                                rows.getString("name"),integer(rows,"ordinal"),rows.getString("type_name"),rows.getString("type_schema"),rows.getString("type_visibility"),
                                number(rows,"type_length"),integer(rows,"type_precision"),integer(rows,"type_scale"),rows.getString("nullable"),rows.getString("comment_text"),
                                rows.getString("constraint_token"),rows.getString("constraint_name"),rows.getString("key_kind"),integer(rows,"arity"),
                                rows.getString("validation"),rows.getString("enforcement"),rows.getString("deferrable"),rows.getString("deferred"),
                                rows.getString("target_schema"),rows.getString("target_name"),rows.getString("target_column"),rows.getString("target_visibility"),
                                rows.getString("target_token"),rows.getString("length_unit"),integer(rows,"precision_radix"),rows.getString("type_category"),integer(rows,"datetime_precision"));
                        check.run();control.ensureNotCancelled(activation);consumer.accept(row);
                    }
                }
            }finally{control.release(activation);}
        }
    }
    private static AgentStructureRow.Kind kind(String value)throws SQLException {
        try{return AgentStructureRow.Kind.valueOf(value);}catch(RuntimeException invalid){throw new SQLException("Invalid structure kind");}
    }
    private static Integer integer(ResultSet rows,String field)throws SQLException {int value=rows.getInt(field);return rows.wasNull()?null:value;}
    private static Long number(ResultSet rows,String field)throws SQLException {long value=rows.getLong(field);return rows.wasNull()?null:value;}
}
