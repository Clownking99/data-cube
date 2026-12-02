package com.datacube.agent.catalog;

import com.datacube.agent.config.AgentSettings.Budget;
import com.datacube.agent.config.AgentSettings.AgentProfile;
import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.runtime.HostTools;
import com.datacube.agent.runtime.RuntimeData.*;
import com.datacube.agent.runtime.RuntimeFailure;
import com.datacube.service.ConnectionManager;
import com.datacube.spi.SqlExecutionControl;
import com.datacube.spi.model.TableInfo;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import com.datacube.export.SafeResultFilePublisher;

/** Host-only service slice. No default application registration, configuration loading or shared JDBC. */
public final class AgentCatalogService implements AutoCloseable {
    public static final int MAX_OBJECTS=10_000, MAX_IDENTITY_BYTES=256*1024;
    public enum Code { AUTHORIZATION, CHANGED, BUSY, CANCELLED, TIMEOUT, DIRECTORY_LIMIT, STRUCTURE_LIMIT, SEMANTIC_LIMIT, PREVIEW_LIMIT, UNSUPPORTED_PREVIEW, NEEDS_CLARIFICATION, RESULT_LIMIT, INVALID_METADATA, READ_FAILED, ARGUMENTS }
    public static final class Failure extends RuntimeException {
        private final Code code;
        private Failure(Code code) { super(code.name(),null,false,false); this.code=code; }
        public Code code() { return code; }
    }
    public record Permissions(boolean readMetadata,boolean sendMetadata,boolean readPreview,boolean sendPreview) {
        public Permissions(boolean readMetadata,boolean sendMetadata){this(readMetadata,sendMetadata,false,false);}
    }
    /** Service-owned limits; model turns, history and request budgets remain owned by AgentRuntime. */
    public record Limits(int maxRows,int maxRowBytes,int maxResponseBytes,int runTimeoutMs) {
        public Limits {
            if(maxRows<1||maxRows>200||maxRowBytes<1||maxRowBytes>1048576||maxResponseBytes<1||maxResponseBytes>1048576
                    ||runTimeoutMs<100||runTimeoutMs>300000)throw fail(Code.ARGUMENTS);
        }
        Budget runtimeBudget() { return new Budget(maxRows,maxRowBytes,1,maxResponseBytes,maxResponseBytes,1,1,runTimeoutMs,1); }
    }
    public record View(boolean busy,Settlement settlement,int livingHelpers) {}
    private record ObjectName(String id,String name,TableInfo.Kind kind,long databaseId,StrictJson.Value row) {
        @Override public String toString(){return "CatalogObject[host-bound]";}
    }
    private record Snapshot(List<ObjectName> objects,Instant observedAt) {}
    private record Structures(Map<String,AgentStructureSnapshot.Description> descriptions,int bytes) {}
    private static final Structures EMPTY_STRUCTURES=new Structures(Map.of(),0),REVOKED_STRUCTURES=new Structures(Map.of(),0);
    private record Preparation(BoundSemantics snapshot,BoundPreviewPlans preview,boolean installed,boolean sealed) {}
    private static final Preparation DRAFT=new Preparation(null,null,false,false),EMPTY_SEALED=new Preparation(null,null,false,true),REVOKED_SEMANTICS=new Preparation(null,null,true,true);
    private static final Snapshot REVOKED=new Snapshot(List.of(),Instant.EPOCH);
    private final ConnectionManager connections;
    private final Object admission=new Object();
    private final java.util.function.LongSupplier clock;
    private final Runnable beforePublication;
    private final java.util.function.Supplier<Instant> observationClock;
    private final Runnable beforeSemanticInstall;
    private final Runnable beforePreviewInstall;
    private long issuance;
    private final AtomicReference<CatalogGrant> activeGrant=new AtomicReference<>();
    private final AtomicReference<Job> activeJob=new AtomicReference<>();
    private volatile boolean closed;

    public AgentCatalogService(ConnectionManager connections) { this(connections,System::nanoTime); }
    AgentCatalogService(ConnectionManager connections,java.util.function.LongSupplier clock) {
        this(connections,clock,()->{});
    }
    AgentCatalogService(ConnectionManager connections,java.util.function.LongSupplier clock,Runnable beforePublication) {
        this(connections,clock,beforePublication,Instant::now);
    }
    AgentCatalogService(ConnectionManager connections,java.util.function.LongSupplier clock,Runnable beforePublication,java.util.function.Supplier<Instant> observationClock) {
        this(connections,clock,beforePublication,observationClock,()->{});
    }
    AgentCatalogService(ConnectionManager connections,java.util.function.LongSupplier clock,Runnable beforePublication,java.util.function.Supplier<Instant> observationClock,Runnable beforeSemanticInstall) {
        this(connections,clock,beforePublication,observationClock,beforeSemanticInstall,()->{});
    }
    AgentCatalogService(ConnectionManager connections,java.util.function.LongSupplier clock,Runnable beforePublication,java.util.function.Supplier<Instant> observationClock,Runnable beforeSemanticInstall,Runnable beforePreviewInstall) {
        this.connections=Objects.requireNonNull(connections);this.clock=Objects.requireNonNull(clock);
        this.beforePublication=Objects.requireNonNull(beforePublication);
        this.observationClock=Objects.requireNonNull(observationClock);
        this.beforeSemanticInstall=Objects.requireNonNull(beforeSemanticInstall);
        this.beforePreviewInstall=Objects.requireNonNull(beforePreviewInstall);
    }

    /** Trusted host entry. Model arguments never reach this method. Replaces the previous grant. */
    public CatalogGrant authorize(String connectionId,String schema,Permissions permissions,Limits budget) {
        identity(schema);if(connectionId==null||permissions==null||budget==null)throw fail(Code.ARGUMENTS);
        long expected;
        synchronized(admission) {
            if(closed)throw fail(Code.CHANGED);expected=++issuance;
            var old=activeGrant.getAndSet(null);if(old!=null)old.close();
        }
        ConnectionManager.AgentReadTarget target;
        try { target=connections.captureAgentRead(connectionId); }
        catch(RuntimeException invalid) { throw fail(Code.AUTHORIZATION); }
        var next=new CatalogGrant(target,schema,permissions,budget);
        synchronized(admission) {
            if(closed||issuance!=expected){next.close();throw fail(Code.CHANGED);}
            activeGrant.set(next);if(!next.current()){next.close();throw fail(Code.CHANGED);}return next;
        }
    }

    public final class CatalogGrant implements AutoCloseable {
        private final AgentCatalogService owner=AgentCatalogService.this;
        private final ConnectionManager.AgentReadTarget target;
        private final String schema,connectionRef=UUID.randomUUID().toString();
        private final Permissions permissions;
        private final Limits budget;
        private final AtomicBoolean revoked=new AtomicBoolean();
        private final Binding binding=new Binding(UUID.randomUUID().toString(),UUID.randomUUID().toString());
        private final ScopeAuthority authority;
        private final AtomicReference<Snapshot> snapshot=new AtomicReference<>();
        private final AtomicReference<Structures> structures=new AtomicReference<>(EMPTY_STRUCTURES);
        private final AtomicReference<Preparation> semantics=new AtomicReference<>(DRAFT);
        private volatile CatalogPreview.Prepared previewDraft;
        private volatile CatalogPreview.Review previewReview;
        private volatile CatalogExport.Review exportReview;
        private volatile CatalogExport.Approval exportApproval;
        private volatile long exportEdit; // increments under admission, read by the physical owner
        private final AtomicReference<RelationJoin.Review> joinReview = new AtomicReference<>();
        final AtomicReference<CatalogPreview.Proposal> previewProposal=new AtomicReference<>();
        private long previewEdit; // admission lock
        private volatile CatalogPreview.HostBinding previewBinding;
        private volatile boolean previewPending;
        private volatile BooleanSupplier approvedPreviewEdit;
        private final PreviewResults previewResults=new PreviewResults(()->!closed&&!revoked.get()&&activeGrant.get()==this);
        private final AutoCloseable subscription;
        private CatalogGrant(ConnectionManager.AgentReadTarget target,String schema,Permissions permissions,Limits budget) {
            this.target=target;this.schema=schema;this.permissions=permissions;this.budget=budget;
            authority=new ScopeAuthority(binding,this::current);
            subscription=target.whenInvalidated(this::invalidateIntent);
        }
        public boolean current() { return !closed&&!revoked.get()&&activeGrant.get()==this&&target.current()&&(previewBinding==null||hostCurrent(previewBinding))&&(approvedPreviewEdit==null||guardCurrent(approvedPreviewEdit)); }
        public Input input(UserInput user,boolean stream) {
            var semantic=seal(this);List<com.datacube.agent.protocol.ProtocolData.Context> context=List.of();
            if(semantic!=null) { allowed();context=contexts(semantic);allowed(); }
            check();return new Input(user,context,binding,authority,stream);
        }
        /** Host-only candidate directory; exact schema and bounded by the same A2.1 read rules. */
        public List<CatalogScope.ScopeObject> listObjects() {
            return AgentCatalogService.this.listObjects(this);
        }
        /** Host-only metadata inspection of an exact two-table selection. */
        public List<DeclaredForeignKey> inspectForeignKeys(List<String> selectedIds) {
            allowed();
            var directory = snapshot.get();
            if (directory == null || directory == REVOKED) throw fail(Code.CHANGED);
            var ids = selection(directory, selectedIds);
            if (ids.size() != 2 || directory.objects().stream().anyMatch(o -> ids.contains(o.id()) && o.kind()!=TableInfo.Kind.TABLE))
                throw fail(Code.ARGUMENTS);
            var rows = describe(ids).rows();
            var result = DeclaredForeignKey.between(rows.get(0), rows.get(1));
            allowed();
            return result;
        }
        /** Host-only atomic apply: validate exact selection, describe all, install object-only semantics, seal one bundle. */
        public CatalogScope applyObjects(List<String> selectedIds,String label,String version,AgentProfile profile) {
            return AgentCatalogService.this.applyObjects(this,selectedIds,label,version,profile);
        }
        public CatalogPreview.Prepared preparePreview(List<String> selectedIds,String label,String version,CatalogPreview.HostBinding binding) {
            return AgentCatalogService.this.preparePreview(this,selectedIds,label,version,binding);
        }
        public CatalogPreview.Review reviewPreview(CatalogPreview.Prepared prepared,CatalogPreview.Draft draft,CatalogPreview.HostBinding binding) {
            return reviewPreview(prepared,draft,binding,()->true);
        }
        /** Session captures this pure memory guard before enqueue, never at compile start. */
        public CatalogPreview.Review reviewPreview(CatalogPreview.Prepared prepared,CatalogPreview.Draft draft,CatalogPreview.HostBinding binding,BooleanSupplier editCurrent) {
            return AgentCatalogService.this.reviewPreview(this,prepared,draft,binding,editCurrent);
        }
        public CatalogScope approvePreview(CatalogPreview.Review review,CatalogPreview.HostBinding binding) {
            return AgentCatalogService.this.approvePreview(this,review,binding);
        }
        /** Immediate edit intent. Does not perform IO or mutate an approved bundle. */
        public void discardPreviewReview() { synchronized(admission){previewReview=null;previewEdit++;discardExportReview();} }

