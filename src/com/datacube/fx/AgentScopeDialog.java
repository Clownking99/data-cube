package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.CatalogScope;
import com.datacube.agent.config.AgentSettings.SyntheticTool;
import com.datacube.spi.model.DbType;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.util.Duration;
import javafx.util.StringConverter;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Host-only scope authorization. Displays just connection name/type and the exact Schema;
 * permissions are consent gates, while the session still intersects the stored AgentProfile.
 */
final class AgentScopeDialog {
    private static final AgentCatalogService.Limits LIMITS = new AgentCatalogService.Limits(200,1048576,1048576,30000);
    private final AgentModelSession session;
    private final Stage stage=new Stage();
    private final ComboBox<AgentModelSession.ConnectionChoice> connection=new ComboBox<>();
    private final TextField schema=text("agent-scope-schema");
    private final CheckBox preview=check("agent-scope-preview","创建用户批准的原始行预览（RAW_ROWS 单表）");
    private final CheckBox readPreview=check("agent-scope-read-preview","允许读取本次批准计划的原始行预览"),
            sendPreview=check("agent-scope-send-preview","允许将本次批准预览结果发送给模型服务");
    private final VBox previewHolder=new VBox();
    private AgentPreviewEditor previewEditor;
    private Object revision=new Object();
    private final CheckBox read=check("agent-scope-read","允许读取所选连接的元数据");
    private final CheckBox send=check("agent-scope-send","允许将元数据上下文发送给模型服务");
    private final Button authorize=button("agent-scope-authorize","读取候选对象"),apply=button("agent-scope-apply","应用范围"),
            refresh=button("agent-scope-refresh","刷新目录"),revoke=button("agent-scope-revoke","撤销范围"),
            cancel=button("agent-scope-cancel","取消候选"),close=button("agent-scope-close","关闭");
    private final ListView<CatalogScope.ScopeObject> objects=new ListView<>();
    private final Label status=label("agent-scope-status",""),error=label("agent-scope-error",""),
            current=label("agent-scope-current",""),selection=label("agent-scope-selection",""),
            provenance=label("agent-scope-provenance",""),loadNote=label("agent-scope-load-note","");
    private final Timeline poll=new Timeline(new KeyFrame(Duration.millis(120),event -> pulse()));
    private final CompletableFuture<Void> disposedFuture=new CompletableFuture<>();
    private List<AgentModelSession.ConnectionChoice> choices=List.of();
    private AgentModelSession.ScopeCandidate candidate;
    private AgentModelSession.ScopeView shown;
    private String shownKey;
    private CompletableFuture<?> operation;
    private boolean busy,disposed,closeRequested,syncingConsent,syncingLoad;
    private AgentModelSession.ScopeConsent consent;
    private AgentModelSession.PreviewProposalView load;
    private BooleanSupplier confirmReauthorization=this::confirmReauthorization;

