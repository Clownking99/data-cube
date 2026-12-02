package com.datacube.agent.catalog;

import com.datacube.agent.protocol.StrictJson;
import com.datacube.export.SafeResultFilePublisher;
import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static com.datacube.agent.catalog.AgentStructureSnapshot.json;
import static com.datacube.agent.catalog.BoundSemantics.field;

/** Sensitive local export review. Tickets are checked by identity against their issuing grant. */
public final class CatalogExport {
    private CatalogExport() {}

    public record Request(Path target, long maxRows, long maxBytes) {
        public Request {
            Objects.requireNonNull(target);
            if (!target.isAbsolute() || maxRows<0 || maxBytes<0)
                throw AgentCatalogService.fail(AgentCatalogService.Code.ARGUMENTS);
        }
        @Override public String toString() { return "ExportRequest[local]"; }
    }

    public static final class Review {
        final CatalogPreview.Review source;
        final BoundPreviewPlans.Approved plan;
        final SafeResultFilePublisher.Target target;
        final Request request;
        final BooleanSupplier editCurrent;
        final long edit;
        final int timeoutMs, recordBytes;
        private final StrictJson.Value details;

        Review(CatalogPreview.Review source, BoundPreviewPlans.Approved plan, SafeResultFilePublisher.Target target,
               Request request, BooleanSupplier editCurrent, long edit, int timeout, int recordBytes) {
            this.source=source;
            this.edit=edit;
            this.timeoutMs=timeout;
            this.recordBytes=recordBytes;
            this.plan=plan;
            this.target=target;
            this.request=request;
            this.editCurrent=editCurrent;
            var binding=source.prepared.binding;
            details=json("connection_name",binding.connectionName,"database_type",plan.db().name(),
                    "configuration_revision",binding.revision,"consent_generation",binding.generation,
                    "schema",plan.schema(),"table",plan.table(),"observation_id",plan.observationId(),
                    "semantic_snapshot_identity",field(source.compiled.manifest,"semantic_snapshot_identity"),
                    "sql",plan.body(),"bindings",StrictJson.array(plan.bindings().stream()
                            .map(b->b.type().binding(b.value())).toList()),
                    "columns",field(plan.publicDescription(),"projection"),
                    "target",target.path().toString(),"replace_existing",target.existed(),
                    "format","TYPED_JSONL_V1","max_rows",request.maxRows(),"max_bytes",request.maxBytes(),
                    "max_record_bytes",recordBytes,"run_timeout_ms",timeout);
            BoundPreviewPlans.measure(details,262144);
        }

        /** Recheck local display authority when the FX acknowledgement arrives after file publication. */
        public boolean currentForDisplay() { return source.prepared.grant.currentExportDetails(this); }
        public CatalogPreview.Review sourcePlan() { return source; }
        public StrictJson.Value details() { return details; }
        @Override public String toString() { return "ExportReview[local]"; }
    }

    public static final class Approval {
        private final UUID id=UUID.randomUUID();
        final Review review;
        Approval(Review review) { this.review=review; }
        public UUID id() { return id; }
        @Override public String toString() { return "ExportApproval[local]"; }
    }
}