        public void discardExportReview() {
            synchronized (admission) {
                exportEdit++;
                exportReview=null;
                exportApproval=null;
            }
        }

        /** Portable local template from the current raw-row review. No bindings or approvals are retained. */
        public byte[] reportTemplate(CatalogPreview.Review review, CatalogPreview.HostBinding host) {
            BoundPreviewPlans.Approved plan;
            synchronized (admission) {
                checkExportSource(review,host,()->true);
                plan=review.compiled.plans.get(review.queryId());
            }
            byte[] document=ReportTemplate.encode(plan);
            synchronized (admission) {
                checkExportSource(review,host,()->true);
                return document;
            }
        }

        public void checkTemplateReview(CatalogPreview.Review review, CatalogPreview.HostBinding host) {
            synchronized (admission) { checkExportSource(review,host,()->true); }
        }

        public ReportTemplate inspectTemplate(CatalogPreview.Prepared prepared, byte[] bytes, CatalogPreview.HostBinding host) {
            synchronized (admission) { checkPrepared(this,prepared,host); }
            var template=ReportTemplate.inspect(bytes,target.type(),prepared);
            if (template.maxRows()>Math.min(budget.maxRows(),host.profile.budget().maxRows())) throw fail(Code.PREVIEW_LIMIT);
            synchronized (admission) { checkPrepared(this,prepared,host); }
            return template;
        }

        /** Recompile using the newly prepared grant and supplied slot values. Issues only a fresh review. */
        public CatalogPreview.Review reviewTemplate(CatalogPreview.Prepared prepared, byte[] document,
                Map<String,String> parameters, CatalogPreview.HostBinding host, BooleanSupplier editCurrent) {
            return AgentCatalogService.this.reviewPlan(this,prepared,
                    ()->ReportTemplate.bind(document,parameters,target.type(),prepared),host,editCurrent);
        }

        boolean currentExportDetails(CatalogExport.Review review) {
            synchronized (admission) {
                return exportEdit == review.edit && previewReview == review.source && current()
                        && hostCurrent(review.source.prepared.binding)
                        && guardCurrent(review.source.editCurrent) && guardCurrent(review.editCurrent);
            }
        }

        private void checkExportSource(CatalogPreview.Review source, CatalogPreview.HostBinding host, BooleanSupplier current) {
            if (source==null || previewReview!=source || source.consumed) throw fail(Code.CHANGED);
            checkPrepared(this,source.prepared,host);
            long age=clock.getAsLong()-source.issued;
            if (age<0 || age>=TimeUnit.MINUTES.toNanos(10) || !guardCurrent(source.editCurrent) || !guardCurrent(current))
                throw fail(Code.CHANGED);
        }

        /** Source is a pending raw single-table review. Export requires its own host decision. */
        public CatalogExport.Review reviewExport(CatalogPreview.Review source, CatalogExport.Request request,
                CatalogPreview.HostBinding host, BooleanSupplier current) throws SafeResultFilePublisher.Failure {
            long edit;
            BoundPreviewPlans.Approved plan;
            synchronized (admission) {
                discardExportReview();
                edit=exportEdit;
                checkExportSource(source,host,current);
                if (request==null) throw fail(Code.ARGUMENTS);
                plan=source.compiled.plans.get(source.queryId());
                if (plan.plan().purpose()!=PreviewPlans.Purpose.RAW_ROWS || plan.plan().aggregate()!=null)
                    throw fail(Code.UNSUPPORTED_PREVIEW);
            }
            var targetFile=SafeResultFilePublisher.capture(request.target());
            var review=new CatalogExport.Review(source,plan,targetFile,request,current,edit,
                    Math.min(budget.runTimeoutMs(),host.profile.budget().runTimeoutMs()),
                    Math.min(budget.maxRowBytes(),host.profile.budget().maxRowBytes()));
            synchronized (admission) {
                checkExportSource(source,host,current);
                if (edit!=exportEdit) throw fail(Code.CHANGED);
                exportReview=review;
                return review;
            }
        }

        public CatalogExport.Approval approveExport(CatalogExport.Review review, CatalogPreview.HostBinding host)
                throws SafeResultFilePublisher.Failure {
            long edit;
            synchronized (admission) {
                if (review==null || exportReview!=review) throw fail(Code.CHANGED);
                checkExportSource(review.source,host,review.editCurrent);
                exportReview=null;
                edit=exportEdit;
            }
            review.target.verifyCurrent();
            synchronized (admission) {
                checkExportSource(review.source,host,review.editCurrent);
                if (edit!=exportEdit) throw fail(Code.CHANGED);
                exportApproval=new CatalogExport.Approval(review);
                return exportApproval;
            }
        }

        /** Reserve the reviewed operation once, before opening an export cursor or creating a temporary file. */
        CatalogExport.Review claimExport(CatalogExport.Approval approval, CatalogPreview.HostBinding host)
                throws SafeResultFilePublisher.Failure {
            long edit;
            synchronized (admission) {
                if (approval==null || exportApproval!=approval) throw fail(Code.CHANGED);
                exportApproval=null;
                checkExportSource(approval.review.source,host,approval.review.editCurrent);
                edit=exportEdit;
            }
            approval.review.target.verifyCurrent();
            synchronized (admission) {
                checkExportSource(approval.review.source,host,approval.review.editCurrent);
                if (edit!=exportEdit) throw fail(Code.CHANGED);
                return approval.review;
            }
        }
        public com.datacube.export.CompleteExport.Receipt executeExport(CatalogExport.Approval approval,
                CatalogPreview.HostBinding host) throws Exception {
            var review=claimExport(approval,host);
            var pin=target.relationBinding().orElseThrow(()->fail(Code.UNSUPPORTED_PREVIEW));
            var job=new Job(this,()->{},()->exportEdit!=review.edit || previewReview!=review.source
                    || !guardCurrent(review.editCurrent) || !guardCurrent(review.source.editCurrent),review.timeoutMs);
            synchronized (admission) {
                job.check();
                if (!activeJob.compareAndSet(null,job)) throw fail(Code.BUSY);
            }
            try {
                job.start();
                job.check();
                return com.datacube.export.CompleteExport.publishGuarded(approval.id(),review.target,
                        review.request.maxRows(),review.request.maxBytes(),
                        ()->ExportJdbcCursor.open(job,target,pin,review,this::invalidateIntent,()->{
                            try { job.closePreviewResources(); } finally { job.finish(); }
                        }),
                        job::check,observationClock);
            } catch (Exception error) {
                // A failed rollback or close can request cancellation solely to hold the cleanup slot.
                if (!job.cleanupOnlyCancellation || job.failureCode()!=Code.READ_FAILED) job.check();
                throw error;
            } finally {
                try { job.closePreviewResources(); }
                finally { try { job.finish(); } finally { job.releaseSlot(); } }
            }
        }

        private List<com.datacube.agent.protocol.ProtocolData.Context> contexts(BoundSemantics semantic) {
            var context=new ArrayList<com.datacube.agent.protocol.ProtocolData.Context>();
            for(var object:semantic.objects.values())context.add(context(object.row(),object.observedAt(),Completeness.COMPLETE));
            for(var entry:semantic.metrics.values())context.add(context(entry.row(),entry.observedAt(),entry.usable()?Completeness.COMPLETE:Completeness.UNKNOWN));
            for(var entry:semantic.relations.values())context.add(context(entry.row(),entry.observedAt(),entry.usable()?Completeness.COMPLETE:Completeness.UNKNOWN));
            context.add(context(semantic.manifest,semantic.provenance.observedAt(),Completeness.COMPLETE));
            var preview=semantics.get().preview();if(preview!=null)context.add(context(preview.manifest,preview.provenance.observedAt(),Completeness.COMPLETE));
            try {
                var envelopes=context.stream().map(item->AgentStructureSnapshot.json("source",AgentStructureSnapshot.json("scope",item.source().scope(),"revision",item.source().revision(),
                        "observedAt",item.source().observedAt().toString(),"sensitivity",item.source().sensitivity().name(),"completeness",item.source().completeness().name()),"fact",item.fact())).toList();
                StrictJson.array(envelopes).utf8(budget.maxResponseBytes());
            }catch(RuntimeException limited){throw fail(Code.RESULT_LIMIT);}
            return List.copyOf(context);
        }
        private com.datacube.agent.protocol.ProtocolData.Context context(StrictJson.Value value,Instant at,Completeness completeness) {
            return new com.datacube.agent.protocol.ProtocolData.Context(new Source(binding.scope(),binding.revision(),at,Sensitivity.METADATA,completeness),value);
        }
        /** Trusted host executable aggregate policy; uses the same one-shot review/approval ticket. */
        public CatalogPreview.Review reviewAggregate(CatalogPreview.Prepared prepared,AggregatePlans.Draft draft,CatalogPreview.HostBinding binding,BooleanSupplier editCurrent) {
            return AgentCatalogService.this.reviewPlan(this,prepared,()->draft==null?null:draft.plan(UUID.randomUUID().toString()),binding,editCurrent);
        }
        /** Trusted host preparation only. To change it, close this grant and prepare a newly authorized grant with fresh IDs. */
        public void installSemantics(CatalogSemantics.Snapshot snapshot){AgentCatalogService.this.install(this,snapshot);}
        /** Reviews an installed relation using this grant's immutable observations, without acquiring JDBC. */
        public RelationStructureReview reviewRelationStructure(String relationId) {
            var semantic = requiredSemantics(this);
            var entry = semantic.relations.get(CatalogSemantics.label(relationId, 128));
            if (entry == null) throw fail(Code.AUTHORIZATION);
            var result = RelationStructureReview.assess(target.type(), entry.row(), semantic.objects);
            allowed();
            return result;
        }
        /** Metadata-only diagnostic. Completion carries no permission or proof into a later transaction. */
        public void recheckRelationStructure(String relationId) {
            runRelation(this, relationId, null);
        }

        /** Confirm the selected declaration against this grant before issuing a host-only SQL review. */
        public RelationJoin.Review confirmRelation(List<String> ids, DeclaredForeignKey selected,
                CatalogPreview.HostBinding binding, BooleanSupplier editCurrent) {
            synchronized (admission) {
                previewBinding(this,binding);
                if (semantics.get()!=DRAFT || previewPending || !guardCurrent(editCurrent)) throw fail(Code.CHANGED);
                previewBinding=binding;
                approvedPreviewEdit=editCurrent;
            }
            if (!inspectForeignKeys(ids).contains(selected)) throw fail(Code.CHANGED);
            var descriptions=structures.get().descriptions();
            for (String id:ids) usableStructure(descriptions.get(id));
            var provenance=new CatalogSemantics.Provenance("datacube-host-ui","relation-review-v1",observationClock.get());
            var relation=new CatalogSemantics.Relation("host-relation",provenance,CatalogSemantics.Status.HOST_CONFIRMED,
                    selected.members().stream().map(DeclaredForeignKey.Member::binding).toList(),
                    "Each visible source row",CatalogSemantics.Cardinality.MANY_TO_ONE,
                    "Count null references separately","Retain repeated source references");
            installSemantics(new CatalogSemantics.Snapshot(provenance,ids,List.of(),List.of(relation)));
            return reviewRelationJoin(relation.id(),new RelationStructureReview.Witness(selected.name(),"FK"));
        }

