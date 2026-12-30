package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.*;
import com.datacube.httpdebug.workspace.RequestCollections.*;
import com.datacube.httpdebug.workspace.ServiceBinding.Risk;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;

/**
 * A single approved run. The owner prepares one step off the UI thread, confirms as appropriate,
 * dispatches it once, and consumes its own transport receipt before it can prepare the next step.
 */
public final class ScenarioRun implements AutoCloseable {
    public enum Policy { EACH, QUERIES }

    /** Supplied explicitly to this run, never borrowed from a request tab or written to the collection. */
    public record Credentials(String token,String username,String password,String apiKey,String signingKey) {
        public static final Credentials NONE=new Credentials("","","","","");
        Authorization forStep(RequestRecipe request) {
            var auth=request.auth();
            return new Authorization(auth.token()?token:"",
                    request.signing().algorithm()==SignatureRule.Algorithm.NONE ? "" : signingKey,null,
                    auth==Auth.BASIC?username:"",auth==Auth.BASIC?password:"",
                    auth==Auth.API_KEY || auth==Auth.API_KEY_QUERY ? apiKey : "",CookieSession.Plan.OFF);
        }
        @Override public String toString() { return "[场景临时凭据]"; }
    }

    public record Step(int index,Entry entry,RequestDraft.Prepared prepared) {
        public Risk risk() { return entry.draft().risk(); }
        public RequestRecipe request() { return prepared.request(); }
        @Override public String toString() { return "步骤 "+(index+1)+" · "+entry; }
    }

    public record Outcome(int index,boolean passed,boolean uncertain,String message,
                          ExchangeResult response,ResponsePlan.Report report,List<String> outputs) {
        @Override public String toString() { return "步骤 "+(index+1)+(passed ? " 通过" : " 停止"); }
    }

    private final Scenario scenario;
    private final ApiWorkspace workspace;
    private final CollectionStore store;
    private final ServiceBinding service;
    private final ApiWorkspace.Registration registration;
    private final Map<String,FlowValue> values=new LinkedHashMap<>();
    private final Deque<ScenarioData.Row> upcoming=new ArrayDeque<>();
    private final int groups;
    private final AtomicBoolean stopped=new AtomicBoolean();
    private Credentials credentials;
    private Policy policy;
    private Step pending;
    private ApiTransport.Call active;
    private int index;
    private boolean synthetic;

    public ScenarioRun(Scenario scenario,CollectionStore store,ApiWorkspace workspace,
                       ApiWorkspace.Registration registration,ServiceBinding service,
                       Credentials credentials,String initialJson) {
        this(scenario,store,workspace,registration,service,credentials,ScenarioData.single(scenario,initialJson));
    }

    public static ScenarioRun withData(Scenario scenario,CollectionStore store,ApiWorkspace workspace,
                                       ApiWorkspace.Registration registration,ServiceBinding service,
                                       Credentials credentials,ScenarioData data) {
        return new ScenarioRun(scenario,store,workspace,registration,service,credentials,data);
    }

    private ScenarioRun(Scenario scenario,CollectionStore store,ApiWorkspace workspace,
                        ApiWorkspace.Registration registration,ServiceBinding service,
                        Credentials credentials,ScenarioData data) {
        this.scenario=Objects.requireNonNull(scenario);
        this.workspace=Objects.requireNonNull(workspace);
        this.store=Objects.requireNonNull(store);
        this.registration=registration;
        this.service=Objects.requireNonNull(service);
        this.credentials=Objects.requireNonNull(credentials);
        if (service.environment()==ServiceBinding.Environment.PRODUCTION) {
            throw new IllegalArgumentException("场景仅用于非生产服务");
        }
        var target=scenario.destination();
        if (registration==null && (!target.site().isEmpty() || !service.equals(RequestAddress.temporary(service.baseUrl()))
                    || target.bound() && !target.base().equals(service.baseUrl()))
                || registration!=null && (!service.equals(registration.service()) || !workspace.isCurrent(registration)
                    || target.bound() && !target.site().equals(service.key()))) {
            throw new IllegalArgumentException("目标与场景不一致，请重新选择对应服务");
        }
        data.check(scenario);
        groups=data.rows().size();
        if (store.book().groups().stream().noneMatch(group -> group.scenarios().contains(scenario))) {
            throw new IllegalArgumentException("请先保存当前场景，再运行已核对的步骤");
        }
        if (!store.current()) throw new IllegalArgumentException("请求集合已更新，请重载后运行");
        // Every initial row must pass before the first call. Extracted variables are still checked at each step.
        for (var input:data.rows()) {
            for (int i=0;i<scenario.steps().size();i++) {
                if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
                var draft=scenario.steps().get(i).draft();
                try {
                    if (draft.risk()==Risk.UNKNOWN) throw new IllegalArgumentException("请先明确操作影响");
                    var request=draft.preflight(input.values());
                    workspace.checkDestination(registration,service,request);
                    service.destination(request);
                    request.freeze(service.prefix(),Instant.now(),UUID.randomUUID().toString(),credentials.forStep(request));
                } catch (IllegalArgumentException e) {
                    String group=groups>1?input+"，":"";
                    throw new IllegalArgumentException(group+"第 "+(i+1)+" 步无法运行，"+e.getMessage());
                }
            }
            upcoming.addLast(input);
        }
        values.putAll(upcoming.removeFirst().values());
    }

    public static Map<String,FlowValue> initial(Scenario scenario,String json) {
        return ScenarioData.single(scenario,json).rows().getFirst().values();
    }

