package com.datacube.agent.catalog;

import com.datacube.service.PreviewJdbcFixture;
import com.datacube.service.StructureJdbcRows;
import com.datacube.spi.AgentRelationBinding.*;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.*;
import java.util.concurrent.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class RelationBindingRaceTest {
    @ParameterizedTest @ValueSource(strings={"object0","object1"})
    void concurrentReplacementCannotPassCurrentBindingAndOldSnapshotCannotAuthorizeReplacement(String name) throws Exception {
        var jdbc = new PreviewJdbcFixture(DbType.ORACLE);
        var binding = new SyntheticRelationBinding(jdbc);
        var target = jdbc.catalog.manager.captureAgentRead("catalog");
        var sourceId = id("object0");
        var targetId = id("object1");
        try (var worker = Executors.newSingleThreadExecutor(); var connection = target.openDedicated()) {
            connection.setAutoCommit(false);
            binding.pinRelation(connection,sourceId,targetId,new SqlExecutionControl(),()->{});
            assertFalse(worker.submit(()->binding.replace(name)).get(5,TimeUnit.SECONDS));
            connection.rollback();
            assertTrue(worker.submit(()->binding.replace(name)).get(5,TimeUnit.SECONDS));
            // The exact same reviewed names/IDs, after a committed replacement with the same name.
            assertThrows(ObjectChanged.class,()->binding.pinRelation(connection,sourceId,targetId,new SqlExecutionControl(),()->{}));
            assertEquals(1,binding.pins.get());
            assertEquals(0,jdbc.business.get());
        }
    }
    private static ObjectIdentity id(String name) {
        return new ObjectIdentity(new TableRef("s",name),StructureJdbcRows.id(name));
    }
}
