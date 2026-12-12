package com.datacube.fx;

import com.datacube.agent.config.AgentConfigurationService;
import com.datacube.agent.config.AgentSettings.Protocol;
import com.datacube.agent.runtime.ConversationData.*;
import com.datacube.agent.runtime.RuntimeData.*;
import com.datacube.agent.runtime.RuntimeFailure;
import com.datacube.agent.protocol.ProtocolData.*;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;
import javafx.util.Duration;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** One page, one bounded memory view, one FX polling task. No configuration IO on FX. */
final class AgentConversationPane {
    private enum Operation { READ, OPEN, SEND }
    private final AgentModelSession session;
    private final Runnable configure;
    private final java.util.function.Consumer<AgentModelSession.PreviewProposalView> scope;
    private final BorderPane root=new BorderPane();
    private final VBox messages=new VBox(12);
    private final Label model=label("agent-chat-model","正在读取模型设置…"),status=label("agent-chat-status","准备中"),error=label("agent-chat-error",""),
            scopeLabel=label("agent-chat-scope","无数据库 · 尚未授权数据库工具");
    private final TextArea draft=new TextArea();
    private final Button send=new Button("发送"),cancel=new Button("取消"),fresh=new Button("新对话"),settings=new Button("模型配置…"),
            scopeOpen=new Button("数据库范围…");
    private final CheckBox streaming=new CheckBox("流式回答");
    private final ComboBox<RequestRef> requests=new ComboBox<>();
    private final TextArea body=plain("agent-request-body"),provenance=plain("agent-request-source"),
            contextBody=plain("agent-context-body");
    private final TitledPane details=new TitledPane(),contextDetails=new TitledPane();
    private final AgentPreviewResultView previewResults=new AgentPreviewResultView();
    private final AgentPreviewProposalView proposals;
    private boolean databasePresentation;
    private final Timeline refresh=new Timeline(new KeyFrame(Duration.millis(80),event -> pulse()));
    private final Map<UUID,AttemptNodes> cards=new LinkedHashMap<>();
    private List<RequestRef> requestRefs=List.of();
    private AgentConfigurationService.View configuration;
    private ConversationView view;
    private volatile UUID ownedId;
    private volatile CompletableFuture<?> operation;
    private Operation operationKind;
    private volatile boolean closing;
    private boolean started,disposed,syncing,clearOnOpen;
    private int streamBytes;
    private long draftVersion=-1;
    private AgentModelSession.ScopeView shownScope;
    private String scopeKey;
    private BooleanSupplier confirmClose=this::confirmClose;