        /** A sensitive host-only review. Nothing is sent to a model. Each new review replaces its predecessor. */
        public RelationJoin.Review reviewRelationJoin(String relationId) {
            return reviewRelationJoin(relationId,null);
        }

        private RelationJoin.Review reviewRelationJoin(String relationId,RelationStructureReview.Witness selectedKey) {
            synchronized (admission) {
                previewAllowed();
                if (activeJob.get() != null) throw fail(Code.BUSY);
                joinReview.set(null);
                var semantic = requiredSemantics(this);
                var entry = semantic.relations.get(CatalogSemantics.label(relationId, 128));
                if (entry == null) throw fail(Code.AUTHORIZATION);
                if (target.relationBinding().isEmpty()) throw fail(Code.UNSUPPORTED_PREVIEW);
                var review = RelationJoin.review(relationId, target.type(), semantic, entry.row(), nativeIds(this,semantic), schema, selectedKey);
                joinReview.set(review);
                check();
                return review;
            }
        }

        public void discardRelationJoinReview() { joinReview.set(null); }

        /** The host explicitly approves the exact reviewed statement and consumes that review once. */
        public RelationJoin.Counts approveAndExecuteRelationJoin(RelationJoin.Review review) {
            if (review == null) throw fail(Code.AUTHORIZATION);
            return runRelation(this, review.relationId, review);
        }
        /** Trusted host only; concrete bindings are immutable approvals, never model arguments. */
        public void installPreviewPlans(PreviewPlans.Snapshot snapshot){AgentCatalogService.this.installPreviews(this,snapshot);}
        /** Explicit host review of sensitive approvals. Never automatically sent as metadata. */
        public StrictJson.Value reviewPreviewPlans(){check();if(!permissions.readPreview())throw fail(Code.AUTHORIZATION);var plans=semantics.get().preview();if(plans==null)throw fail(Code.AUTHORIZATION);check();return plans.envelope;}
        public int retainedPreviewResults(){return previewResults.accepted();}
        public int reservedPreviewResults(){return previewResults.retained();}
        public int retainedPreviewBytes(){return previewResults.bytes();}
        private void previewAllowed(){allowed();if(!permissions.readPreview()||!permissions.sendPreview())throw fail(Code.AUTHORIZATION);}
        public ToolOutput searchFields(String query,List<String> objectIds,int limit){return fields(this,query,objectIds,limit,()->{},()->false,budget.maxRows(),budget.maxRowBytes());}
        public ToolOutput metric(String key){return metricDefinition(this,key,()->{},()->false,budget.maxRows(),budget.maxRowBytes());}
        private void check() { if(!current())throw fail(Code.CHANGED); }
        private void allowed() {
            check();if(!permissions.readMetadata()||!permissions.sendMetadata())throw fail(Code.AUTHORIZATION);
        }
        public int retainedObjects() { var value=snapshot.get();return value==null||value==REVOKED?0:value.objects().size(); }
        // Published identities survive ordinary budget/read failures. New work is staged until publication.
        private void forgetSnapshot() { if(revoked.get())snapshot.set(REVOKED); }
        public int retainedDescriptions(){var value=structures.get();return value==REVOKED_STRUCTURES?0:value.descriptions().size();}
        public int retainedStructureBytes(){var value=structures.get();return value==REVOKED_STRUCTURES?0:value.bytes();}
        /** Background host convenience entry; runtime integration uses the bound Invocation below. */
        public ToolOutput search(String query,int limit) {
            return AgentCatalogService.this.search(this,query,limit,()->{},()->false,budget.maxRows(),budget.maxRowBytes());
        }
        public ToolOutput describe(List<String> objectIds) {
            return AgentCatalogService.this.describe(this,objectIds,()->{},()->false,budget.maxRows(),budget.maxRowBytes());
        }
        private void invalidateIntent() {
            revoked.set(true);exportReview=null;exportApproval=null;joinReview.set(null);previewDraft=null;previewReview=null;previewProposal.set(null);authority.close();snapshot.set(REVOKED);structures.set(REVOKED_STRUCTURES);semantics.set(REVOKED_SEMANTICS);previewResults.revoke();activeGrant.compareAndSet(this,null);
            Job job=activeJob.get();if(job!=null&&job.grant==this)job.requestCancel();
        }
        @Override public void close() {
            invalidateIntent();try{subscription.close();}catch(Exception ignored){/* Subscription only removes a queue entry. */}
        }
        @Override public String toString() { return "CatalogGrant[host-issued]"; }
    }

    public HostTools tools(CatalogGrant grant) {
        if(grant==null||grant.owner!=this)throw fail(Code.AUTHORIZATION);
        var semantics=seal(grant);
        if(!grant.permissions.readMetadata()||!grant.permissions.sendMetadata())return new HostTools(Map.of(),Set.of());
        HostTools.Tool search=invocation->{
            invocation.requireAuthority(grant.authority);grant.allowed();
            if(!invocation.binding().equals(grant.binding))throw fail(Code.AUTHORIZATION);
            var args=invocation.call().arguments();
            int limit=args.field("limit").map(v->v.integer().intValueExact()).orElse(200);
            if(args.field("domain").map(StrictJson.Value::string).orElse("OBJECTS").equals("FIELDS")) {
                var array=args.field("object_ids").orElseThrow();var ids=new ArrayList<String>();for(int i=0;i<array.size();i++)ids.add(array.at(i).string());
                return fields(grant,args.field("query").orElseThrow().string(),ids,limit,invocation::checkCurrent,invocation::cancelled,invocation.remainingRows(),invocation.remainingRowBytes());
            }
            return search(grant,args.field("query").orElseThrow().string(),limit,
                    invocation::checkCurrent,invocation::cancelled,invocation.remainingRows(),invocation.remainingRowBytes());
        };
        HostTools.Tool describe=invocation->{
            invocation.requireAuthority(grant.authority);grant.allowed();
            if(!invocation.binding().equals(grant.binding))throw fail(Code.AUTHORIZATION);
            var array=invocation.call().arguments().field("object_ids").orElseThrow();var ids=new ArrayList<String>();
            for(int i=0;i<array.size();i++)ids.add(array.at(i).string());
            return describe(grant,ids,invocation::checkCurrent,invocation::cancelled,invocation.remainingRows(),invocation.remainingRowBytes());
        };
        var tools=new EnumMap<SyntheticTool,HostTools.Tool>(SyntheticTool.class);tools.put(SyntheticTool.SEARCH_CATALOG,search);tools.put(SyntheticTool.DESCRIBE_OBJECTS,describe);
        if(semantics!=null) {
            tools.put(SyntheticTool.PROPOSE_PREVIEW,invocation->{
                invocation.requireAuthority(grant.authority);grant.allowed();if(!invocation.binding().equals(grant.binding))throw fail(Code.AUTHORIZATION);
                return proposePreview(grant,invocation);
            });
            tools.put(SyntheticTool.GET_METRIC_DEFINITION,invocation->{
                invocation.requireAuthority(grant.authority);grant.allowed();if(!invocation.binding().equals(grant.binding))throw fail(Code.AUTHORIZATION);
                return metricDefinition(grant,invocation.call().arguments().field("metric").orElseThrow().string(),invocation::checkCurrent,invocation::cancelled,invocation.remainingRows(),invocation.remainingRowBytes());
            });
        }
        var previews=grant.semantics.get().preview();
        if(previews!=null&&!previews.plans.isEmpty()&&grant.permissions.readPreview()&&grant.permissions.sendPreview()) {
            tools.put(SyntheticTool.PREVIEW_QUERY,invocation->preview(grant,invocation));
            tools.put(SyntheticTool.GET_JOB_STATUS,invocation->previewStatus(grant,invocation));
            return new HostTools(tools,previews.plans.keySet());
        }
        return new HostTools(tools,Set.of());
    }
    /** Host-only candidate names. Never a tool result and never a capability by itself. */
    private List<CatalogScope.ScopeObject> listObjects(CatalogGrant grant) {
        try { return listObjectsBound(grant); }
        catch(RuntimeException failed) { if(grant!=null&&grant.owner==this)grant.close(); throw failed; }
    }
    private List<CatalogScope.ScopeObject> listObjectsBound(CatalogGrant grant) {
        if(grant==null||grant.owner!=this)throw fail(Code.AUTHORIZATION);
        grant.allowed();
        Snapshot current=grant.snapshot.get();
        if(current==null||current==REVOKED) {
            var job=new Job(grant,()->{},()->false);
            synchronized(admission){grant.allowed();if(closed)throw fail(Code.CHANGED);if(!activeJob.compareAndSet(null,job))throw fail(Code.BUSY);}
            Snapshot loaded=null;
            try {
                try {
                    job.check();job.start();job.check();loaded=load(job);job.check();
                }catch(Failure|RuntimeFailure safe){grant.forgetSnapshot();throw safe;}
                catch(Exception invalid){grant.forgetSnapshot();throw fail(job.failureCode());}
                finally{job.finish();if(job.cancelled.get()||!grant.current())grant.forgetSnapshot();}
                try {
                    beforePublication.run();job.check();
                    if(!grant.snapshot.compareAndSet(null,loaded))throw fail(Code.CHANGED);
                    job.check();current=grant.snapshot.get();
                }catch(RuntimeException failed){grant.snapshot.compareAndSet(loaded,null);grant.forgetSnapshot();throw failed;}
            }finally{job.releaseSlot();}
        }
        if(current==null||current==REVOKED||!grant.current())throw fail(Code.CHANGED);
        return current.objects().stream().map(object->new CatalogScope.ScopeObject(object.id(),object.name(),object.kind().name())).toList();
    }

    /** Atomic host apply. Any failure revokes the candidate grant; no partial semantics or reusable tools survive. */
    private CatalogScope applyObjects(CatalogGrant grant,List<String> selectedIds,String label,String version,AgentProfile profile) {
        if(grant==null||grant.owner!=this||profile==null)throw fail(Code.AUTHORIZATION);
        try {
            var ids=prepareObjects(grant,selectedIds,label,version,profile);
            var sealed=seal(grant);if(sealed==null)throw fail(Code.CHANGED);
            return scopeBundle(grant,ids,profile);
        }catch(RuntimeException failed){grant.close();throw failed;}
    }

