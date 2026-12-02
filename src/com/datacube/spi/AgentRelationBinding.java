package com.datacube.spi;

import com.datacube.spi.model.TableRef;
import java.sql.Connection;
import java.sql.SQLException;

/** Optional provider guarantee for executing a reviewed relation. A snapshot-only ID check is insufficient. */
public interface AgentRelationBinding {
    /** A current qualified name resolved to a different native object. */
    final class ObjectChanged extends SQLException {}
    record ObjectIdentity(TableRef table, long nativeId) {}

    /**
     * Before any catalog observation, atomically bind both qualified names to the expected current base objects.
     * Prevent re-resolution (including namespace changes) and changes to relevant metadata / policies until
     * transaction end on this same connection. Identical endpoints request a single-object pin. Fail if either guarantee is unavailable. Must honor cancellation
     * and bounded waits; a partial acquisition is released by rollback/connection close.
     */
    void pinRelation(Connection connection, ObjectIdentity source, ObjectIdentity target,
                     SqlExecutionControl control, Runnable checkCurrent) throws SQLException;
}