    AgentConversationPane(AgentModelSession session,Runnable configure) { this(session,configure,load->{}); }
    AgentConversationPane(AgentModelSession session,Runnable configure,java.util.function.Consumer<AgentModelSession.PreviewProposalView> scope) {
        this.session=Objects.requireNonNull(session);this.configure=Objects.requireNonNull(configure);this.scope=Objects.requireNonNull(scope);
        proposals=new AgentPreviewProposalView(load->{
            if(operation==null&&!closing&&!disposed&&session.previewProposalView().filter(load::equals).isPresent())this.scope.accept(load);
        },load->{if(operation==null&&!closing&&!disposed)session.dismissPreviewProposal(load);},this::scopeConnection);
        root.setId("agent-conversation");root.getStyleClass().add("agent-conversation");root.setPadding(new Insets(12));
        settings.setId("agent-chat-config");settings.setOnAction(e -> this.configure.run());
        scopeOpen.setId("agent-chat-scope-open");scopeOpen.setOnAction(e -> this.scope.accept(null));
        Label local=label("agent-chat-local","本地会话 · 真实模型服务兼容性未验证 · 关闭后内容不保存");
        model.maxWidthProperty().bind(root.widthProperty().subtract(24));
        FlowPane heading=new FlowPane(12,8,model,scopeOpen,settings);heading.getStyleClass().add("agent-chat-heading");
        VBox top=new VBox(6,heading,scopeLabel,local);top.setPadding(new Insets(0,0,12,0));root.setTop(top);
        ScrollPane scroll=new ScrollPane();scroll.setId("agent-chat-messages");scroll.setFitToWidth(true);scroll.setMinSize(0,0);scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        root.setCenter(scroll);
        draft.setId("agent-chat-draft");draft.setMinWidth(0);draft.setPromptText("输入消息。Enter 换行，Ctrl+Enter 发送");draft.setWrapText(true);draft.setPrefRowCount(3);
        draft.setTextFormatter(new TextFormatter<String>(change -> {
            if(validDraft(change.getControlNewText()))return change;
            error.setText("消息须为有效文本，且不超过 64 KiB（UTF-8）。");return null;
        }));
        draft.textProperty().addListener((o,a,b) -> {
            if(!syncing&&ownedId!=null&&!closing&&(operation==null||operationKind!=Operation.OPEN)&&session.state()==AgentModelSession.State.ACTIVE)try{
                session.draft(ownedId,b);session.conversationView().ifPresent(v -> draftVersion=v.draftVersion());
            }catch(RuntimeFailure ignored){/* Keep local draft when configuration becomes stale. */}
            controls();
        });
        draft.setOnKeyPressed(e -> {if(e.getCode()==KeyCode.ENTER&&e.isControlDown()){e.consume();send();}});
        send.setId("agent-chat-send");cancel.setId("agent-chat-cancel");fresh.setId("agent-chat-new");
        send.setOnAction(e -> send());cancel.setOnAction(e -> {if(ownedId!=null)session.cancelConversation(ownedId);pulse();});fresh.setOnAction(e -> newConversation());
        error.getStyleClass().add("error-label");
        streaming.setId("agent-chat-stream");streaming.setSelected(true);
        FlowPane actions=new FlowPane(8,8,send,cancel,fresh,streaming);
        requests.setId("agent-request-select");requests.setMaxWidth(Double.MAX_VALUE);
        requests.valueProperty().addListener((o,a,b) -> showEvidence());
        VBox evidence=new VBox(8,requests,label(null,"实际请求正文（UTF-8）；续接数据不是推理说明"),body,label(null,"内容类别与来源"),provenance);
        body.setPrefRowCount(6);provenance.setPrefRowCount(4);
        details.setId("agent-request-details");details.setText("请求内容与来源");details.setContent(evidence);details.setExpanded(false);
        details.expandedProperty().addListener((o,a,b) -> {if(b)showEvidence();else{body.clear();provenance.clear();}});
        contextDetails.setId("agent-context-details");contextDetails.setText("数据库上下文（只读）");contextDetails.setContent(contextBody);
        contextDetails.setExpanded(false);contextBody.setPrefRowCount(10);
        contextDetails.expandedProperty().addListener((o,a,b) -> {if(b)renderScope();else contextBody.clear();});
        scroll.setContent(new VBox(12,messages,proposals.node(),previewResults.node(),contextDetails,details));
        VBox footer=new VBox(8,status,error,draft,actions);footer.setPadding(new Insets(12,0,0,0));root.setBottom(footer);
        refresh.setCycleCount(Timeline.INDEFINITE);renderScope();controls();
    }
    Node getNode(){return root;}
    boolean disposed(){return disposed;}
    void confirmCloseWith(BooleanSupplier confirmation){confirmClose=confirmation;}
    void start(){
        requireFx();if(started)throw new IllegalStateException("AGENT_PAGE_ALREADY_STARTED");started=true;
        begin(Operation.READ,session.read(false));refresh.play();
    }
    private void begin(Operation kind,CompletableFuture<?> work){operationKind=kind;operation=work;controls();}
    private CompletableFuture<AgentModelSession.ConversationResult<ConversationView>> open(long revision){
        return session.openConversation(revision).thenApply(result -> {if(result.succeeded())ownedId=result.value().conversationId();return result;});
    }
    private void completeOperation(){
        var pending=operation;if(pending==null||!pending.isDone())return;
        Object result;
        try{result=pending.getNow(null);}catch(RuntimeException failure){result=null;}
        Operation kind=operationKind;operation=null;
        if(closing||disposed)return;
        if(kind==Operation.READ){
            if(result instanceof AgentModelSession.Result read&&read.succeeded()){
                configuration=read.view();if(ready()&&!geminiConfigured())begin(Operation.OPEN,open(configuration.revision()));
            }else error.setText("无法读取模型设置，请打开模型配置重试。草稿已保留。");
        }else if(result instanceof AgentModelSession.ConversationResult<?> conversation&&conversation.succeeded()){
            if(kind==Operation.OPEN){
                clearPresentation();view=(ConversationView)conversation.value();draftVersion=-1;
                if(AgentModelSession.isTextOnly(view.protocol()))databasePresentation=false;
                if(clearOnOpen)setDraft("");
                if(!draft.getText().isEmpty())try{session.draft(ownedId,draft.getText());draftVersion=session.conversationView().orElseThrow().draftVersion();}catch(RuntimeFailure ignored){ }
                error.setText("");
            }
        }else{
            var code=result instanceof AgentModelSession.ConversationResult<?> denied?denied.error():RuntimeFailure.Code.CONFIG_CHANGED;
            error.setText(message(code));
        }
    }
    private void send(){
        requireFx();if(send.isDisabled())return;
        try{
            session.draft(ownedId,draft.getText());view=session.conversationView().orElseThrow();draftVersion=view.draftVersion();
            error.setText("");begin(Operation.SEND,session.sendConversation(ownedId,view.configurationRevision(),view.draftVersion(),!textOnly()&&streaming.isSelected()));
        }catch(RuntimeException invalid){error.setText("消息未提交，草稿已保留。请检查模型配置或新建对话。");}
    }
    private void newConversation(){
        requireFx();if(fresh.isDisabled())return;
        configuration=session.configurationView().orElse(configuration);
        if(!ready()){controls();return;}
        clearOnOpen=true;error.setText("");begin(Operation.OPEN,open(configuration.revision()));
    }
    private void pulse(){
        if(disposed)return;
        completeOperation();
        configuration=session.configurationView().orElse(configuration);
        if(configuration!=null&&configuration.settings().isPresent()){
            var m=configuration.settings().orElseThrow().model();model.setText(m.modelName()+" · "+m.protocol().displayName());
        }else model.setText("尚未配置模型，请打开模型配置");
        var current=session.conversationView();
        if(operation==null||operationKind!=Operation.OPEN)adopt(current);
        var nextScope=session.scopeView().orElse(null);String nextKey=scopeKey(nextScope);if(nextScope!=null&&nextScope.valid())databasePresentation=true;
        if(!Objects.equals(scopeKey,nextKey)){scopeKey=nextKey;shownScope=nextScope;renderScope();}
        proposals.update(operation==null&&!closing?session.previewProposalView().orElse(null):null);
        if(ownedId!=null){
            if(current.isPresent()&&current.get().conversationId().equals(ownedId)){
                view=current.get();
                if(databasePresentation&&(shownScope==null||!shownScope.valid()||!view.current())){clearPresentation();setDraft("");}
                else {
                if(!closing&&view.current()&&view.draftVersion()!=draftVersion){draftVersion=view.draftVersion();setDraft(view.draft());}
                try{for(var event:session.pollConversationEvents(ownedId,64))apply(event);}catch(RuntimeFailure ignored){ }
                render(view);
                    if(operation!=null&&operationKind==Operation.SEND)previewResults.clear();else previewResults.update(shownScope,view);
                }
            }
        }
        controls();
    }
    /** Scope apply/refresh/revoke can replace or remove the conversation behind this page. */
    private void adopt(Optional<ConversationView> current){
        if(ownedId!=null&&(current.isEmpty()||!current.get().conversationId().equals(ownedId))){
            ownedId=null;view=null;clearPresentation();setDraft("");draftVersion=-1;databasePresentation=false;
        }
        if(ownedId==null&&current.isPresent()&&!closing){
            var opened=current.get();ownedId=opened.conversationId();view=opened;clearPresentation();
            setDraft(opened.draft());draftVersion=opened.draftVersion();
        }
    }
    private void renderScope(){
        var scope=shownScope;
        if(scope==null)scopeLabel.setText("无数据库 · 尚未授权数据库工具");
        else if(!scope.valid())scopeLabel.setText("范围已失效，请重新授权");
        else scopeLabel.setText("数据库范围 · "+scopeConnection(scope.connectionId())+" · Schema "+scope.schema()+" · "+scope.objects().size()+" 个对象 · 工具 "+scopeTools(scope));
        if(contextDetails.isExpanded())contextBody.setText(contextText(scope));else contextBody.clear();
    }
    private String scopeConnection(String id){
        try{
            return session.scopeConnections().stream().filter(choice -> choice.id().equals(id))
                    .map(choice -> choice.name()+" · "+(choice.type()==com.datacube.spi.model.DbType.ORACLE?"Oracle":"PostgreSQL"))
                    .findFirst().orElse("已授权连接");
        }catch(RuntimeException unavailable){return "已授权连接";}
    }
    private static String scopeTools(AgentModelSession.ScopeView scope){
        return scope.definitions().isEmpty()?"无":String.join(", ",scope.definitions().stream().map(ToolDefinition::name).toList());
    }
    private String contextText(AgentModelSession.ScopeView scope){
        if(scope==null)return "未应用数据库范围。";
        if(!scope.valid())return "范围已失效，请重新授权。";
        StringBuilder text=new StringBuilder();
        text.append("连接：").append(scopeConnection(scope.connectionId())).append('\n')
                .append("Schema：").append(scope.schema()).append('\n')
                .append("来源：").append(scope.provenanceLabel()).append(" / ").append(scope.provenanceVersion()).append('\n')
                .append("观察时间：").append(scope.observedAt()).append('\n')
                .append("选集（").append(scope.objects().size()).append("）：\n");
        for(var object:scope.objects())text.append("- ").append(object.name()).append(" · ").append(object.kind()).append('\n');
        text.append("有效工具（").append(scope.definitions().size()).append("）：").append(scopeTools(scope)).append('\n')
                .append("Context（").append(scope.contexts().size()).append("）：\n");
        int index=0;
        for(var context:scope.contexts()){
            text.append("--- 第 ").append(++index).append(" 块 ---\n来源：")
                    .append(source(context.source())).append("\n事实：").append(json(context.fact())).append('\n');
        }
        return text.append("以上块与应用时封存的 Context 为同一组对象；本查看器不读取数据库，也不把模型或工具输出提升为 Context。").toString();
    }
    private static String scopeKey(AgentModelSession.ScopeView scope){
        return scope==null?null:scope.id()+"|"+scope.valid()+"|"+scope.conversationId()+"|"+scope.objects().size()+"|"+scope.observedAt();
    }
    private boolean ready(){return configuration!=null&&configuration.settings().isPresent()&&configuration.keyAvailable();}
    private boolean geminiConfigured(){return configuration!=null&&configuration.settings().filter(s->s.model().protocol()==Protocol.GEMINI_TEXT).isPresent();}
    private boolean textOnly(){return configuration!=null&&configuration.settings().filter(s->AgentModelSession.isTextOnly(s.model().protocol())).isPresent();}
    private boolean unsettled(){return view!=null&&view.attempts().stream().anyMatch(a -> a.run().settlement()!=Settlement.COMPLETE);}
    private void controls(){
        boolean active=!closing&&!disposed&&session.state()==AgentModelSession.State.ACTIVE;
        boolean busy=operation!=null||unsettled();
        boolean nativeText=textOnly();
        boolean invalidScope=!nativeText&&shownScope!=null&&!shownScope.valid();
        streaming.setDisable(!active||busy||nativeText);
        streaming.setVisible(!nativeText);streaming.setManaged(!nativeText);
        scopeOpen.setVisible(!nativeText);scopeOpen.setManaged(!nativeText);
        scopeLabel.setVisible(!nativeText);scopeLabel.setManaged(!nativeText);
        contextDetails.setVisible(!nativeText);contextDetails.setManaged(!nativeText);
        send.setDisable(!active||busy||invalidScope||!ready()||view==null||!view.current()||draft.getText().isBlank()||view.attempts().size()>=20);
        cancel.setDisable(!unsettled()||disposed);
        fresh.setDisable(!active||busy||invalidScope||!ready());settings.setDisable(!active||operation!=null);
        scopeOpen.setDisable(!active||nativeText);draft.setDisable(!active||(operation!=null&&operationKind==Operation.OPEN));
        if(view==null)status.setText(ready()?(operation==null?"请点击新对话开始。":"准备本地对话…"):"请先配置模型和密钥。不会自动连接服务。");
        else if(!view.current()&&!closing)status.setText("模型设置已变化。请新建对话；旧内容不会自动发送到新服务。");
        else if(view.attempts().isEmpty())status.setText(nativeText?"就绪 · 每次仅发送当前输入":"就绪 · 仅发送本页输入和本会话已接受的历史");
        else status.setText(state(view.attempts().getLast().run(),view.protocol()));
        if(invalidScope)status.setText("范围已失效，请重新授权。");
        if(geminiConfigured()&&!configuration.keyAvailable())status.setText("Gemini API 密钥不可用，请在模型配置中重新输入。");
        if(session.state()==AgentModelSession.State.SUSPENDED)status.setText("应用正在关闭，停止接收新消息；正在观察本次收尾。");
        if(closing)status.setText(unsettled()?"正在关闭本页，等待运行物理收尾…":"正在清理本页…");
    }
    private void render(ConversationView value){
        List<RequestRef> refs=new ArrayList<>();int attempt=0;
        for(var item:value.attempts()){
            int number=++attempt;var card=card(item.run().runId(),number,item.user().text());card.update(item);
            for(var request:item.requests())refs.add(new RequestRef(number,request));
        }
        if(!refs.equals(requestRefs)){
            int selected=requests.getSelectionModel().getSelectedIndex();requestRefs=List.copyOf(refs);requests.getItems().setAll(refs);
            if(!refs.isEmpty())requests.getSelectionModel().select(Math.min(selected<0?refs.size()-1:selected,refs.size()-1));
            showEvidence();
        }
    }
    private AttemptNodes card(UUID run,int number,String user){
        return cards.computeIfAbsent(run,id -> {if(cards.size()>=20)throw new IllegalStateException("AGENT_CARD_LIMIT");var result=new AttemptNodes(number,user);messages.getChildren().add(result.box);return result;});
    }
    private void apply(RoundEvent event){
        if(view==null)return;
        for(int i=0;i<view.attempts().size();i++){
            var a=view.attempts().get(i);if(!a.run().runId().equals(event.runId()))continue;
            if(event.modelRound()<1||event.modelRound()>32)return;
            var round=card(event.runId(),i+1,a.user().text()).round(event.modelRound());
            if(round.complete)return;
            int bytes=event.event().data().getBytes(StandardCharsets.UTF_8).length;
            if(bytes>4194304-streamBytes){session.cancelConversation(ownedId);error.setText("页面增量达到上限，请等待收尾后新建对话。");return;}
            streamBytes+=bytes;round.bytes+=bytes;
            if(event.event().kind()==Event.Kind.MODEL_TEXT_DELTA){round.text.append(event.event().data());round.answer.setText(round.text.toString());}
            else {round.args.append(event.event().data());round.arguments.setText("参数接收中，尚未执行：\n"+round.args);}
            return;
        }
    }
    private final class AttemptNodes {
        final VBox box=new VBox(8),rounds=new VBox(8),facts=new VBox(8);
        final Label summary=label(null,""),history=label(null,""),usage=label(null,""),budget=label(null,"");
        final Map<Integer,RoundNodes> models=new TreeMap<>();final Map<String,ToolNodes> tools=new LinkedHashMap<>();
        AttemptNodes(int number,String user){
            box.getStyleClass().add("agent-message-card");box.getChildren().addAll(label(null,"你 · 消息 "+number),label(null,user),summary,rounds,facts,history,usage,budget);
        }
        RoundNodes round(int number){return models.computeIfAbsent(number,n -> {var result=new RoundNodes(n);rounds.getChildren().add(result.box);return result;});}
        void update(AttemptView attempt){
            var run=attempt.run();summary.setText(state(run,view.protocol()));
            for(var model:run.models()){
                var r=round(model.round());if(!r.complete){r.complete=true;streamBytes-=r.bytes;r.bytes=0;r.text.setLength(0);r.args.setLength(0);
                    var response=model.response();r.answer.setText(response.modelText()+(response.refusal().isEmpty()?"":"\n模型拒答："+response.refusal()));
                    r.caption.setText("模型 · 第 "+model.round()+" 轮 · "+outcome(response.outcome()));
                    r.arguments.setText(response.executableCalls().isEmpty()?"":"模型提出工具调用，执行事实见下方：\n"+String.join("\n",response.executableCalls().stream().map(c -> c.name()+" "+json(c.arguments())).toList()));
                }
            }
            for(var fact:run.facts())tools.computeIfAbsent(fact.callId(),id -> {var node=new ToolNodes();facts.getChildren().add(node.box);return node;}).update(fact,previewCurrent(run));
            boolean settled=run.settlement()==Settlement.COMPLETE;
            boolean nativeText=AgentModelSession.isTextOnly(view.protocol());
            history.setText(nativeText?"本次请求仅发送当前输入。":attempt.historyAccepted()?"已纳入后续对话历史。":settled?"本次未纳入后续历史。失败、取消、拒答、截断或等待补充的半轮不会续接。"+(run.state()==State.NEEDS_CLARIFICATION?"请以新请求补充说明；不会恢复本次工具执行。":""):"尚未纳入后续历史，等待完整结果与物理收尾。");
            String reported=run.usages().isEmpty()?"未知":String.join("；",run.usages().stream().map(u -> "输入 "+u.inputTokens().map(Object::toString).orElse("未知")+" / 输出 "+u.outputTokens().map(Object::toString).orElse("未知")+" / 总计 "+u.totalTokens().map(Object::toString).orElse("未知")).toList());
            usage.setText("服务商 token："+reported+"\n本地估算："+run.estimate().tokens()+" / "+run.budget().maxEstimatedTokens()+" tokens（本次运行累计请求/响应估算，非账单或模型输出上限）");
            var b=run.budget();
            if(nativeText)budget.setText("原设置 revision "+run.configurationRevision()+" · 本次响应字节 "+run.responseBytes()+"/"+b.maxResponseBytes());
            else budget.setText("原设置 revision "+run.configurationRevision()+" · 模型轮 "+run.rounds()+"/"+b.maxModelTurns()+" · 工具调用 "+run.calls()+"/"+b.maxToolCalls()+"\n本次累计响应字节 "+run.responseBytes()+"/"+((long)b.maxResponseBytes()*b.maxModelTurns())+"（每轮上限 "+b.maxResponseBytes()+"）\n本会话当前已接受历史字节 "+view.acceptedHistoryBytes()+"/"+b.maxHistoryBytes());
        }
    }
    private static final class RoundNodes {
        final Label caption,arguments=label(null,"");final TextArea answer=plain(null);final VBox box;
        final StringBuilder text=new StringBuilder(),args=new StringBuilder();boolean complete;int bytes;
        RoundNodes(int round){caption=label(null,"模型 · 第 "+round+" 轮 · 接收中");answer.setPrefRowCount(3);box=new VBox(6,caption,answer,arguments);}
    }
    private boolean previewCurrent(View run){return view!=null&&view.current()&&shownScope!=null&&shownScope.valid()&&!view.attempts().isEmpty()
            &&view.attempts().getLast().run().runId().equals(run.runId())&&run.state()==State.COMPLETED&&run.settlement()==Settlement.COMPLETE
            &&!(operation!=null&&operationKind==Operation.SEND);}
    private static final class ToolNodes {
        final Label heading=label(null,"");final TextArea output=plain(null);final VBox box=new VBox(6,heading);ToolFact last;
        final TitledPane details=new TitledPane("宿主结果与来源",output);
        ToolNodes(){box.getStyleClass().add("agent-tool-card");details.setExpanded(false);box.getChildren().add(details);output.setPrefRowCount(4);}
        void update(ToolFact fact,boolean previewAllowed){
            if(fact.output().map(o->o.source().sensitivity()==Sensitivity.PREVIEW).orElse(false)&&!previewAllowed){last=null;heading.setText("宿主预览 · 尚未确认、已失效或非当前运行");output.clear();return;}
            if(fact.equals(last))return;last=fact;
            heading.setText("宿主工具 · "+fact.tool()+" · "+switch(fact.state()){case RUNNING->"执行中";case SUCCESS->"成功";case ERROR->"失败";case NEEDS_CLARIFICATION->"等待补充";case OUTCOME_UNKNOWN->"结果未确认";}+fact.output().map(o -> switch(o.source().completeness()){case COMPLETE->" · 完整";case TRUNCATED->" · 截断结果";case UNKNOWN->" · 完整性未知";}).orElse(""));
            output.setText(fact.output().map(o -> "来源："+source(o.source())+"\n宿主状态："+o.status()+"\n"+json(o.payload())+"\n行："+String.join("\n",o.rows().stream().map(AgentConversationPane::json).toList())).orElse("宿主尚未提供可确认结果；模型文字不能改变此状态。"));
        }
    }
    private record RequestRef(int attempt,RequestEvidence request){
        @Override public String toString(){return "消息 "+attempt+" · 模型轮 "+request.round()+" · "+stage(request.stage());}
    }
    private void showEvidence(){
        if(!details.isExpanded())return;var selected=requests.getValue();
        if(selected==null){body.clear();provenance.clear();return;}
        var r=selected.request();body.setText(new String(r.body(),StandardCharsets.UTF_8));
        provenance.setText(stage(r.stage())+r.failure().map(c -> " · "+message(c)).orElse("")+"\n协议 "+r.protocol()+" · 模型 "+r.model()+" · revision "+r.configurationRevision()+" · "+r.bytes()+" bytes\nrun "+r.runId()+" · 轮 "+r.round()+"\n"+String.join("\n",r.parts().stream().map(p -> kind(p.kind())+" "+p.pointer()+(p.acceptedPrefix()?"（已接受前缀）":"")+p.source().map(s -> " · "+source(s)).orElse("")).toList()));
    }
    private static String source(Source s){return s.scope()+" / "+s.revision()+" / "+s.observedAt()+" / "+s.sensitivity()+" / "+s.completeness();}
    private static String json(com.datacube.agent.protocol.StrictJson.Value value){return new String(value.utf8(1048576),StandardCharsets.UTF_8);}
    private static String kind(ContentKind kind){return switch(kind){case CONTROLS->"系统控制";case ACCEPTED_HISTORY->"已接受历史";case CURRENT_CONTINUATION->"本次运行续接";case USER_INPUT->"本次用户输入";case CONTEXT->"宿主上下文";case TOOL_DEFINITIONS->"工具定义";case OPAQUE_CONTINUATION->"不透明续接数据（非推理说明）";};}
    private static String stage(EvidenceStage stage){return switch(stage){case NOT_PREPARED->"未准备，未发送";case PREPARED->"已准备，未调用传输";case TRANSPORT_ATTEMPTED->"已提交给传输层，送达未确认";case RESPONSE_OBSERVED->"已收到服务响应";};}
    private static String outcome(Outcome outcome){return switch(outcome){case COMPLETED->"完整回答";case TOOL_CALLS->"工具调用提议";case REFUSED->"拒答";case FAILED->"失败";case INCOMPLETE->"截断/未完成";case FILTERED->"被过滤";};}
    private static String completed(View run){
        if(run.facts().stream().anyMatch(f -> f.state()==ToolState.ERROR))return "模型已回答，工具失败；本次不纳入历史";
        if(run.facts().stream().anyMatch(f -> f.output().isPresent()&&f.output().orElseThrow().source().completeness()!=Completeness.COMPLETE))return "模型已回答，工具结果不完整；本次不纳入历史";
        return run.model().map(m -> outcome(m.outcome())).orElse("完成");
    }
    private static String state(View run,Protocol protocol){return switch(run.state()){case REQUESTING->"请求中";case TOOL_RUNNING->"工具执行中";case NEEDS_CLARIFICATION->"等待补充";case COMPLETED->completed(run);case FAILED->"失败";case CANCELLING->"取消中";case CANCELLED->"已取消";case SETTLEMENT_UNKNOWN->"收尾未确认，等待物理完成；暂不能发送或新建对话";}+run.failure().map(c -> " · "+runMessage(c,protocol)).orElse("");}
    private static String runMessage(RuntimeFailure.Code code,Protocol protocol){
        if(!AgentModelSession.isTextOnly(protocol))return message(code);
        return switch(code){
        case SERVER->"模型服务返回服务器错误。";
        case INCOMPLETE->"模型没有返回完整回答。";
        case PROTOCOL->"模型响应格式无效或不受支持。";
        default->message(code);};
    }
    private static String message(RuntimeFailure.Code code){return switch(code){case BUSY->"仍有工作未收尾，请稍后重试。";case CONFIG_CHANGED,SCOPE_CHANGED,CONTINUATION->"设置或会话已变化，请新建对话；草稿已保留。";case CLOSED->"当前暂停接收消息，草稿已保留。";case CONVERSATION_LIMIT,EVIDENCE_LIMIT,HISTORY_LIMIT,EVENT_BACKPRESSURE,REQUEST_LIMIT,RESPONSE_LIMIT->"达到内容或预算上限，请等待收尾后新建对话。";case CANCELLED->"本次请求已取消。";case TOKEN_LIMIT->"达到本次运行累计请求/响应的估算 token 额度，请检查已保存预算；该估算不是账单或模型输出上限。";default->"本次未完整完成（"+code+"），请检查模型设置或重试。";};}
    private static boolean validDraft(String text){
        if(text.length()>65536)return false;int bytes=0;
        for(int i=0;i<text.length();i++){char c=text.charAt(i);if(c<128)bytes++;else if(c<2048)bytes+=2;else if(Character.isHighSurrogate(c)){if(++i>=text.length()||!Character.isLowSurrogate(text.charAt(i)))return false;bytes+=4;}else if(Character.isLowSurrogate(c))return false;else bytes+=3;if(bytes>65536)return false;}return true;
    }
    private void setDraft(String text){syncing=true;try{if(!draft.getText().equals(text))draft.setText(text);}finally{syncing=false;}}
    private void clearPresentation(){previewResults.clear();proposals.clear();cards.clear();messages.getChildren().clear();requestRefs=List.of();requests.getItems().clear();body.clear();provenance.clear();streamBytes=0;}
    private boolean confirmClose(){
        Alert alert=new Alert(Alert.AlertType.CONFIRMATION,"关闭本页会取消运行并清除本页对话，模型设置和密钥会保留。",ButtonType.OK,ButtonType.CANCEL);
        if(root.getScene()!=null&&root.getScene().getWindow()!=null)alert.initOwner(root.getScene().getWindow());return alert.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK;
    }
    CompletableFuture<CloseGuardOutcome> requestClose(boolean mandatory){
        requireFx();if(!mandatory&&!confirmClose.getAsBoolean())return CompletableFuture.completedFuture(CloseGuardOutcome.REJECTED);
        closing=true;controls();var done=new CompletableFuture<CloseGuardOutcome>();
        Thread.startVirtualThread(() -> {try{settleFromBackground();done.complete(CloseGuardOutcome.APPROVED);}catch(Throwable failed){done.complete(CloseGuardOutcome.FAILED_PARTIAL);}});return done;
    }
    private void settleFromBackground(){
        if(Platform.isFxApplicationThread())throw new IllegalStateException("BACKGROUND_THREAD_REQUIRED");closing=true;
        var pending=operation;if(pending!=null)pending.join();var id=ownedId;if(id!=null)session.retireConversationAndAwait(id);
    }
    void abortFromBackground(){
        settleFromBackground();var done=new CompletableFuture<Void>();Platform.runLater(() -> {try{finalizeOnFx();done.complete(null);}catch(Throwable failed){done.completeExceptionally(new IllegalStateException("AGENT_PAGE_CLEANUP_FAILED"));}});done.join();
    }
    void finalizeOnFx(){requireFx();if(disposed)return;disposed=true;closing=true;refresh.stop();operation=null;view=null;ownedId=null;configuration=null;shownScope=null;scopeKey=null;scopeLabel.setText("无数据库 · 尚未授权数据库工具");contextBody.clear();setDraft("");clearPresentation();root.setDisable(true);}
    private static void requireFx(){if(!Platform.isFxApplicationThread())throw new IllegalStateException("FX_THREAD_REQUIRED");}
    private static Label label(String id,String value){var label=new Label(value);label.setId(id);label.setWrapText(true);label.setMinWidth(0);label.setMaxWidth(Double.MAX_VALUE);return label;}
    private static TextArea plain(String id){var result=new TextArea();result.setId(id);result.setEditable(false);result.setWrapText(true);result.setMinWidth(0);return result;}
}
