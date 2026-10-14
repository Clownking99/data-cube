package com.datacube.provider.jdbc;

import com.datacube.spi.*;
import com.datacube.spi.model.*;
import java.sql.*;
import java.util.Objects;

public final class AgentObjectNamesReader {
    private AgentObjectNamesReader(){}
    public static void visit(Connection connection,String sql,boolean oracle,String schema,int maxRows,SqlExecutionControl control,
            Runnable check,MetadataReader.AgentObjectConsumer consumer)throws SQLException {
        Objects.requireNonNull(control);Objects.requireNonNull(check);Objects.requireNonNull(consumer);
        if(schema==null||schema.isEmpty()||maxRows<1)throw new IllegalArgumentException("Bounded schema required");
        check.run();try(var statement=connection.prepareStatement(sql)) {
            var activation=control.activate(statement,15);
            try {
                statement.setMaxRows(maxRows);statement.setString(1,schema);check.run();control.ensureNotCancelled(activation);
                try(var rows=statement.executeQuery()) {
                    for(int count=0;count<maxRows;count++) {
                        check.run();control.ensureNotCancelled(activation);if(!rows.next())break;
                        check.run();control.ensureNotCancelled(activation);
                        String kind=rows.getString(2);
                        if(!"VIEW".equals(kind)&&!(oracle?"TABLE":"BASE TABLE").equals(kind))throw new SQLException("Invalid object kind");
                        String name=rows.getString(1);long id=rows.getLong(3);if(rows.wasNull())id=0;
                        check.run();control.ensureNotCancelled(activation);consumer.accept(new AgentObjectRow(schema,name,"VIEW".equals(kind)?TableInfo.Kind.VIEW:TableInfo.Kind.TABLE,id));
                    }
                }
            }finally{control.release(activation);}
        }
    }
}
