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
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;

/** Host-only service slice. No default application registration, configuration loading or shared JDBC. */
public final class AgentCatalogService implements AutoCloseable {
    public static final int MAX_OBJECTS=10_000, MAX_IDENTITY_BYTES=256*1024;
    public enum Code { AUTHORIZATION, CHANGED, BUSY, CANCELLED, TIMEOUT, DIRECTORY_LIMIT, STRUCTURE_LIMIT, RESULT_LIMIT, INVALID_METADATA, READ_FAILED, ARGUMENTS }
    public static final class Failure extends RuntimeException {
        private final Code code;
        private Failure(Code code) { super(code.name(),null,false,false); this.code=code; }
        public Code code() { return code; }
    }
    public record Permissions(boolean readMetadata,boolean sendMetadata) {}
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
    private static final Snapshot REVOKED=new Snapshot(List.of(),Instant.EPOCH);
    private final ConnectionManager connections;
    private final Object admission=new Object();
    private final java.util.function.LongSupplier clock;
    private final Runnable beforePublication;
    private final java.util.function.Supplier<Instant> observationClock;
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
        this.connections=Objects.requireNonNull(connections);this.clock=Objects.requireNonNull(clock);
        this.beforePublication=Objects.requireNonNull(beforePublication);
        this.observationClock=Objects.requireNonNull(observationClock);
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
        private final AutoCloseable subscription;
        private CatalogGrant(ConnectionManager.AgentReadTarget target,String schema,Permissions permissions,Limits budget) {
            this.target=target;this.schema=schema;this.permissions=permissions;this.budget=budget;
            authority=new ScopeAuthority(binding,this::current);
            subscription=target.whenInvalidated(this::invalidateIntent);
        }
        public boolean current() { return !closed&&!revoked.get()&&activeGrant.get()==this&&target.current(); }
        public Input input(UserInput user,boolean stream) {
            check();return new Input(user,List.of(),binding,authority,stream);
        }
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
            revoked.set(true);authority.close();snapshot.set(REVOKED);structures.set(REVOKED_STRUCTURES);activeGrant.compareAndSet(this,null);
            Job job=activeJob.get();if(job!=null&&job.grant==this)job.requestCancel();
        }
        @Override public void close() {
            invalidateIntent();try{subscription.close();}catch(Exception ignored){/* Subscription only removes a queue entry. */}
        }
        @Override public String toString() { return "CatalogGrant[host-issued]"; }
    }

    public HostTools tools(CatalogGrant grant) {
        if(grant==null||grant.owner!=this)throw fail(Code.AUTHORIZATION);
        grant.check();
        if(!grant.permissions.readMetadata()||!grant.permissions.sendMetadata())return new HostTools(Map.of(),Set.of());
        HostTools.Tool search=invocation->{
            invocation.requireAuthority(grant.authority);grant.allowed();
            if(!invocation.binding().equals(grant.binding))throw fail(Code.AUTHORIZATION);
            var args=invocation.call().arguments();
            int limit=args.field("limit").map(v->v.integer().intValueExact()).orElse(200);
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
        return new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,search,SyntheticTool.DESCRIBE_OBJECTS,describe),Set.of());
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

    private final class Job {
        final CatalogGrant grant;final Runnable externalCheck;final BooleanSupplier externalCancelled;
        final Thread owner=Thread.currentThread();final SqlExecutionControl control=new SqlExecutionControl();
        final AtomicBoolean cancelled=new AtomicBoolean();volatile boolean workEnded;
        final long deadline;volatile boolean timedOut,cleanupOnlyCancellation;
        final AtomicLong cleanupRetries=new AtomicLong();
        volatile Thread watcher,canceller;
        Job(CatalogGrant grant,Runnable externalCheck,BooleanSupplier externalCancelled) {
            this.grant=grant;this.externalCheck=externalCheck;this.externalCancelled=externalCancelled;
            deadline=clock.getAsLong()+java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(grant.budget.runTimeoutMs());
        }
        void requestCancel() { cancelled.set(true);control.requestCancellation(); }
        Code failureCode() {
            if(timedOut)return Code.TIMEOUT;if(!grant.current())return Code.CHANGED;
            return externalCancelled.getAsBoolean()||owner.isInterrupted()||cancelled.get()&&!cleanupOnlyCancellation?Code.CANCELLED:Code.READ_FAILED;
        }
        void check() {
            externalCheck.run();
            if(clock.getAsLong()>=deadline){timedOut=true;requestCancel();throw fail(Code.TIMEOUT);}
            if(!grant.current()){requestCancel();throw fail(Code.CHANGED);}
            if(cancelled.get()||externalCancelled.getAsBoolean()||owner.isInterrupted()) {
                requestCancel();throw fail(timedOut?Code.TIMEOUT:Code.CANCELLED);
            }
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
