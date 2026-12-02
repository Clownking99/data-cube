package com.datacube.agent.catalog;

import com.datacube.agent.config.AgentSettings.AgentProfile;
import com.datacube.agent.protocol.StrictJson;
import java.util.List;
import com.datacube.spi.model.DbType;
import java.math.*;
import java.time.*;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Host capabilities for preparation and explicit local review; never tool arguments. */
public final class CatalogPreview {
    public static final int MAX_TEMPLATE_BYTES = 65536;
    private CatalogPreview() {}
    /** The same scalar allowlist used by compilation; no UI type inference or JDBC. */
    public static String valueKind(DbType db,StrictJson.Value column){return PreviewType.column(db,column).kind().name();}
    public static PreviewPlans.Value parseValue(DbType db,StrictJson.Value column,String text) {
        try {
            if(text==null||text.length()>4096)throw new IllegalArgumentException();
            var type=PreviewType.column(db,column);
            PreviewPlans.Value value=switch(type.kind()) {
                case INT16,INT32,INT64->{if(!text.matches("[+-]?[0-9]+"))throw new IllegalArgumentException();yield new PreviewPlans.IntegerValue(new BigInteger(text));}
                case DECIMAL->new PreviewPlans.DecimalValue(new BigDecimal(text));
                case TEXT->new PreviewPlans.TextValue(text);
                case DATE->new PreviewPlans.DateValue(LocalDate.parse(text));
                case TIMESTAMP->new PreviewPlans.TimestampValue(LocalDateTime.parse(text));
                case BOOLEAN->{if(!"true".equals(text)&&!"false".equals(text))throw new IllegalArgumentException();yield new PreviewPlans.BooleanValue(Boolean.parseBoolean(text));}
            };
            value=type.normalize(value);
            BoundPreviewPlans.textLength(new BoundPreviewPlans.Column("local","local",column,type),value);
            return value;
        }catch(RuntimeException invalid){throw AgentCatalogService.fail(AgentCatalogService.Code.ARGUMENTS);}
    }
    public record Draft(String objectId,List<String> projection,List<PreviewPlans.Condition> conditions,
                        List<PreviewPlans.Sort> order,int maxRows) {
        public Draft {
            // Reuse the closed plan grammar and all existing count/value limits.
            var checked=new PreviewPlans.Plan("draft",objectId,projection,conditions,order,PreviewPlans.Purpose.RAW_ROWS,List.of(),maxRows);
            projection=checked.projection();conditions=checked.conditions();order=checked.order();
        }
        @Override public String toString(){return "PreviewDraft[redacted]";}
    }
    /** Host-issued pending draft data: exact names and canonical values, no opaque IDs or capability. Dies with its grant. */
    public static final class Proposal {
        public record Condition(String columnName,PreviewPlans.Operator operator,String valueText) {
            @Override public String toString(){return "ProposedCondition[redacted]";}
        }
        public record Sort(String columnName,PreviewPlans.Direction direction) {
            @Override public String toString(){return "ProposedSort[host-supplied]";}
        }
        private final String proposalId,schema,objectName,observationId;
        private final List<String> projection;
        private final List<Condition> conditions;
        private final List<Sort> order;
        private final int maxRows;
        private final com.datacube.agent.runtime.RuntimeData.Binding binding;
        private final Instant observedAt;
        Proposal(String proposalId,String schema,String objectName,String observationId,List<String> projection,
                 List<Condition> conditions,List<Sort> order,int maxRows,com.datacube.agent.runtime.RuntimeData.Binding binding,Instant observedAt) {
            this.proposalId=proposalId;this.schema=schema;this.objectName=objectName;this.observationId=observationId;
            this.projection=List.copyOf(projection);this.conditions=List.copyOf(conditions);this.order=List.copyOf(order);
            this.maxRows=maxRows;this.binding=binding;this.observedAt=observedAt;
        }
        public String proposalId(){return proposalId;}
        public String schema(){return schema;}
        public String objectName(){return objectName;}
        public String observationId(){return observationId;}
        public List<String> projection(){return projection;}
        public List<Condition> conditions(){return conditions;}
        public List<Sort> order(){return order;}
        public int maxRows(){return maxRows;}
        public com.datacube.agent.runtime.RuntimeData.Binding binding(){return binding;}
        public Instant observedAt(){return observedAt;}
        @Override public String toString(){return "PreviewProposal[host-issued,redacted]";}
    }
    /** Captured from the host session's saved configuration, never from model JSON. */
    public static final class HostBinding {
        final Object session;
        final long revision,generation;
        final String connectionName;
        final AgentProfile profile;
        final BooleanSupplier current;
        public HostBinding(Object session,long revision,long generation,String connectionName,AgentProfile profile,BooleanSupplier current) {
            this.session=Objects.requireNonNull(session);this.revision=revision;this.generation=generation;
            this.connectionName=Objects.requireNonNull(connectionName);this.profile=Objects.requireNonNull(profile);this.current=Objects.requireNonNull(current);
        }
        @Override public String toString(){return "PreviewHostBinding[host-issued]";}
    }
    public static final class Prepared {
        final AgentCatalogService.CatalogGrant grant;
        final HostBinding binding;
        final Object state,structures;
        final List<String> ids;
        final StrictJson.Value objects;
        Prepared(AgentCatalogService.CatalogGrant grant,HostBinding binding,Object state,Object structures,List<String> ids,StrictJson.Value objects) {
            this.grant=grant;this.binding=binding;this.state=state;this.structures=structures;this.ids=List.copyOf(ids);this.objects=objects;
        }
        /** Trusted local form supply, with exact names, opaque column IDs and observation identity. */
        public StrictJson.Value objects(){return objects;}
        @Override public String toString(){return "PreparedPreview[host-issued]";}
    }
    public static final class Review {
        final Prepared prepared;
        final BoundPreviewPlans compiled;
        final long issued;
        final BooleanSupplier editCurrent;
        final StrictJson.Value details;
        boolean consumed; // catalog admission lock only
        Review(Prepared prepared,BoundPreviewPlans compiled,long issued,StrictJson.Value details,BooleanSupplier editCurrent) {
            this.prepared=prepared;this.compiled=compiled;this.issued=issued;this.details=details;this.editCurrent=editCurrent;
        }
        /** Sensitive local review only. Do not put this value into Context, logs or model requests. */
        public StrictJson.Value details(){return details;}
        public String queryId(){return compiled.plans.keySet().iterator().next();}
        @Override public String toString(){return "PreviewReview[host-issued,redacted]";}
    }
}