    public int groups() { return groups; }
    public int total() { return groups*scenario.steps().size(); }

    /** Only the explicit approval dialog can inspect initial business data. No credentials or extracted values. */
    public synchronized String reviewInputs() {
        if (policy!=null || stopped()) throw new IllegalStateException();
        if (values.isEmpty()) return "";
        StringBuilder review=new StringBuilder();
        append(review,new ScenarioData.Row(1,values));
        for (var item:upcoming) append(review,item);
        return review.toString();
    }

    private static void append(StringBuilder text,ScenarioData.Row item) {
        text.append('\n').append(item).append("   ").append(item.json());
    }

    public synchronized void approve(Policy mode,boolean confirmedSynthetic) {
        if (policy!=null || stopped.get()) throw new IllegalStateException();
        if (!service.tls() && !confirmedSynthetic) throw new IllegalArgumentException("明文 HTTP 仅允许确认后的无密合成请求");
        policy=Objects.requireNonNull(mode);
        synthetic=confirmedSynthetic;
    }

    public synchronized int index() { return index; }
    public synchronized boolean complete() { return total()==index; }
    public boolean stopped() { return stopped.get(); }
    public synchronized List<String> names() { return List.copyOf(values.keySet()); }

    public Step prepare() {
        Map<String,FlowValue> snapshot;
        Credentials supplied;
        int expected;
        synchronized (this) {
            if (stopped() || policy==null || pending!=null || active!=null || complete()) throw new IllegalStateException();
            snapshot=Map.copyOf(values);
            supplied=credentials;
            expected=index;
        }
        var entry=scenario.steps().get(expected%scenario.steps().size());
        var resolved=entry.draft().resolve(key -> {
            var item=snapshot.get(key);
            if (item==null) throw new IllegalArgumentException("未取得本轮变量 "+key);
            return item;
        });
        var request=resolved.request();
        if (!store.current() || !workspace.validDestination(registration,service,request)) {
            throw new IllegalArgumentException("集合或服务已更新，请重载后运行");
        }
        service.destination(request);
        request.freeze(service.prefix(),Instant.now(),UUID.randomUUID().toString(),supplied.forStep(request));
        synchronized (this) {
            if (stopped() || index!=expected || pending!=null || active!=null) throw new IllegalStateException();
            return pending=new Step(index,entry,resolved);
        }
    }

    public synchronized boolean needsConfirmation(Step step) {
        return policy!=Policy.QUERIES || step.risk()!=Risk.QUERY;
    }

    public synchronized ApiTransport.Call dispatch(ApiTransport transport,Step step,boolean confirmed) {
        if (stopped() || step==null || step!=pending || active!=null || policy==null) throw new IllegalStateException();
        if (needsConfirmation(step) && !confirmed) throw new IllegalArgumentException("本步需要单独确认");
        var request=step.request();
        var ticket=new ApiTransport.Ticket(service,step.risk(),request,credentials.forStep(request),synthetic,null,
                () -> !stopped() && store.current() && workspace.validDestination(registration,service,request) && !stopped(),
                null,step.prepared().plan());
        active=transport.start(ticket);
        return active;
    }

    /** The receipt cannot be injected by a caller or mixed up with another step. */
    public synchronized Outcome finish(Step step) {
        if (step==null || step!=pending || active==null || !active.completion().isDone()) throw new IllegalStateException();
        var response=active.completion().join();
        var report=active.takeReport();
        pending=null;
        active=null;
        boolean uncertain=step.risk()!=Risk.QUERY && response.unknownEffect();
        String reason=failure(response,report);
        if (uncertain) reason="写入结果待核对，勿直接重试";
        if (reason!=null) {
            close();
            return new Outcome(index,false,uncertain,reason,response,report,List.of());
        }
        var names=new ArrayList<String>();
        for (var candidate:report.candidates()) {
            values.put(candidate.name(),candidate.value());
            names.add(candidate.name());
        }
        index++;
        if (index%scenario.steps().size()==0) {
            values.clear();
            if (complete()) credentials=Credentials.NONE;
            else values.putAll(upcoming.removeFirst().values());
        }
        return new Outcome(index-1,true,false,"通过",response,report,List.copyOf(names));
    }

    private String failure(ExchangeResult result,ResponsePlan.Report report) {
        if (!result.released()) return "后台资源未释放，已停止";
        if (stopped() || result.state()==ExchangeResult.State.CANCELLED) return "已取消";
        if (report!=null && report.graphQl()!=null && !report.graphQl().valid()) return report.graphQl().description();
        if (report!=null && report.soap()!=null && !report.soap().valid()) return report.soap().description();
        if (result.httpStatus()!=0 && (result.httpStatus()<200 || result.httpStatus()>=300)) return "HTTP "+result.httpStatus();
        if (report==null || !result.dispatched() || result.httpStatus()==0 || !switch (result.state()) {
            case RESPONSE, METADATA, FORMAT -> true;
            default -> false;
        }) return result.state().label;
        if (report.overall()!=ResponsePlan.Verdict.PASS) return "断言"+report.overall().label;
        if (!report.mayExtract()) return "未取得完整的成功响应";
        if (!report.candidates().isEmpty() && !report.canSave()) return "字段提取不完整，本步未保存";
        return null;
    }

    @Override public synchronized void close() {
        stopped.set(true);
        if (active!=null) active.cancel();
        else pending=null;
        credentials=Credentials.NONE;
        values.clear();
        upcoming.clear();
    }
}
