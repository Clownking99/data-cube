package com.datacube.agent.catalog;

import com.datacube.export.CompleteExport;
import com.datacube.export.TableExportFailure;
import com.datacube.service.ConnectionManager.AgentReadTarget;
import com.datacube.spi.AgentRelationBinding;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.TableRef;
import java.io.*;
import java.sql.*;

/** Reads only the captured raw plan. The catalog job owns all JDBC leases, including failed opens. */
final class ExportJdbcCursor implements CompleteExport.Cursor {
    @FunctionalInterface interface Settlement { void close() throws SQLException; }

    private final PreviewJdbcReader.Owner owner;
    private final CatalogExport.Review review;
    private final PreparedStatement statement;
    private final SqlExecutionControl.Activation activation;
    private final ResultSet rows;
    private final Settlement settlement;

    private ExportJdbcCursor(PreviewJdbcReader.Owner owner,CatalogExport.Review review,PreparedStatement statement,
                             SqlExecutionControl.Activation activation,ResultSet rows,Settlement settlement) {
        this.owner=owner;
        this.review=review;
        this.statement=statement;
        this.activation=activation;
        this.rows=rows;
        this.settlement=settlement;
    }

    static ExportJdbcCursor open(PreviewJdbcReader.Owner owner,AgentReadTarget target,AgentRelationBinding pin,
                                 CatalogExport.Review review,Runnable changed,Settlement settlement) throws IOException {
        var plan=review.plan;
        SqlExecutionControl.Activation activation=null;
        try {
            var connection=PreviewJdbcReader.beginReadOnly(owner,target,true);
            var identity=new AgentRelationBinding.ObjectIdentity(new TableRef(plan.schema(),plan.table()),plan.nativeId());
            pin.pinRelation(connection,identity,identity,owner.control(),owner::check);
            PreviewJdbcReader.preflight(owner,connection,plan.db(),plan.schema(),plan.table(),plan.nativeId(),plan.referenced().values(),changed);
            owner.check();
            var statement=connection.prepareStatement(plan.body(),ResultSet.TYPE_FORWARD_ONLY,ResultSet.CONCUR_READ_ONLY);
            owner.own(statement::close,statement::isClosed);
            activation=owner.control().activate(statement,Math.max(1,(review.timeoutMs+999)/1000));
            statement.setMaxRows(0);
            statement.setMaxFieldSize(0);
            statement.setFetchSize(64);
            for (int i=0;i<plan.bindings().size();i++) {
                owner.check();
                var binding=plan.bindings().get(i);
                binding.type().bind(statement,i+1,binding.value());
            }
            owner.check();
            owner.control().ensureNotCancelled(activation);
            var rows=statement.executeQuery();
            owner.own(rows::close,rows::isClosed);
            PreviewJdbcReader.verifyResultTypes(owner,rows,plan);
            var cursor=new ExportJdbcCursor(owner,review,statement,activation,rows,settlement);
            activation=null; // the cursor releases it after settlement
            return cursor;
        } catch (AgentRelationBinding.ObjectChanged drift) {
            changed.run();
            throw new IOException("Export source changed");
        } catch (AgentCatalogService.Failure failure) {
            throw sourceFailure(failure);
        } catch (SQLException failure) {
            throw new IOException("Export cursor open failed");
        } finally {
            if (activation!=null) owner.control().release(activation);
        }
    }

    public boolean next() throws IOException {
        try {
            owner.check();
            boolean found=rows.next();
            owner.check();
            checkWarnings();
            return found;
        } catch (SQLException failure) { throw new IOException("Export cursor read failed"); }
    }

    public InputStream openRecord() throws IOException {
        try {
            byte[] record=PreviewJdbcReader.exportRecord(owner,rows,review.plan,review.recordBytes);
            checkWarnings();
            return new ByteArrayInputStream(record);
        } catch (AgentCatalogService.Failure failure) { throw sourceFailure(failure); }
        catch (SQLException failure) { throw new IOException("Export record read failed"); }
    }

    private static TableExportFailure sourceFailure(AgentCatalogService.Failure failure) {
        return new TableExportFailure(failure.code()==AgentCatalogService.Code.UNSUPPORTED_PREVIEW ?
                TableExportFailure.Kind.TYPE : TableExportFailure.Kind.SOURCE);
    }

    private void checkWarnings() throws SQLException {
        if (rows.getWarnings()!=null || statement.getWarnings()!=null) throw new TableExportFailure(TableExportFailure.Kind.SOURCE);
    }

    public void close() throws IOException {
        try { settlement.close(); }
        catch (SQLException failure) { throw new IOException("Export transaction settlement failed"); }
        finally { owner.control().release(activation); }
    }
}