    private List<String> prepareObjects(CatalogGrant grant,List<String> selectedIds,String label,String version,AgentProfile profile) {
        grant.allowed();var snapshot=grant.snapshot.get();if(snapshot==null||snapshot==REVOKED)throw fail(Code.AUTHORIZATION);
        var ids=selection(snapshot,selectedIds);
        if(!profile.sendMetadata()||!profile.tools().containsAll(Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS)))throw fail(Code.AUTHORIZATION);
        grant.describe(ids);var descriptions=grant.structures.get().descriptions();
        for(String id:ids){var description=descriptions.get(id);if(description==null)throw fail(Code.AUTHORIZATION);usableStructure(description);}
        Instant observed=ids.stream().map(id->descriptions.get(id).observedAt()).max(Comparator.naturalOrder()).orElseThrow();
        grant.installSemantics(new CatalogSemantics.Snapshot(new CatalogSemantics.Provenance(label,version,observed),ids,List.of(),List.of()));
        return ids;
    }
    private CatalogScope scopeBundle(CatalogGrant grant,List<String> ids,AgentProfile profile) {
        var semantic=grant.semantics.get().snapshot();if(semantic==null)throw fail(Code.CHANGED);
        var contexts=grant.contexts(semantic);if(contexts.size()>64)throw fail(Code.RESULT_LIMIT);
        var tools=tools(grant);var definitions=tools.definitions(profile,grant.binding);
        var objects=ids.stream().map(id->{var row=semantic.objects.get(id).row();return new CatalogScope.ScopeObject(id,BoundSemantics.field(row,"name").string(),BoundSemantics.field(row,"kind").string());}).toList();
        grant.check();return new CatalogScope(grant,grant.binding,grant.authority,contexts,tools,definitions,objects,
                semantic.provenance.observedAt(),semantic.provenance.label(),semantic.provenance.version());
    }
    private static boolean hostCurrent(CatalogPreview.HostBinding binding) {
        return guardCurrent(binding.current);
    }
    private static boolean guardCurrent(BooleanSupplier guard) {
        try{return guard!=null&&guard.getAsBoolean();}catch(RuntimeException unavailable){return false;}
    }
    private static void previewProfile(AgentProfile profile) {
        if(profile==null||!profile.sendMetadata()||!profile.sendPreview()||!profile.tools().containsAll(Set.of(
                SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS,SyntheticTool.PREVIEW_QUERY,SyntheticTool.GET_JOB_STATUS)))throw fail(Code.AUTHORIZATION);
    }
    private void previewBinding(CatalogGrant grant,CatalogPreview.HostBinding binding) {
        grant.previewAllowed();if(binding==null||!hostCurrent(binding))throw fail(Code.CHANGED);previewProfile(binding.profile);
        var saved=grant.previewBinding;
        if(saved!=null&&(saved!=binding||saved.session!=binding.session||saved.revision!=binding.revision||saved.generation!=binding.generation))throw fail(Code.CHANGED);
    }
    private CatalogPreview.Prepared preparePreview(CatalogGrant grant,List<String> selectedIds,String label,String version,CatalogPreview.HostBinding binding) {
        try {
            synchronized(admission){previewBinding(grant,binding);if(grant.previewPending||grant.semantics.get()!=DRAFT)throw fail(Code.CHANGED);
                grant.previewBinding=binding;grant.previewPending=true;}
            if(selectedIds==null||selectedIds.size()!=1)throw fail(Code.ARGUMENTS);
            var directory=grant.snapshot.get();if(directory==null||directory==REVOKED)throw fail(Code.AUTHORIZATION);
            var selected=selection(directory,selectedIds);
            if(directory.objects().stream().filter(object->object.id().equals(selected.getFirst())).anyMatch(object->object.kind()!=TableInfo.Kind.TABLE))throw fail(Code.UNSUPPORTED_PREVIEW);
            var ids=prepareObjects(grant,selected,label,version,binding.profile);
            synchronized(admission){previewBinding(grant,binding);if(activeJob.get()!=null)throw fail(Code.BUSY);
                var state=grant.semantics.get();var structures=grant.structures.get();
                for(String id:ids)if(!"TABLE".equals(BoundSemantics.field(structures.descriptions().get(id).row(),"kind").string()))throw fail(Code.UNSUPPORTED_PREVIEW);
                var objects=StrictJson.array(ids.stream().map(id->structures.descriptions().get(id).row()).toList());
                var prepared=new CatalogPreview.Prepared(grant,binding,state,structures,ids,objects);grant.previewDraft=prepared;return prepared;
            }
        }catch(RuntimeException failed){grant.close();throw failed;}
    }
    private void checkPrepared(CatalogGrant grant,CatalogPreview.Prepared prepared,CatalogPreview.HostBinding binding) {
        previewBinding(grant,binding);
        if(prepared==null||prepared.grant!=grant||prepared.binding!=binding||grant.previewDraft!=prepared||!grant.previewPending
                ||grant.semantics.get()!=prepared.state||grant.structures.get()!=prepared.structures)throw fail(Code.CHANGED);
        if(activeJob.get()!=null)throw fail(Code.BUSY);
    }
    private CatalogPreview.Review reviewPreview(CatalogGrant grant,CatalogPreview.Prepared prepared,CatalogPreview.Draft draft,CatalogPreview.HostBinding binding,BooleanSupplier editCurrent) {
        return reviewPlan(grant,prepared,()->draft==null?null:new PreviewPlans.Plan(UUID.randomUUID().toString(),draft.objectId(),draft.projection(),draft.conditions(),draft.order(),PreviewPlans.Purpose.RAW_ROWS,List.of(),draft.maxRows()),binding,editCurrent);
    }
    private CatalogPreview.Review reviewPlan(CatalogGrant grant,CatalogPreview.Prepared prepared,java.util.function.Supplier<PreviewPlans.Plan> factory,CatalogPreview.HostBinding binding,BooleanSupplier editCurrent) {
        try {
            var nativeIds=new HashMap<String,Long>();long edit;
            synchronized(admission){grant.discardExportReview();grant.previewReview=null;edit=++grant.previewEdit;if(!guardCurrent(editCurrent))throw fail(Code.CHANGED);checkPrepared(grant,prepared,binding);for(var object:grant.snapshot.get().objects())nativeIds.put(object.id(),object.databaseId());}
            var plan=factory.get();
            if(plan==null||!prepared.ids.contains(plan.objectId())||plan.maxRows()>Math.min(grant.budget.maxRows(),binding.profile.budget().maxRows()))throw fail(Code.ARGUMENTS);
            var state=(Preparation)prepared.state;
            var compiled=BoundPreviewPlans.bindReviewed(new PreviewPlans.Snapshot(state.snapshot().provenance,List.of(plan)),grant.target.type(),state.snapshot(),nativeIds);
            beforePreviewInstall.run();
            synchronized(admission){checkPrepared(grant,prepared,binding);if(grant.previewEdit!=edit||!guardCurrent(editCurrent))throw fail(Code.CHANGED);
                var details=AgentStructureSnapshot.json("connection_name",binding.connectionName,"database_type",grant.target.type().name(),
                        "configuration_revision",binding.revision,"consent_generation",binding.generation,"expires_after_seconds",600,
                        "max_rows",Math.min(grant.budget.maxRows(),binding.profile.budget().maxRows()),"max_row_bytes",Math.min(grant.budget.maxRowBytes(),binding.profile.budget().maxRowBytes()),"max_response_bytes",Math.min(grant.budget.maxResponseBytes(),binding.profile.budget().maxResponseBytes()),"run_timeout_ms",Math.min(grant.budget.runTimeoutMs(),binding.profile.budget().runTimeoutMs()),"review",compiled.envelope);
                BoundPreviewPlans.measure(details,262144);
                var review=new CatalogPreview.Review(prepared,compiled,clock.getAsLong(),details,editCurrent);grant.previewReview=review;return review;
            }
        }catch(RuntimeException failed){grant.close();throw failed;}
    }
    private CatalogScope approvePreview(CatalogGrant grant,CatalogPreview.Review review,CatalogPreview.HostBinding binding) {
        synchronized(admission){
            try {
                if(review==null)throw fail(Code.CHANGED);checkPrepared(grant,review.prepared,binding);
                long age=clock.getAsLong()-review.issued;
                if(grant.previewReview!=review||review.consumed||!guardCurrent(review.editCurrent)||age<0||age>=java.util.concurrent.TimeUnit.MINUTES.toNanos(10))throw fail(Code.CHANGED);
                review.consumed=true;grant.previewReview=null;grant.discardExportReview();grant.approvedPreviewEdit=review.editCurrent;
                var state=(Preparation)review.prepared.state;
                if(!grant.semantics.compareAndSet(state,new Preparation(state.snapshot(),review.compiled,true,true)))throw fail(Code.CHANGED);
                grant.previewPending=false;
                var bundle=scopeBundle(grant,review.prepared.ids,binding.profile);grant.previewDraft=null;return bundle;
            }catch(RuntimeException failed){grant.close();throw failed;}
        }
    }

    private static List<String> selection(Snapshot snapshot,List<String> selectedIds) {
        if(selectedIds==null||selectedIds.isEmpty()||selectedIds.size()>20)throw fail(Code.ARGUMENTS);
        var requested=new LinkedHashSet<String>();
        for(String id:selectedIds)if(id==null||!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||!requested.add(id))throw fail(Code.ARGUMENTS);
        var byId=new HashMap<String,ObjectName>();for(var object:snapshot.objects())byId.put(object.id(),object);
        for(String id:selectedIds) {
            var object=byId.get(id);if(object==null)throw fail(Code.AUTHORIZATION);
            if(object.kind()!=TableInfo.Kind.TABLE&&object.kind()!=TableInfo.Kind.VIEW)throw fail(Code.AUTHORIZATION);
        }
        return List.copyOf(selectedIds);
    }

    /** Name-only or type-redacted observations are not a complete object semantic and never install. */
    private static void usableStructure(AgentStructureSnapshot.Description description) {
        var row=description.row();
        if(!"DATABASE_DECLARED".equals(BoundSemantics.field(row,"structure_status").string()))throw fail(Code.INVALID_METADATA);
        var columns=BoundSemantics.field(row,"columns");if(columns.size()<1)throw fail(Code.INVALID_METADATA);
        for(int i=0;i<columns.size();i++) {
            var column=columns.at(i);
            if(!"VISIBLE".equals(BoundSemantics.field(column,"type_visibility").string())
                    || BoundSemantics.field(column,"type").isNull())throw fail(Code.AUTHORIZATION);
            if(!Set.of("BUILTIN","USER_DEFINED","ARRAY","DOMAIN").contains(BoundSemantics.field(column,"type_category").string()))
                throw fail(Code.INVALID_METADATA);
        }
    }

    private BoundSemantics seal(CatalogGrant grant) {
        synchronized(admission) {
            grant.check();if(grant.previewPending)throw fail(Code.AUTHORIZATION);if(activeJob.get()!=null)throw fail(Code.BUSY);var state=grant.semantics.get();
            if(!state.sealed()){var sealed=state.installed()?new Preparation(state.snapshot(),state.preview(),true,true):EMPTY_SEALED;if(!grant.semantics.compareAndSet(state,sealed))throw fail(Code.CHANGED);state=sealed;}
            grant.check();return state.snapshot();
        }
    }
    private void install(CatalogGrant grant,CatalogSemantics.Snapshot snapshot) {
        Preparation state;Structures structures;
        synchronized(admission){grant.allowed();if(activeJob.get()!=null)throw fail(Code.BUSY);state=grant.semantics.get();if(state.installed()||state.sealed())throw fail(Code.CHANGED);structures=grant.structures.get();}
        BoundSemantics candidate=BoundSemantics.bind(snapshot,structures.descriptions());beforeSemanticInstall.run();
        synchronized(admission) {
            grant.allowed();if(activeJob.get()!=null)throw fail(Code.BUSY);
            if(grant.structures.get()!=structures||!grant.semantics.compareAndSet(state,new Preparation(candidate,null,true,false)))throw fail(Code.CHANGED);
            grant.check();
        }
    }
    private void installPreviews(CatalogGrant grant,PreviewPlans.Snapshot snapshot) {
        Preparation state;Structures structures;Snapshot names;var nativeIds=new HashMap<String,Long>();
        synchronized(admission){grant.allowed();if(grant.previewPending||!grant.permissions.readPreview())throw fail(Code.AUTHORIZATION);if(activeJob.get()!=null)throw fail(Code.BUSY);
            state=grant.semantics.get();if(state.sealed()||state.preview()!=null)throw fail(Code.CHANGED);if(state.snapshot()==null)throw fail(Code.AUTHORIZATION);structures=grant.structures.get();names=grant.snapshot.get();
            if(names==null||names==REVOKED)throw fail(Code.AUTHORIZATION);for(var object:names.objects())nativeIds.put(object.id(),object.databaseId());}
        var candidate=BoundPreviewPlans.bind(snapshot,grant.target.type(),state.snapshot(),nativeIds);beforePreviewInstall.run();
        synchronized(admission){grant.allowed();if(grant.previewPending||!grant.permissions.readPreview())throw fail(Code.AUTHORIZATION);if(activeJob.get()!=null)throw fail(Code.BUSY);
            if(grant.structures.get()!=structures||grant.snapshot.get()!=names||!grant.semantics.compareAndSet(state,new Preparation(state.snapshot(),candidate,true,false)))throw fail(Code.CHANGED);grant.check();}
    }
    private static Map<String,Long> nativeIds(CatalogGrant grant, BoundSemantics semantic) {
        var ids = new HashMap<String, Long>();
        for (var object : grant.snapshot.get().objects()) {
            if (semantic.objects.containsKey(object.id())) ids.put(object.id(), object.databaseId());
        }
        return ids;
    }

    private RelationJoin.Counts runRelation(CatalogGrant grant, String relationId, RelationJoin.Review approved) {
        var semantic = requiredSemantics(grant);
        var entry = semantic.relations.get(CatalogSemantics.label(relationId, 128));
        if (entry == null) throw fail(Code.AUTHORIZATION);
        var hostBudget = grant.previewBinding==null ? null : grant.previewBinding.profile.budget();
        int timeout=grant.budget.runTimeoutMs();
        int resultBytes=Math.min(grant.budget.maxRowBytes(),grant.budget.maxResponseBytes());
        if (hostBudget!=null) {
            timeout=Math.min(timeout,hostBudget.runTimeoutMs());
            resultBytes=Math.min(resultBytes,Math.min(hostBudget.maxRowBytes(),hostBudget.maxResponseBytes()));
        }
        var job = new Job(grant, () -> {}, () -> approved != null && grant.joinReview.get() != approved,timeout);
        synchronized (admission) {
            grant.allowed();
            if (approved != null) {
                grant.previewAllowed();
                if (approved.used || grant.joinReview.get() != approved) throw fail(Code.AUTHORIZATION);
            }
            if (!activeJob.compareAndSet(null, job)) throw fail(Code.BUSY);
            if (approved != null) approved.used = true;
        }
        RelationJoin.Counts counts = null;
        try {
            try {
                job.start();
                job.check();
                var connection = RelationPreflight.openChecked(job, grant.target, semantic, entry.row(), nativeIds(grant,semantic),
                        grant.schema, observationClock, grant::invalidateIntent, approved);
                if (approved != null) {
                    counts = RelationJoin.execute(job, connection, approved);
                    counts.checkBudget(resultBytes);
                }
            } finally {
                try { job.closePreviewResources(); } finally { job.finish(); }
            }
            job.check();
            grant.allowed();
            if (approved != null) {
                grant.previewAllowed();
                if (!grant.joinReview.compareAndSet(approved,null)) throw fail(Code.CANCELLED);
            }
            return counts;
        } catch (Failure safe) {
            throw safe;
        } catch (SQLException | RuntimeException failed) {
            throw fail(job.failureCode());
        } finally {
            if (approved != null) grant.joinReview.compareAndSet(approved,null);
            job.releaseSlot();
        }
    }

    private ToolOutput preview(CatalogGrant grant,HostTools.Invocation invocation) {
        invocation.requireAuthority(grant.authority);grant.previewAllowed();if(!invocation.binding().equals(grant.binding))throw fail(Code.AUTHORIZATION);
        var preparation=grant.semantics.get();var plans=preparation.preview();String id=invocation.call().arguments().field("query_id").orElseThrow().string();var plan=plans==null?null:plans.plans.get(id);grant.check();if(plan==null)throw fail(Code.AUTHORIZATION);
        int cap=Math.min(plan.plan().maxRows(),Math.min(grant.budget.maxRows(),invocation.remainingRows()));int rowBytes=Math.min(grant.budget.maxRowBytes(),invocation.remainingRowBytes());
        int envelope=Math.min(grant.budget.maxResponseBytes(),Math.min(invocation.maxEnvelopeBytes(),invocation.remainingHistoryBytes()));if(cap<1||rowBytes<2||envelope<1)throw fail(Code.RESULT_LIMIT);
        var job=new Job(grant,invocation::checkCurrent,invocation::cancelled);PreviewResults.Reservation reservation;
        synchronized(admission){grant.previewAllowed();if(!activeJob.compareAndSet(null,job))throw fail(Code.BUSY);}
        boolean handed=false;
        try {
            reservation=grant.previewResults.reserve(invocation.runId(),invocation.configurationRevision(),plan.fingerprint(),envelope);invocation.stagePublication(reservation);
            // Before JDBC, refuse even an empty complete provenance envelope that cannot fit.
            var header=previewOutput(grant,preparation,plan,reservation.handle,List.of(),false,"ENVELOPE_BYTES",Instant.parse("2000-01-01T00:00:00.000000001Z"));
            try{HostTools.outputEnvelope(header).utf8(reservation.envelopeCap);}catch(RuntimeException limited){throw fail(Code.RESULT_LIMIT);}
            var observed=new AtomicReference<Instant>();ToolOutput output;
            try {
                job.check();job.start();job.check();
                output=PreviewJdbcReader.execute(job,grant.target,plan,cap,rowBytes,reservation.envelopeCap,(rows,complete,reason)->{
                    observed.compareAndSet(null,Objects.requireNonNull(observationClock.get()));return previewOutput(grant,preparation,plan,reservation.handle,rows,complete,reason,observed.get());
                },grant::invalidateIntent);
            }catch(Failure|RuntimeFailure safe){throw safe;}
            catch(SQLException|RuntimeException invalid){throw fail(job.failureCode());}
            finally{try{job.closePreviewResources();}catch(SQLException failed){throw fail(job.failureCode());}finally{job.finish();}}
            beforePublication.run();job.check();grant.previewAllowed();reservation.stage(output);job.check();handed=true;return output;
        }finally{if(!handed)invocation.rejectHostPublication();job.releaseSlot();}
    }
    private ToolOutput previewOutput(CatalogGrant grant,Preparation preparation,BoundPreviewPlans.Approved plan,String handle,List<StrictJson.Value> rows,boolean complete,String reason,Instant observed) {
        var columns=plan.projection().stream().map(column->AgentStructureSnapshot.json("column_id",column.id(),"name",column.name(),"type",BoundSemantics.field(column.observed(),"type"),"value_kind",column.type().kind().name())).toList();
        var payload=AgentStructureSnapshot.json("query_id",plan.plan().queryId(),"result_ref",handle,"plan_fingerprint",plan.fingerprint(),"purpose",plan.plan().purpose().name(),
                "object_id",plan.plan().objectId(),"structure_observation_id",plan.observationId(),"semantic_snapshot_identity",preparation.snapshot().identity,
                "plan_source",BoundSemantics.source(preparation.preview().provenance),"query_observed_at",observed.toString(),"observation_boundary","SINGLE_QUERY_IN_READ_ONLY_TRANSACTION",
                "columns",StrictJson.array(columns),"retained_rows",rows.size(),"total_rows",complete?rows.size():null,"complete",complete,"truncated",!complete,"truncated_reason",reason);
        if(plan.plan().aggregate()!=null){var fields=new LinkedHashMap<String,StrictJson.Value>();for(String name:payload.fieldNames())fields.put(name,BoundSemantics.field(payload,name));fields.put("aggregate_policy",BoundAggregate.description(plan.plan().aggregate()));fields.put("aggregate_result_complete",BoundSemantics.field(AgentStructureSnapshot.json("value",complete),"value"));payload=StrictJson.object(fields);}
        return new ToolOutput(new Source(grant.binding.scope(),grant.binding.revision(),observed,Sensitivity.PREVIEW,complete?Completeness.COMPLETE:Completeness.TRUNCATED),FactStatus.SUCCESS,payload,rows,Set.of(handle));
    }
    private ToolOutput previewStatus(CatalogGrant grant,HostTools.Invocation invocation) {
        invocation.requireAuthority(grant.authority);grant.previewAllowed();if(!invocation.binding().equals(grant.binding))throw fail(Code.AUTHORIZATION);
        String handle=invocation.call().arguments().field("job_id").orElseThrow().string();
        return memory(grant,invocation::checkCurrent,invocation::cancelled,job->{
            job.check();grant.previewAllowed();var result=grant.previewResults.result(handle,invocation.runId(),invocation.configurationRevision());var payload=result.payload();
            var status=AgentStructureSnapshot.json("result_ref",handle,"query_id",BoundSemantics.field(payload,"query_id"),"state","SETTLED","complete",BoundSemantics.field(payload,"complete"),"truncated",BoundSemantics.field(payload,"truncated"),
                    "retained_rows",BoundSemantics.field(payload,"retained_rows"),"total_rows",BoundSemantics.field(payload,"total_rows"),"truncated_reason",BoundSemantics.field(payload,"truncated_reason"),
                    "query_observed_at",BoundSemantics.field(payload,"query_observed_at"),"structure_observation_id",BoundSemantics.field(payload,"structure_observation_id"),"observation_boundary",BoundSemantics.field(payload,"observation_boundary"));
            if(payload.field("aggregate_policy").isPresent()) {
                var fields=new LinkedHashMap<String,StrictJson.Value>();for(String name:status.fieldNames())fields.put(name,BoundSemantics.field(status,name));
                fields.put("aggregate_policy",BoundSemantics.field(payload,"aggregate_policy"));status=StrictJson.object(fields);
            }
            var output=new ToolOutput(result.source(),FactStatus.SUCCESS,status,List.of());job.check();HostTools.outputEnvelope(output).utf8(Math.min(grant.budget.maxResponseBytes(),Math.min(invocation.maxEnvelopeBytes(),invocation.remainingHistoryBytes())));return output;
        });
    }
    @FunctionalInterface private interface MemoryWork {ToolOutput execute(Job job);}
    private ToolOutput memory(CatalogGrant grant,Runnable check,BooleanSupplier cancelled,MemoryWork work) {
        var job=new Job(grant,check,cancelled);
        synchronized(admission){grant.allowed();if(!activeJob.compareAndSet(null,job))throw fail(Code.BUSY);}
        try {
            ToolOutput output;
            try{job.check();job.start();job.check();output=work.execute(job);job.check();}
            catch(Failure|RuntimeFailure safe){throw safe;}
            catch(RuntimeException invalid){throw fail(Code.INVALID_METADATA);}
            finally{job.finish();}
            beforePublication.run();job.check();return output;
        }finally{job.releaseSlot();}
    }
    private record ProposalVerdict(CatalogPreview.Proposal proposal,Code reason,String field,Instant observedAt) {}
    private ToolOutput proposePreview(CatalogGrant grant,HostTools.Invocation invocation) {
        StrictJson.Value draft=invocation.call().arguments().field("draft").orElseThrow();
        return memory(grant,invocation::checkCurrent,invocation::cancelled,job->{
            var semantic=requiredSemantics(grant);var verdict=validateProposal(grant,semantic,draft);
            var source=new Source(grant.binding.scope(),grant.binding.revision(),verdict.observedAt(),Sensitivity.METADATA,Completeness.COMPLETE);
            if(verdict.proposal()==null) {
                var output=new ToolOutput(source,FactStatus.SUCCESS,AgentStructureSnapshot.json("accepted",false,"reason",verdict.reason().name(),"field",verdict.field(),
                        "notice","Draft rejected; correct it from the host context or ask the user. Nothing was approved or executed."),List.of());
                outputBudget(grant,output,SyntheticTool.PROPOSE_PREVIEW,invocation.remainingRows(),invocation.remainingRowBytes());return output;
            }
            var proposal=verdict.proposal();
            var conditions=new ArrayList<StrictJson.Value>();
            for(var condition:proposal.conditions())conditions.add(AgentStructureSnapshot.json("column_name",condition.columnName(),"operator",condition.operator().name()));
            var order=new ArrayList<StrictJson.Value>();
            for(var sort:proposal.order())order.add(AgentStructureSnapshot.json("column_name",sort.columnName(),"direction",sort.direction().name()));
            var output=new ToolOutput(source,FactStatus.SUCCESS,AgentStructureSnapshot.json("accepted",true,"proposal_id",proposal.proposalId(),"status","PENDING_USER_REVIEW",
                    "object_id",draft.field("object_id").orElseThrow().string(),"object_name",proposal.objectName(),
                    "projection",BoundSemantics.strings(proposal.projection()),"conditions",StrictJson.array(conditions),"order",StrictJson.array(order),
                    "max_rows",proposal.maxRows(),"bindings_sent",false,
                    "notice","Host-validated draft only; the user must review and approve it in the host preview dialog. You cannot approve or execute it; do not claim it is approved."),List.of());
            outputBudget(grant,output,SyntheticTool.PROPOSE_PREVIEW,invocation.remainingRows(),invocation.remainingRowBytes());
            job.check();invocation.stagePublication(new HostTools.Publication() {
                @Override public boolean afterSuccessfulSettlement(){return true;}
                @Override public void accept(){
                    if(grant.current()){
                        grant.previewProposal.set(proposal);
                        if(!grant.current())discard();
                    }
                }
                @Override public void discard(){grant.previewProposal.compareAndSet(proposal,null);}
            });
            return output;
        });
    }
    private ProposalVerdict validateProposal(CatalogGrant grant,BoundSemantics semantic,StrictJson.Value draft) {
        var observedAt=observationClock.get();var objectId=draft.field("object_id").orElseThrow().string();
        var object=semantic.objects.get(objectId);
        if(object==null)return new ProposalVerdict(null,Code.AUTHORIZATION,"object_id",observedAt);
        var row=object.row();
        if(!"TABLE".equals(BoundSemantics.field(row,"kind").string()))return new ProposalVerdict(null,Code.UNSUPPORTED_PREVIEW,"object_id",observedAt);
        var columns=new LinkedHashMap<String,StrictJson.Value>();var raw=BoundSemantics.field(row,"columns");
        for(int i=0;i<raw.size();i++){var column=raw.at(i);columns.put(BoundSemantics.field(column,"column_id").string(),column);}
        var names=new ArrayList<String>();var projection=draft.field("projection").orElseThrow();
        for(int i=0;i<projection.size();i++) {
            var column=columns.get(projection.at(i).string());String pointer="projection["+i+"]";
            if(column==null)return new ProposalVerdict(null,Code.AUTHORIZATION,pointer,observedAt);
            try{PreviewType.column(grant.target.type(),column);}catch(Failure unsupported){return new ProposalVerdict(null,Code.UNSUPPORTED_PREVIEW,pointer,observedAt);}
            names.add(BoundSemantics.field(column,"name").string());
        }
        var conditions=new ArrayList<CatalogPreview.Proposal.Condition>();var draftConditions=draft.field("conditions").orElse(null);
        if(draftConditions!=null)for(int i=0;i<draftConditions.size();i++) {
            var item=draftConditions.at(i);var column=columns.get(item.field("column_id").orElseThrow().string());String pointer="conditions["+i+"]";
            if(column==null)return new ProposalVerdict(null,Code.AUTHORIZATION,pointer+".column_id",observedAt);
            PreviewType type;try{type=PreviewType.column(grant.target.type(),column);}catch(Failure unsupported){return new ProposalVerdict(null,Code.UNSUPPORTED_PREVIEW,pointer+".column_id",observedAt);}
            var operator=PreviewPlans.Operator.valueOf(item.field("operator").orElseThrow().string());var value=item.field("value").orElse(null);
            if(value==null){conditions.add(new CatalogPreview.Proposal.Condition(BoundSemantics.field(column,"name").string(),operator,null));continue;}
            if(type.kind()==PreviewType.Kind.BOOLEAN&&operator!=PreviewPlans.Operator.EQ&&operator!=PreviewPlans.Operator.NE)return new ProposalVerdict(null,Code.UNSUPPORTED_PREVIEW,pointer+".operator",observedAt);
            PreviewPlans.Value parsed;try{parsed=CatalogPreview.parseValue(grant.target.type(),column,value.string());}catch(Failure invalid){return new ProposalVerdict(null,Code.ARGUMENTS,pointer+".value",observedAt);}
            conditions.add(new CatalogPreview.Proposal.Condition(BoundSemantics.field(column,"name").string(),operator,type.binding(parsed).field("value").orElseThrow().string()));
        }
        var order=new ArrayList<CatalogPreview.Proposal.Sort>();var draftOrder=draft.field("order").orElse(null);
        if(draftOrder!=null)for(int i=0;i<draftOrder.size();i++) {
            var item=draftOrder.at(i);var column=columns.get(item.field("column_id").orElseThrow().string());String pointer="order["+i+"]";
            if(column==null)return new ProposalVerdict(null,Code.AUTHORIZATION,pointer+".column_id",observedAt);
            try{PreviewType.column(grant.target.type(),column);}catch(Failure unsupported){return new ProposalVerdict(null,Code.UNSUPPORTED_PREVIEW,pointer+".column_id",observedAt);}
            order.add(new CatalogPreview.Proposal.Sort(BoundSemantics.field(column,"name").string(),PreviewPlans.Direction.valueOf(item.field("direction").orElseThrow().string())));
        }
        int maxRows=draft.field("max_rows").orElseThrow().integer().intValueExact();
        if(maxRows>grant.budget.maxRows())return new ProposalVerdict(null,Code.ARGUMENTS,"max_rows",observedAt);
        return new ProposalVerdict(new CatalogPreview.Proposal(UUID.randomUUID().toString(),BoundSemantics.field(row,"schema").string(),BoundSemantics.field(row,"name").string(),
                BoundSemantics.field(row,"observation_id").string(),names,conditions,order,maxRows,grant.binding,object.observedAt()),null,null,observedAt);
    }
    private BoundSemantics requiredSemantics(CatalogGrant grant) {
        grant.allowed();var value=grant.semantics.get().snapshot();if(value==null)throw fail(Code.AUTHORIZATION);return value;
    }
    private ToolOutput fields(CatalogGrant grant,String query,List<String> objectIds,int limit,Runnable check,BooleanSupplier cancelled,int remainingRows,int remainingBytes) {
        var semantic=requiredSemantics(grant);text(query,256,Code.ARGUMENTS);if(query.isBlank()||limit<1||limit>200||objectIds==null||objectIds.isEmpty()||objectIds.size()>20)throw fail(Code.ARGUMENTS);
        var unique=new HashSet<String>();var selected=new ArrayList<AgentStructureSnapshot.Description>();
        for(String id:objectIds){if(id==null||!unique.add(id)||!semantic.objects.containsKey(id))throw fail(Code.AUTHORIZATION);selected.add(semantic.objects.get(id));}
        selected.sort(Comparator.comparing(object->BoundSemantics.field(object.row(),"name").string()));
        Instant originalObserved=selected.stream().map(AgentStructureSnapshot.Description::observedAt).max(Comparator.naturalOrder()).orElseThrow();
        return memory(grant,check,cancelled,job->{
            var rows=new ArrayList<StrictJson.Value>();String term=query.toLowerCase(Locale.ROOT);boolean truncated=false;int used=2;
            outer:for(var object:selected) {
                var columns=BoundSemantics.field(object.row(),"columns");
                for(int i=0;i<columns.size();i++) {
                    job.check();var column=columns.at(i);String name=BoundSemantics.field(column,"name").string();var comment=BoundSemantics.field(column,"comment");
                    var matches=new ArrayList<String>();if(name.toLowerCase(Locale.ROOT).contains(term))matches.add("NAME");if(!comment.isNull()&&comment.string().toLowerCase(Locale.ROOT).contains(term))matches.add("COMMENT");if(matches.isEmpty())continue;
                    var row=AgentStructureSnapshot.json("object_id",BoundSemantics.field(object.row(),"object_id"),"schema",grant.schema,
                            "object_name",BoundSemantics.field(object.row(),"name"),"column_id",BoundSemantics.field(column,"column_id"),"column_name",name,
                            "comment",comment,"comment_complete",true,"matched_fields",BoundSemantics.strings(matches),"observation_id",BoundSemantics.field(object.row(),"observation_id"),
                            "observed_at",object.observedAt().toString(),"observation_boundary","PER_OBJECT_STATEMENT");
                    int extra=row.utf8(1048576).length+(rows.isEmpty()?0:1);
                    if(rows.size()>=Math.min(limit,Math.min(remainingRows,grant.budget.maxRows()))||extra>Math.min(remainingBytes,grant.budget.maxRowBytes())-used){truncated=true;break outer;}
                    used+=extra;rows.add(row);
                }
            }
            for(;;) {
                job.check();
                var output=new ToolOutput(new Source(grant.binding.scope(),grant.binding.revision(),originalObserved,Sensitivity.METADATA,truncated?Completeness.TRUNCATED:Completeness.COMPLETE),FactStatus.SUCCESS,
                        AgentStructureSnapshot.json("domain","FIELDS","snapshot_identity",semantic.identity,"selection_boundary","HOST_SELECTION_REQUESTED_SUBSET",
                                "notice",truncated?"Matching cached fields limited by the granted budget":"Visible matching cached fields within the requested host selection; absence outside that subset is not proven"),rows);
                try{outputBudget(grant,output,SyntheticTool.SEARCH_CATALOG,remainingRows,remainingBytes);return output;}
                catch(Failure limited){if(rows.isEmpty())throw limited;rows.removeLast();truncated=true;}
            }
        });
    }
    private ToolOutput metricDefinition(CatalogGrant grant,String key,Runnable check,BooleanSupplier cancelled,int remainingRows,int remainingBytes) {
        var semantic=requiredSemantics(grant);CatalogSemantics.label(key,128);
        return memory(grant,check,cancelled,job->{
            var metric=semantic.lookup.get(key);var rows=new ArrayList<StrictJson.Value>();boolean usable=metric!=null&&metric.usable();
            Instant observed=metric==null?semantic.provenance.observedAt():metric.observedAt();
            List<String> missing=metric==null?List.of("metric_definition","statistical_grain","time_basis_payment_shipping_collection","inclusion_refund_reversal_rules"):metric.missing();
            if(metric!=null){rows.add(metric.row());for(String id:metric.relationIds()){job.check();var relation=semantic.relations.get(id);if(relation!=null){rows.add(relation.row());if(relation.observedAt().isAfter(observed))observed=relation.observedAt();}}}
            var output=new ToolOutput(new Source(grant.binding.scope(),grant.binding.revision(),observed,Sensitivity.METADATA,usable?Completeness.COMPLETE:Completeness.UNKNOWN),
                    usable?FactStatus.SUCCESS:FactStatus.NEEDS_CLARIFICATION,
                    AgentStructureSnapshot.json("snapshot_identity",semantic.identity,"source",BoundSemantics.source(semantic.provenance),"metric_key",key,
                            "missing",BoundSemantics.strings(missing),"notice",usable?"Host-confirmed descriptive definition; no SQL or data-quality proof":"Confirm the missing definition, statistical grain, payment/shipping/collection time basis and inclusion/refund/reversal rules; no default business meaning was assumed"),rows);
            outputBudget(grant,output,SyntheticTool.GET_METRIC_DEFINITION,remainingRows,remainingBytes);return output;
        });
    }
    private void outputBudget(CatalogGrant grant,ToolOutput output,SyntheticTool tool,int remainingRows,int remainingBytes) {
        try {
            if(output.rows().size()>Math.min(remainingRows,grant.budget.maxRows()))throw fail(Code.RESULT_LIMIT);
            StrictJson.array(output.rows()).utf8(Math.min(remainingBytes,grant.budget.maxRowBytes()));
            HostTools.checkOutputBudget(output,grant.binding,new AgentProfile("semantic-grant",Set.of(tool),true,false,grant.budget.runtimeBudget()),tool);
        }catch(RuntimeException limited){throw fail(Code.RESULT_LIMIT);}
    }

    private ToolOutput search(CatalogGrant grant,String query,int limit,Runnable externalCheck,
                              BooleanSupplier cancelled,int remainingRows,int remainingBytes) {
        grant.allowed();text(query,256,Code.ARGUMENTS);
        if(query.isBlank()||limit<1||limit>200)throw fail(Code.ARGUMENTS);
        var job=new Job(grant,externalCheck,cancelled);
        synchronized(admission) {
            grant.allowed();if(closed)throw fail(Code.CHANGED);
            if(!activeJob.compareAndSet(null,job))throw fail(Code.BUSY);
        }
        ToolOutput output;Snapshot loaded=null;
        try {
        try {
            job.check();job.start();job.check();
            Snapshot snapshot=grant.snapshot.get();
            if(snapshot==null) {
                snapshot=load(job);loaded=snapshot;job.check();
            }
            output=matches(grant,snapshot,query,Math.min(limit,Math.min(grant.budget.maxRows(),remainingRows)),
                    Math.min(grant.budget.maxRowBytes(),remainingBytes));job.check();
        } catch(Failure|RuntimeFailure safe) { grant.forgetSnapshot();throw safe; }
        catch(Exception invalid) { grant.forgetSnapshot();throw fail(job.failureCode()); }
        finally { job.finish();if(job.cancelled.get()||!grant.current())grant.forgetSnapshot(); }
        // Last publication fence after JDBC close and cancellation helpers actually ended.
        try{beforePublication.run();job.check();if(loaded!=null&&!grant.snapshot.compareAndSet(null,loaded))throw fail(Code.CHANGED);job.check();return output;}
        catch(RuntimeException failed){if(loaded!=null)grant.snapshot.compareAndSet(loaded,null);grant.forgetSnapshot();throw failed;}
        }finally{job.releaseSlot();}
    }

    private Snapshot load(Job job) throws SQLException {
        // Canonical identity encoding: schema UTF-8 with a 4-byte length prefix once, then
        // each name UTF-8 with a 4-byte length prefix and a one-byte TABLE/VIEW discriminator.
        var objects=new ArrayList<ObjectName>();var seen=new HashMap<String,Long>();var identities=new HashMap<Long,String>();
        var bytes=new int[]{4+job.grant.schema.getBytes(java.nio.charset.StandardCharsets.UTF_8).length};var read=new int[]{0};
        job.check();
        Connection connection=job.grant.target.openDedicated();
        try {
            job.check();
            job.grant.target.readAgentObjectNames(connection,job.grant.schema,MAX_OBJECTS+1,job.control,job::check,object->{
                job.check();
                if(read[0]++==MAX_OBJECTS)throw fail(Code.DIRECTORY_LIMIT);
                if(object==null||!job.grant.schema.equals(object.schema())||object.kind()==null)throw fail(Code.INVALID_METADATA);
                identity(object.name());
                if(object.databaseId()<1){job.grant.close();throw fail(Code.CHANGED);}
                int extra=5+object.name().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
                if(extra>MAX_IDENTITY_BYTES-bytes[0])throw fail(Code.DIRECTORY_LIMIT);
                bytes[0]+=extra; // Charge every received row, even duplicates, before retention.
                String key=object.kind().name()+"\u0000"+object.name();
                String existingIdentity=identities.putIfAbsent(object.databaseId(),key);
                if(existingIdentity!=null&&!existingIdentity.equals(key)){job.grant.close();throw fail(Code.CHANGED);}
                Long old=seen.putIfAbsent(key,object.databaseId());
                if(old!=null&&old.longValue()!=object.databaseId()){job.grant.close();throw fail(Code.CHANGED);}
                if(old==null) {
                    String id=UUID.randomUUID().toString();
                    objects.add(new ObjectName(id,object.name(),object.kind(),object.databaseId(),row(id,job.grant.schema,object.name(),object.kind())));
                }
            });job.check();
        } finally { job.closeConnection(connection); }
        job.check();objects.sort(Comparator.comparing(ObjectName::name).thenComparing(o->o.kind().name()));
        return new Snapshot(List.copyOf(objects),Instant.now());
    }

    private static StrictJson.Value row(String id,String schema,String name,TableInfo.Kind kind) {
        return StrictJson.object(Map.of("object_id",StrictJson.text(id),"schema",StrictJson.text(schema),"name",StrictJson.text(name),"kind",StrictJson.text(kind.name())));
    }
    private ToolOutput describe(CatalogGrant grant,List<String> objectIds,Runnable externalCheck,BooleanSupplier cancelled,int remainingRows,int remainingBytes) {
        grant.allowed();
        if(objectIds==null||objectIds.isEmpty()||objectIds.size()>20)throw fail(Code.ARGUMENTS);
        var names=grant.snapshot.get();if(names==null||names==REVOKED)throw fail(Code.AUTHORIZATION);
        var selected=new ArrayList<ObjectName>();var unique=new HashSet<String>();
        for(String id:objectIds) {
            if(id==null||!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")||!unique.add(id))throw fail(Code.AUTHORIZATION);
            selected.add(names.objects().stream().filter(object->object.id().equals(id)).findFirst().orElseThrow(()->fail(Code.AUTHORIZATION)));
        }
        var job=new Job(grant,externalCheck,cancelled);
        synchronized(admission){grant.allowed();if(!activeJob.compareAndSet(null,job))throw fail(Code.BUSY);}
        Structures previous=grant.structures.get(),candidate=null;ToolOutput output;
        try {
        try {
            job.check();job.start();job.check();
            var descriptions=new LinkedHashMap<>(previous.descriptions());int bytes=previous.bytes();
            long fresh=selected.stream().filter(object->!descriptions.containsKey(object.id())).count();
            if(descriptions.size()+fresh>20)throw fail(Code.STRUCTURE_LIMIT);
            if(fresh>0) {
                var targets=new HashMap<String,AgentStructureSnapshot.Target>();
                for(var object:names.objects())if(object.kind()==TableInfo.Kind.TABLE)targets.put(object.name(),new AgentStructureSnapshot.Target(object.id(),object.databaseId()));
                job.check();Connection connection=grant.target.openDedicated();
                try {
                    job.check();
                    for(var object:selected)if(!descriptions.containsKey(object.id())) {
                        job.check();var builder=new AgentStructureSnapshot(object.id(),grant.schema,object.name(),object.kind(),object.databaseId(),targets,grant::close,grant.target.type()==com.datacube.spi.model.DbType.POSTGRESQL,observationClock);
                        grant.target.readObjectStructure(connection,new com.datacube.spi.model.TableRef(grant.schema,object.name()),AgentStructureSnapshot.MAX_ROWS+1,job.control,job::check,builder::accept);
                        job.check();var description=builder.finish();if(description.bytes()>1048576-bytes)throw fail(Code.STRUCTURE_LIMIT);
                        bytes+=description.bytes();descriptions.put(object.id(),description);
                    }
                }finally{job.closeConnection(connection);}
            }
            job.check();candidate=new Structures(Map.copyOf(descriptions),bytes);
            if(selected.size()>Math.min(remainingRows,grant.budget.maxRows()))throw fail(Code.RESULT_LIMIT);
            var rows=selected.stream().map(object->descriptions.get(object.id()).row()).toList();
            Instant observed=selected.stream().map(object->descriptions.get(object.id()).observedAt()).max(Comparator.naturalOrder()).orElseThrow();
            output=new ToolOutput(new Source(grant.binding.scope(),grant.binding.revision(),observed,Sensitivity.METADATA,Completeness.COMPLETE),FactStatus.SUCCESS,
                    AgentStructureSnapshot.json("connection",grant.connectionRef,"schema",grant.schema,"observation_boundary","PER_OBJECT_STATEMENT",
                            "notice","Complete requested visible structures; database declarations do not confirm business relationships or cross-object consistency"),rows);
            var profile=new AgentProfile("structure-grant",Set.of(SyntheticTool.DESCRIBE_OBJECTS),true,false,grant.budget.runtimeBudget());
            try {
                if(StrictJson.array(rows).utf8(Math.min(remainingBytes,grant.budget.maxRowBytes())).length>remainingBytes)throw fail(Code.RESULT_LIMIT);
                HostTools.checkOutputBudget(output,grant.binding,profile,SyntheticTool.DESCRIBE_OBJECTS);
            }catch(RuntimeException limited){throw fail(Code.RESULT_LIMIT);}
            job.check();
        }catch(Failure|RuntimeFailure safe){throw safe;}
        catch(Exception invalid){throw fail(job.failureCode());}
        finally{job.finish();}
        boolean installed=false;
        try {
            beforePublication.run();job.check();if(!grant.structures.compareAndSet(previous,candidate))throw fail(Code.CHANGED);installed=true;job.check();return output;
        }catch(RuntimeException failed){if(installed)grant.structures.compareAndSet(candidate,previous);throw failed;}
        }finally{job.releaseSlot();}
    }
    private ToolOutput matches(CatalogGrant grant,Snapshot snapshot,String query,int limit,int byteLimit) {
        String term=query.toLowerCase(Locale.ROOT);var rows=new ArrayList<StrictJson.Value>();int used=2;boolean truncated=false;
        for(ObjectName object:snapshot.objects()) {
            if(!object.name().toLowerCase(Locale.ROOT).contains(term))continue;
            int length=object.row().utf8(MAX_IDENTITY_BYTES).length,extra=length+(rows.isEmpty()?0:1);
            if(rows.size()>=limit||extra>byteLimit-used){truncated=true;break;}
            rows.add(object.row());used+=extra;
        }
        var profile=new AgentProfile("catalog-grant",Set.of(SyntheticTool.SEARCH_CATALOG),true,false,grant.budget.runtimeBudget());
        for(;;) {
            var payload=StrictJson.object(Map.of("connection",StrictJson.text(grant.connectionRef),
                    "schema",StrictJson.text(grant.schema),"visibility",StrictJson.text("CURRENT_ACCOUNT_VISIBLE"),
                    "notice",StrictJson.text(truncated?"Matching names limited by the granted budget":
                            rows.isEmpty()?"No visible matching names returned; absence is not proven":"Visible names from one observed catalog snapshot")));
            var output=new ToolOutput(new Source(grant.binding.scope(),grant.binding.revision(),snapshot.observedAt(),Sensitivity.METADATA,
                    truncated?Completeness.TRUNCATED:Completeness.COMPLETE),FactStatus.SUCCESS,payload,rows);
            try { HostTools.checkOutputBudget(output,grant.binding,profile,SyntheticTool.SEARCH_CATALOG);return output; }
            catch(RuntimeFailure limited) {
                if(limited.code()!=RuntimeFailure.Code.ENVELOPE_LIMIT||rows.isEmpty())throw fail(Code.RESULT_LIMIT);
                rows.removeLast();truncated=true;
            }
        }
    }

    private final class Job implements PreviewJdbcReader.Owner {
        final CatalogGrant grant;final Runnable externalCheck;final BooleanSupplier externalCancelled;
        final Thread owner=Thread.currentThread();final SqlExecutionControl control=new SqlExecutionControl();
        final AtomicBoolean cancelled=new AtomicBoolean();volatile boolean workEnded;
        final long deadline;volatile boolean timedOut,cleanupOnlyCancellation;
        final AtomicLong cleanupRetries=new AtomicLong();
        private final ArrayList<PreviewLease> previewLeases=new ArrayList<>();
        private final class PreviewLease implements PreviewJdbcReader.Resource {
            final PreviewJdbcReader.Close action;final PreviewJdbcReader.Closed probe;boolean released;
            PreviewLease(PreviewJdbcReader.Close action,PreviewJdbcReader.Closed probe){this.action=action;this.probe=probe;}
        }
        volatile Thread watcher,canceller;
        Job(CatalogGrant grant,Runnable externalCheck,BooleanSupplier externalCancelled) {
            this(grant,externalCheck,externalCancelled,grant.budget.runTimeoutMs());
        }
        Job(CatalogGrant grant,Runnable externalCheck,BooleanSupplier externalCancelled,int timeoutMs) {
            this.grant=grant;this.externalCheck=externalCheck;this.externalCancelled=externalCancelled;
            deadline=clock.getAsLong()+java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        }
        void requestCancel() { cancelled.set(true);control.requestCancellation(); }
        Code failureCode() {
            if(timedOut)return Code.TIMEOUT;if(!grant.current())return Code.CHANGED;
            return externalCancelled.getAsBoolean()||owner.isInterrupted()||cancelled.get()&&!cleanupOnlyCancellation?Code.CANCELLED:Code.READ_FAILED;
        }
        public void check() {
            externalCheck.run();
            if(clock.getAsLong()>=deadline){timedOut=true;requestCancel();throw fail(Code.TIMEOUT);}
            if(!grant.current()){requestCancel();throw fail(Code.CHANGED);}
            if(cancelled.get()||externalCancelled.getAsBoolean()||owner.isInterrupted()) {
                requestCancel();throw fail(timedOut?Code.TIMEOUT:Code.CANCELLED);
            }
        }
        public SqlExecutionControl control(){return control;}
        public PreviewJdbcReader.Resource own(PreviewJdbcReader.Close action,PreviewJdbcReader.Closed probe) {
            if(previewLeases.size()>=5)throw fail(Code.RESULT_LIMIT);var lease=new PreviewLease(action,probe);previewLeases.add(lease);return lease;
        }
        public void close(PreviewJdbcReader.Resource resource)throws SQLException {
            var lease=(PreviewLease)resource;if(lease.released)return;SQLException failure=null;
            try{lease.action.run();lease.released=true;}catch(Exception invalid){failure=new SQLException("Preview resource release failed");}
            if(!lease.released) {
                cleanupOnlyCancellation=!cancelled.get();long observed=cleanupRetries.get();boolean interrupted=Thread.interrupted();
                try{while(!released(lease)){requestCancel();while(cleanupRetries.get()==observed){interrupted|=Thread.interrupted();LockSupport.parkNanos(10_000_000);}observed=cleanupRetries.get();try{lease.action.run();lease.released=true;}catch(Exception unknown){/* Explicit host retry only. */}}}
                finally{if(interrupted)owner.interrupt();}
            }
            previewLeases.remove(lease);if(failure!=null)throw failure;
        }
        private boolean released(PreviewLease lease){if(lease.released)return true;try{lease.released=lease.probe.get();}catch(Exception unknown){/* Unknown retains owner. */}return lease.released;}
        void closePreviewResources()throws SQLException {
            SQLException first=null;var leases=new ArrayList<>(previewLeases);Collections.reverse(leases);
            for(var lease:leases)try{close(lease);}catch(SQLException failed){if(first==null)first=failed;}
            if(first!=null)throw first;
        }
        void start() {
            watcher=Thread.ofPlatform().daemon(true).name("agent-catalog-cancel-owner").unstarted(()->{
                while(!workEnded) {
                    if(clock.getAsLong()>=deadline)timedOut=true;
                    if(timedOut||cancelled.get()||!grant.current()||externalCancelled.getAsBoolean()||owner.isInterrupted()) {
                        requestCancel();
                        canceller=Thread.ofPlatform().daemon(true).name("agent-catalog-jdbc-cancel").unstarted(()->{
                            try{control.cancel();}catch(Exception ignored){/* Safe failure; physical caller still owns all resources. */}
                        });
                        canceller.start();return;
                    }
                    LockSupport.parkNanos(10_000_000);
                }
            });watcher.start();
        }
        void finish() {
            workEnded=true;
            boolean interrupted=Thread.interrupted();
            for(Thread thread:new Thread[]{watcher})if(thread!=null)interrupted|=join(thread);
            Thread cancel=canceller;if(cancel!=null)interrupted|=join(cancel);
            if(interrupted)Thread.currentThread().interrupt();
        }
        void releaseSlot(){activeJob.compareAndSet(this,null);}
        void closeConnection(Connection connection)throws SQLException {
            try { connection.close(); }
            catch(SQLException|RuntimeException failed) {
                // A returned exception does not prove the connection closed. Keep the physical
                // owner and BUSY slot until an explicit host retry proves release; never retry SQL.
                cleanupOnlyCancellation=!cancelled.get();long observed=cleanupRetries.get();boolean interrupted=false;
                try { while(!isClosed(connection)) {
                    requestCancel();
                    while(cleanupRetries.get()==observed) { interrupted|=Thread.interrupted();LockSupport.parkNanos(10_000_000); }
                    observed=cleanupRetries.get();
                    try { connection.close(); }catch(SQLException|RuntimeException stillUnknown){/* Retain owner; another explicit retry is required. */}
                }} finally { if(interrupted)owner.interrupt(); }
                throw failed;
            }
        }
        boolean isClosed(Connection connection) {
            try{return connection.isClosed();}catch(SQLException|RuntimeException unknown){return false;}
        }
        int livingHelpers() { return (watcher!=null&&watcher.isAlive()?1:0)+(canceller!=null&&canceller.isAlive()?1:0); }
    }
    private static boolean join(Thread thread) {
        boolean interrupted=false;while(thread.isAlive())try{thread.join();}catch(InterruptedException ignored){interrupted=true;}return interrupted;
    }
    public View view() {
        Job job=activeJob.get();if(job==null)return new View(false,Settlement.COMPLETE,0);
        if(!job.grant.current())job.requestCancel();
        return new View(true,job.cancelled.get()?Settlement.UNKNOWN:Settlement.PENDING,job.livingHelpers());
    }
    @Override public void close() {
        synchronized(admission) {
            closed=true;issuance++;var grant=activeGrant.getAndSet(null);if(grant!=null)grant.close();
            Job job=activeJob.get();if(job!=null)job.requestCancel();
        }
    }
    public boolean closedAndSettled() { return closed&&activeJob.get()==null; }
    /** Nonblocking host intent. The existing owner performs one cleanup retry, with no new query or thread. */
    public void retryCleanup() { var job=activeJob.get();if(job!=null){job.cleanupRetries.incrementAndGet();LockSupport.unpark(job.owner);} }
    static void identity(String value) { text(value,1024,Code.INVALID_METADATA);if(value.isEmpty())throw fail(Code.INVALID_METADATA); }
    private static void text(String value,int maximum,Code code) {
        if(value==null||value.length()>maximum||value.codePoints().anyMatch(c->Character.isISOControl(c)||c>=0xD800&&c<=0xDFFF))throw fail(code);
    }
    static Failure fail(Code code) { return new Failure(code); }
    @Override public String toString() { return "AgentCatalogService[host-owned]"; }
}
