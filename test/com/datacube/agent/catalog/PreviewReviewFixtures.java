package com.datacube.agent.catalog;

import com.datacube.service.ConnectionManager;
import java.time.Instant;

/** Test-only access to the existing compiler gate and the owned candidate grant. */
public final class PreviewReviewFixtures {
    private PreviewReviewFixtures() {}
    public static AgentCatalogService service(ConnectionManager manager,Runnable duringCompilation) {
        return new AgentCatalogService(manager,System::nanoTime,()->{},Instant::now,()->{},duringCompilation);
    }
    public static AgentCatalogService.CatalogGrant grant(CatalogPreview.Prepared prepared){return prepared.grant;}
}