    AgentScopeDialog(AgentModelSession session,Window owner,Consumer<Scene> theme) { this(session,owner,theme,null); }
    AgentScopeDialog(AgentModelSession session,Window owner,Consumer<Scene> theme,AgentModelSession.PreviewProposalView load) {
        this.session=Objects.requireNonNull(session);this.load=load;consent=session.scopeConsent();
        stage.setTitle("数据库范围");
        if(owner!=null){stage.initOwner(owner);stage.initModality(Modality.WINDOW_MODAL);}
        else stage.initModality(Modality.APPLICATION_MODAL);
        connection.setId("agent-scope-connection");connection.setMinWidth(0);connection.setMaxWidth(Double.MAX_VALUE);
        connection.setConverter(new StringConverter<>() {
            @Override public String toString(AgentModelSession.ConnectionChoice value) { return value==null?"":display(value); }
            @Override public AgentModelSession.ConnectionChoice fromString(String value) { throw new UnsupportedOperationException(); }
        });
        connection.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(AgentModelSession.ConnectionChoice item,boolean empty) {
                super.updateItem(item,empty);setText(empty||item==null?"":display(item));
            }
        });
        schema.setPromptText("精确 Schema（保留大小写、引号、点和非 ASCII；不 trim、不拆分）");
        schema.setTextFormatter(new TextFormatter<String>(change -> {if(change.getControlNewText().length()<=1024)return change;inputChanged();error.setText("精确 Schema 最多 1024 字符，未采纳本次编辑，旧候选已取消。");return null;}));
        objects.setId("agent-scope-objects");objects.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);
        objects.setPrefHeight(240);objects.setPlaceholder(new Label("尚未读取候选对象。"));
        objects.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(CatalogScope.ScopeObject item,boolean empty) {
                super.updateItem(item,empty);setText(empty||item==null?"":item.name()+" · "+item.kind());
            }
        });
        status.setId("agent-scope-status");error.setId("agent-scope-error");current.setId("agent-scope-current");
        selection.setId("agent-scope-selection");provenance.setId("agent-scope-provenance");
        error.getStyleClass().add("error-label");
        Label note=label(null,"只显示连接名称与类型；不显示用户名、URL、属性或凭据。读取/发送元数据必须显式勾选；预览另需独立读取/发送许可、编制计划、审阅和明确批准。");
        Label warning=label(null,"开始读取候选会立即关闭现有范围与旧对话，取消也不会恢复旧授权。应用会再次核对模型配置中的 profile 与工具 allowlist；未允许时拒绝，且不会自动修改配置。");
        note.setWrapText(true);warning.setWrapText(true);
        VBox form=new VBox(8,
                label(null,"连接（仅 Oracle/PostgreSQL）"),connection,
                label(null,"精确 Schema"),schema,preview,read,send,readPreview,sendPreview,note,
                new FlowPane(8,8,authorize,cancel),new Separator(),
                label(null,"候选对象（仅手动选择 1–20 个；不自动全选）"),objects,selection,
                new FlowPane(8,8,apply),previewHolder,new Separator(),
                label(null,"当前范围"),current,provenance,
                new FlowPane(8,8,refresh,revoke),new Separator(),warning,loadNote,status,error);
        form.setPadding(new Insets(16));
        ScrollPane scroll=new ScrollPane(form);scroll.setFitToWidth(true);scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        VBox footer=new VBox(close);footer.setPadding(new Insets(12,16,16,16));
        BorderPane root=new BorderPane(scroll);root.setBottom(footer);
        Scene scene=new Scene(root,640,820);theme.accept(scene);stage.setScene(scene);
        stage.setMinWidth(360);stage.setMinHeight(420);
        authorize.setOnAction(event -> begin());
        apply.setOnAction(event -> apply());
        refresh.setOnAction(event -> refresh());
        revoke.setOnAction(event -> revoke());
        cancel.setOnAction(event -> cancelCandidate());
        close.setOnAction(event -> requestClose());
        stage.setOnCloseRequest(event -> {event.consume();requestClose();});
        connection.valueProperty().addListener((observable,old,value) -> inputChanged());
        schema.textProperty().addListener((observable,old,value) -> inputChanged());
        read.selectedProperty().addListener((observable,old,value) -> consentChanged());
        send.selectedProperty().addListener((observable,old,value) -> consentChanged());
        readPreview.selectedProperty().addListener((o,a,b)->consentChanged());sendPreview.selectedProperty().addListener((o,a,b)->consentChanged());
        preview.selectedProperty().addListener((o,a,b)->inputChanged());
        objects.getSelectionModel().getSelectedItems().addListener((ListChangeListener<CatalogScope.ScopeObject>)change -> {
            if(syncingLoad){refreshControls();return;}
            if(load!=null&&candidate!=null&&!busy)dropLoad("选集已偏离提案对象，载入取消；请手动编制计划。");
            if(previewEditor!=null){clearPreview(true);session.cancelScopeOperation();candidate=null;objects.getItems().clear();error.setText("选集已变化，请重新读取候选。");}refreshControls();
        });
        poll.setCycleCount(Timeline.INDEFINITE);
        refreshControls();
    }

    void show() {
        requireFx();if(disposed)return;
        syncingLoad=true;
        try{
            choices=session.scopeConnections();connection.getItems().setAll(choices);
            shown=session.scopeView().orElse(null);shownKey=key(shown);
            consent=session.scopeConsent();syncingConsent=true;
            try{read.setSelected(consent.read());send.setSelected(consent.send());readPreview.setSelected(consent.readPreview());sendPreview.setSelected(consent.sendPreview());}finally{syncingConsent=false;}
            if(load!=null){
                var source=load;var choice=choices.stream().filter(c->c.id().equals(source.connectionId())).findFirst().orElse(null);
                if(choice==null)dropLoad("提案来源连接已不可用；请手动选择连接并重新授权。");
                else{
                    connection.setValue(choice);schema.setText(source.schema());preview.setSelected(true);
                    loadNote.setText("正在载入模型提案：读取候选会立即关闭当前范围与旧对话，提案随之退役；取消或失败不会恢复提案。许可仍须逐项显式勾选。");
                }
            }
        }finally{syncingLoad=false;}
        renderScope();refreshControls();stage.show();poll.play();
    }
    private void dropLoad(String message){load=null;loadNote.setText("");error.setText(message);}
    Stage stage() { return stage; }
    boolean isDisposed() { return disposed; }
    CompletableFuture<Void> disposal() { return disposedFuture.copy(); }
    CompletableFuture<?> operation() { return previewEditor!=null&&previewEditor.operation()!=null?previewEditor.operation():operation; }
    void confirmReauthorizationWith(BooleanSupplier confirmation) { confirmReauthorization=Objects.requireNonNull(confirmation); }
    void closeAfterApplicationSettlement() { dispose(false); }

    private void begin() {
        if(!readyForAuthorization())return;
        var selected=connection.getValue();
        if((shown!=null||candidate!=null)&&!confirmReauthorization.getAsBoolean())return;
        if(preview.isSelected()&&!previewProfileAllowed())return;
        clearPreview(true);var expected=revision;busy(true);
        var future=preview.isSelected()?session.beginPreviewScope(selected.id(),schema.getText(),LIMITS,consent):session.beginScope(selected.id(),schema.getText(),LIMITS,consent);operation=future;
        future.whenComplete((result,failure) -> Platform.runLater(() -> {
            if(disposed||expected!=revision){
                if(failure==null&&result!=null&&result.succeeded())session.cancelScopeCandidate(result.value().id());
                if(!disposed)busy(false);return;
            }
            if(failure!=null||result==null||!result.succeeded()) {
                var code=failure!=null?AgentModelSession.ScopeFailure.CHANGED:result.error();
                candidate=null;load=null;loadNote.setText("");objects.getItems().clear();objects.getSelectionModel().clearSelection();
                shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
                error.setText("读取候选失败（"+code+"）："+authorizationFailure(code)+" 旧范围已失效，请重新授权。");
            } else if(result.value().consentGeneration()==consent.generation()&&consent.allowed()) {
                candidate=result.value();String loadError=null;
                syncingLoad=true;
                try{
                    objects.getItems().setAll(candidate.objects());objects.getSelectionModel().clearSelection();
                    if(load!=null&&preview.isSelected()){
                        var name=load.proposal().objectName();
                        var match=candidate.objects().stream().filter(o->o.name().equals(name)).findFirst().orElse(null);
                        if(match==null||!match.kind().equals("TABLE")){load=null;loadNote.setText("");loadError="提案对象 "+name+" 已不存在或不再是 TABLE；请手动选择对象。";}
                        else objects.getSelectionModel().select(match);
                    }
                }finally{syncingLoad=false;}
                error.setText(loadError==null?"":loadError);shown=session.scopeView().orElse(null);renderScope();
            }
            busy(false);if(closeRequested)dispose(true);
        }));
    }

    private void apply() {
        if(preview.isSelected()){preparePreview();return;}
        var live=candidate;
        if(live==null||!currentInputMatches(live)||!read.isSelected()||!send.isSelected()||live.consentGeneration()!=consent.generation())return;
        var ids=selectedIds();
        if(ids.isEmpty()||ids.size()>20)return;
        busy(true);
        var future=session.applyScope(live.id(),ids,consent);operation=future;
        future.whenComplete((result,failure) -> Platform.runLater(() -> {
            if(disposed)return;
            if(failure!=null||result==null||!result.succeeded()) {
                var code=failure!=null?AgentModelSession.ScopeFailure.CHANGED:result.error();
                candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
                shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
                error.setText("应用范围失败（"+code+"）："+applyFailure(code)+" 当前无数据库范围；请重新授权。");
            } else {
                candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
                error.setText("");shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
            }
            busy(false);if(closeRequested)dispose(true);
        }));
    }

    private void refresh() {
        if(!read.isSelected()||!send.isSelected()||busy)return;
        if(preview.isSelected()){
            if(shown==null)return;connection.setValue(choices.stream().filter(c->c.id().equals(shown.connectionId())).findFirst().orElse(null));schema.setText(shown.schema());begin();return;
        }
        busy(true);
        var future=session.refreshScope(consent);operation=future;
        future.whenComplete((result,failure) -> Platform.runLater(() -> {
            if(disposed)return;
            if(failure!=null||result==null||!result.succeeded()) {
                var code=failure!=null?AgentModelSession.ScopeFailure.CHANGED:result.error();
                candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
                shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
                error.setText("刷新失败（"+code+"）："+authorizationFailure(code)+" 当前无数据库范围；请重新授权。");
            } else if(result.value().consentGeneration()==consent.generation()&&consent.allowed()) {
                candidate=result.value();
                objects.getItems().setAll(candidate.objects());objects.getSelectionModel().clearSelection();
                error.setText("");shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
            }
            busy(false);if(closeRequested)dispose(true);
        }));
    }

    private void revoke() {
        load=null;loadNote.setText("");revision=new Object();clearPreview(true);busy(true);
        var future=session.revokeScope();operation=future;
        future.whenComplete((result,failure) -> Platform.runLater(() -> {
            if(disposed)return;
            candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
            if(failure!=null||result==null||!result.succeeded()) {
                var code=failure!=null?AgentModelSession.ScopeFailure.CHANGED:result.error();
                error.setText("撤销未完成（"+code+"）："+authorizationFailure(code)+" 范围保持失效，不能继续使用。");
            } else error.setText("范围已撤销；之后的对话没有数据库工具与 Context。已经发出的请求无法撤回。");
            shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
            busy(false);if(closeRequested)dispose(true);
        }));
    }

    private void consentChanged() {
        if(syncingConsent)return;
        revision=new Object();clearPreview(true);
        consent=session.updateScopeConsent(read.isSelected(),send.isSelected(),readPreview.isSelected(),sendPreview.isSelected());
        candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
        shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
        error.setText("同意已变化，先前候选及范围已撤销；重新同意后须重新读取候选。");
        refreshControls();
    }
    private void cancelCandidate() {
        load=null;loadNote.setText("");revision=new Object();clearPreview(true);session.cancelScopeOperation();
        candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
        error.setText(session.scopeOperationPending()?"取消已请求；未结束的资源继续由原操作负责，旧范围不会恢复。":"候选已取消；当前无数据库范围。");
        shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();refreshControls();
    }

    private void inputChanged(){
        if(disposed||syncingLoad)return;revision=new Object();clearPreview(true);
        boolean dropped=load!=null;if(dropped){load=null;loadNote.setText("");}
        if(candidate!=null||busy||session.scopeOperationPending()){session.cancelScopeOperation();candidate=null;objects.getItems().clear();error.setText((dropped?"已偏离提案来源，载入取消；":"")+"连接、Schema 或模式已变化，请重新读取候选。");}
        else if(dropped)error.setText("已偏离提案来源，提案载入取消；请手动授权。");
        refreshControls();
    }
    private void clearPreview(boolean cancel){var editor=previewEditor;previewEditor=null;if(editor!=null)editor.dispose(cancel);previewHolder.getChildren().clear();}
    private boolean previewProfileAllowed(){
        var profile=session.configurationView().flatMap(v->v.settings()).map(s->s.profile()).orElse(null);var missing=new ArrayList<String>();
        if(profile==null){error.setText("请先关闭范围窗口并保存模型配置。");return false;}
        if(!profile.sendMetadata())missing.add("发送元数据");if(!profile.sendPreview())missing.add("发送预览");
        for(var tool:List.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS,SyntheticTool.PREVIEW_QUERY,SyntheticTool.GET_JOB_STATUS))if(!profile.tools().contains(tool))missing.add(tool.name());
        if(!missing.isEmpty()){error.setText("保存的模型配置尚未允许："+String.join("、",missing)+"。请关闭此窗口，在模型配置中显式勾选并保存；本窗口不会自动提升许可。");return false;}return true;
    }
    private void preparePreview(){
        var live=candidate;if(live==null||!currentInputMatches(live)||!consent.previewAllowed()||!previewProfileAllowed())return;
        var ids=selectedIds();if(ids.size()!=1||objects.getSelectionModel().getSelectedItems().stream().anyMatch(o->!o.kind().equals("TABLE")))return;
        var expected=revision;busy(true);var future=session.preparePreview(live.id(),ids,consent);operation=future;
        future.whenComplete((result,failure)->Platform.runLater(()->{
            if(disposed)return;
            if(expected!=revision||candidate!=live){busy(false);return;}
            if(failure==null&&result!=null&&result.succeeded()&&session.currentScopeCandidate(live.id())){
                int cap=session.configurationView().flatMap(v->v.settings()).map(s->Math.min(200,s.profile().budget().maxRows())).orElse(1);
                var db=connection.getValue().type();
                previewEditor=new AgentPreviewEditor(session,live,result.value(),db,cap,scope->{
                    if(disposed||candidate!=live||expected!=revision){session.revokeScope();return;}
                    clearPreview(false);candidate=null;objects.getItems().clear();error.setText("");shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();refreshControls();
                },()->{if(!disposed&&candidate==live){clearPreview(false);candidate=null;objects.getItems().clear();error.setText("计划或审阅已失效，请重新读取候选。");refreshControls();}});
                previewHolder.getChildren().setAll(previewEditor.node());error.setText("");
                if(load!=null){var proposal=load.proposal();load=null;loadNote.setText("");var problem=previewEditor.prefill(proposal);if(problem!=null)error.setText(problem);}
            }else {clearPreview(true);candidate=null;load=null;loadNote.setText("");objects.getItems().clear();error.setText("准备原始行计划失败（"+(failure==null&&result!=null?result.error():"CHANGED")+"）；请核对配置、单表选集及类型后重新授权。");}
            busy(false);
        }));
    }

    private void busy(boolean value) {
        busy=value;operation=value?operation:null;refreshControls();
    }

    private void pulse() {
        if(disposed)return;
        var next=session.scopeView().orElse(null);String key=key(next);
        if(candidate!=null){
            boolean configChanged=session.configurationView().map(v->v.revision()!=candidate.configurationRevision()).orElse(false);
            boolean applied=next!=null&&next.valid()&&next.candidateId().equals(candidate.id());
            if(configChanged||(!session.scopeOperationPending()&&!applied&&!session.currentScopeCandidate(candidate.id()))){
                revision=new Object();clearPreview(true);session.cancelScopeOperation();candidate=null;objects.getItems().clear();error.setText("候选、配置或连接已失效，请重新读取候选。");
            }
        }
        if(!Objects.equals(shownKey,key)){shownKey=key;shown=next;renderScope();}
        refreshControls();
    }

    private void refreshControls() {
        boolean active=!disposed&&session.state()==AgentModelSession.State.ACTIVE;
        boolean editable=active&&!busy&&!session.scopeOperationPending();
        connection.setDisable(!editable);schema.setDisable(!editable);read.setDisable(!active);send.setDisable(!active);readPreview.setDisable(!active);sendPreview.setDisable(!active);preview.setDisable(!editable);
        objects.setDisable(!editable||candidate==null||previewEditor!=null);
        authorize.setDisable(!editable||!readyForAuthorization());
        apply.setText(preview.isSelected()?"准备原始行计划":"应用范围");
        apply.setDisable(!editable||previewEditor!=null||!read.isSelected()||!send.isSelected()||candidate==null||candidate.consentGeneration()!=consent.generation()||!currentInputMatches(candidate)||selectedIds().size()<1||selectedIds().size()>(preview.isSelected()?1:20)||preview.isSelected()&&(!readPreview.isSelected()||!sendPreview.isSelected()||objects.getSelectionModel().getSelectedItems().stream().anyMatch(o->!o.kind().equals("TABLE"))));
        refresh.setDisable(!editable||!read.isSelected()||!send.isSelected()||shown==null||!shown.valid());
        revoke.setDisable(!active||(shown==null&&candidate==null&&!busy&&!session.scopeOperationPending()));
        cancel.setDisable(!active||(candidate==null&&!busy&&!session.scopeOperationPending()));
        close.setDisable(false);
        selection.setText(selectionText());
        if(closeRequested&&busy)status.setText("正在等待范围操作的实际结果，完成后关闭…");
        else if(!active&&!disposed)status.setText("应用正在退出，范围操作已暂停。");
        else if(busy)status.setText("正在处理候选或范围；旧范围与旧对话不保持可用…");
        else if(previewEditor!=null)status.setText("原始行预览：编辑计划 → 生成审阅 → 明确批准。尚未执行业务 SELECT。");
        else if(candidate!=null)status.setText(preview.isSelected()?"候选已就绪；请手动选择一个 TABLE 后准备计划。":"候选已就绪；请手动选择 1–20 个对象后应用。");
        else if(shown!=null&&!shown.valid())status.setText("范围已失效，请重新授权。");
        else if(shown!=null)status.setText("范围已生效；刷新会清空选集并要求重新确认。");
        else status.setText("未应用数据库范围；未授权不创建数据库工具或 Context。");
    }

    private boolean readyForAuthorization() {
        return !disposed&&session.state()==AgentModelSession.State.ACTIVE&&!busy
                &&connection.getValue()!=null&&!schema.getText().isEmpty()&&read.isSelected()&&send.isSelected()&&(!preview.isSelected()||readPreview.isSelected()&&sendPreview.isSelected());
    }
    private boolean currentInputMatches(AgentModelSession.ScopeCandidate live) {
        var selected=connection.getValue();
        return selected!=null&&selected.id().equals(live.connectionId())&&schema.getText().equals(live.schema());
    }
    private List<String> selectedIds() {
        return objects.getSelectionModel().getSelectedItems().stream().map(CatalogScope.ScopeObject::id).toList();
    }
    private String selectionText() {
        if(candidate==null)return "";
        int count=selectedIds().size();
        String base="候选："+connectionDisplay(candidate.connectionId())+" · Schema "+candidate.schema()+" · 目录共 "+candidate.objects().size()+" 个对象 · 已选 "+count+" / 上限 "+(preview.isSelected()?1:20);
        if(!currentInputMatches(candidate))return base+" · 连接或 Schema 已更改，请重新读取候选";
        return base;
    }
    private void renderScope() {
        var scope=shown;
        if(scope==null)current.setText("未应用数据库范围。");
        else if(!scope.valid())current.setText("范围已失效，请重新授权。");
        else current.setText("连接 "+connectionDisplay(scope.connectionId())+" · Schema "+scope.schema()+" · "+scope.objects().size()+" 个对象 · 工具 "+toolNames(scope));
        provenance.setText(scope==null||!scope.valid()?"":"来源 "+scope.provenanceLabel()+" / "+scope.provenanceVersion()+" · 观察时间 "+scope.observedAt()+" · Context "+scope.contexts().size()+" 块");
    }
    private String connectionDisplay(String id) {
        return choices.stream().filter(choice -> choice.id().equals(id)).map(AgentScopeDialog::display).findFirst().orElse("已授权连接");
    }
    private static String toolNames(AgentModelSession.ScopeView scope) {
        return scope.definitions().isEmpty()?"无":String.join(", ",scope.definitions().stream().map(definition -> definition.name()).toList());
    }
    private static String display(AgentModelSession.ConnectionChoice choice) {
        return choice.name()+" · "+(choice.type()==DbType.ORACLE?"Oracle":"PostgreSQL");
    }
    private static String key(AgentModelSession.ScopeView view) {
        return view==null?null:view.id()+"|"+view.valid()+"|"+view.conversationId()+"|"+view.objects().size()+"|"+view.observedAt();
    }
    private static String authorizationFailure(AgentModelSession.ScopeFailure code) {
        return switch(code) {
            case AUTHORIZATION -> "连接不可用、缺少 provider 或读取权限；未保留任何候选。";
            case CHANGED -> "授权或连接已变化；未恢复旧授权。";
            case BUSY -> "仍有运行或收尾未完成，请稍后再试。";
            case CANCELLED -> "操作已取消；未保留部分结果。";
            case TIMEOUT -> "读取超时；未保留部分结果。";
            case DIRECTORY_LIMIT -> "目录超过有界上限；未把部分列表当完整范围。";
            case STRUCTURE_LIMIT -> "对象结构超过上限；未安装部分语义。";
            case INVALID_METADATA -> "Schema 或元数据无效；未保留部分结果。";
            case READ_FAILED -> "读取元数据失败；未保留部分结果。";
            case ARGUMENTS -> "参数无效：需要非空精确 Schema。";
            case CONFIG_CHANGED -> "模型配置已变化；请重新读取候选。";
            case CLOSED -> "应用正在退出，范围操作已暂停。";
            default -> "范围超过宿主限制；未安装部分语义。";
        };
    }
    private static String applyFailure(AgentModelSession.ScopeFailure code) {
        if(code==AgentModelSession.ScopeFailure.AUTHORIZATION)
            return "当前 AgentProfile 未允许发送元数据或未包含 search_catalog/describe_objects；不会自动修改配置。";
        return switch(code) {
            case ARGUMENTS -> "选集必须为 1–20 个精确候选对象，且不能为空。";
            case BUSY -> "仍有运行或收尾未完成，请稍后再试。";
            case TIMEOUT -> "结构读取超时；未安装部分语义。";
            case STRUCTURE_LIMIT -> "所选对象结构超过上限；未安装部分语义。";
            case INVALID_METADATA -> "所选对象结构不完整或类型不可见；未安装部分语义。";
            case CONFIG_CHANGED,CHANGED -> "授权或配置已变化；请重新读取候选。";
            case CLOSED -> "应用正在退出，范围操作已暂停。";
            default -> "候选不可用或读取失败；未安装部分语义。";
        };
    }
    private void requestClose() {
        session.cancelScopeOperation();
        dispose(true);
    }
    private void dispose(boolean cancelCandidate) {
        if(disposed)return;disposed=true;poll.stop();stage.hide();
        clearPreview(cancelCandidate);candidate=null;load=null;loadNote.setText("");
        if(cancelCandidate)session.cancelScopeOperation();
        objects.getItems().clear();objects.getSelectionModel().clearSelection();schema.clear();current.setText("");provenance.setText("");selection.setText("");error.setText("");
        disposedFuture.complete(null);
    }
    private boolean confirmReauthorization() {
        Alert alert=new Alert(Alert.AlertType.CONFIRMATION,
                "读取新的候选会立即关闭当前范围、旧对话和旧工具；取消或失败也不会恢复。继续？",ButtonType.OK,ButtonType.CANCEL);
        alert.initOwner(stage);alert.getDialogPane().getStylesheets().setAll(stage.getScene().getStylesheets());
        return alert.showAndWait().orElse(ButtonType.CANCEL)==ButtonType.OK;
    }
    private static void requireFx() { if(!Platform.isFxApplicationThread())throw new IllegalStateException("FX_THREAD_REQUIRED"); }
    private static Label label(String id,String value) {var label=new Label(value);label.setId(id);label.setWrapText(true);label.setMinWidth(0);label.setMaxWidth(Double.MAX_VALUE);return label;}
    private static Button button(String id,String value) {var button=new Button(value);button.setId(id);return button;}
    private static CheckBox check(String id,String value) {var check=new CheckBox(value);check.setId(id);check.setWrapText(true);return check;}
    private static TextField text(String id) {var field=new TextField();field.setId(id);return field;}
}
