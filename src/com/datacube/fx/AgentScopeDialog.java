package com.datacube.fx;

import com.datacube.agent.catalog.AgentCatalogService;
import com.datacube.agent.catalog.CatalogScope;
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
    private final CheckBox read=check("agent-scope-read","允许读取所选连接的元数据");
    private final CheckBox send=check("agent-scope-send","允许将元数据上下文发送给模型服务");
    private final Button authorize=button("agent-scope-authorize","读取候选对象"),apply=button("agent-scope-apply","应用范围"),
            refresh=button("agent-scope-refresh","刷新目录"),revoke=button("agent-scope-revoke","撤销范围"),
            cancel=button("agent-scope-cancel","取消候选"),close=button("agent-scope-close","关闭");
    private final ListView<CatalogScope.ScopeObject> objects=new ListView<>();
    private final Label status=label("agent-scope-status",""),error=label("agent-scope-error",""),
            current=label("agent-scope-current",""),selection=label("agent-scope-selection",""),
            provenance=label("agent-scope-provenance","");
    private final Timeline poll=new Timeline(new KeyFrame(Duration.millis(120),event -> pulse()));
    private final CompletableFuture<Void> disposedFuture=new CompletableFuture<>();
    private List<AgentModelSession.ConnectionChoice> choices=List.of();
    private AgentModelSession.ScopeCandidate candidate;
    private AgentModelSession.ScopeView shown;
    private String shownKey;
    private CompletableFuture<?> operation;
    private boolean busy,disposed,closeRequested,syncingConsent;
    private AgentModelSession.ScopeConsent consent;
    private BooleanSupplier confirmReauthorization=this::confirmReauthorization;

    AgentScopeDialog(AgentModelSession session,Window owner,Consumer<Scene> theme) {
        this.session=Objects.requireNonNull(session);consent=session.scopeConsent();
        stage.setTitle("数据库范围");
        if(owner!=null){stage.initOwner(owner);stage.initModality(Modality.WINDOW_MODAL);}
        else stage.initModality(Modality.APPLICATION_MODAL);
        connection.setId("agent-scope-connection");connection.setMaxWidth(Double.MAX_VALUE);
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
        schema.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length()<=1024?change:null));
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
        Label note=label(null,"只显示连接名称与类型；不显示用户名、URL、属性或凭据。读取/发送元数据必须显式勾选；本版不提供预览许可。");
        Label warning=label(null,"开始读取候选会立即关闭现有范围与旧对话，取消也不会恢复旧授权。应用会再次核对模型配置中的 profile 与工具 allowlist；未允许时拒绝，且不会自动修改配置。");
        note.setWrapText(true);warning.setWrapText(true);
        VBox form=new VBox(8,
                label(null,"连接（仅 Oracle/PostgreSQL）"),connection,
                label(null,"精确 Schema"),schema,read,send,note,
                new FlowPane(8,8,authorize,cancel),new Separator(),
                label(null,"候选对象（仅手动选择 1–20 个；不自动全选）"),objects,selection,
                new FlowPane(8,8,apply),new Separator(),
                label(null,"当前范围"),current,provenance,
                new FlowPane(8,8,refresh,revoke),new Separator(),warning,status,error);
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
        connection.valueProperty().addListener((observable,old,value) -> refreshControls());
        schema.textProperty().addListener((observable,old,value) -> refreshControls());
        read.selectedProperty().addListener((observable,old,value) -> consentChanged());
        send.selectedProperty().addListener((observable,old,value) -> consentChanged());
        objects.getSelectionModel().getSelectedItems().addListener((ListChangeListener<CatalogScope.ScopeObject>)change -> refreshControls());
        poll.setCycleCount(Timeline.INDEFINITE);
        refreshControls();
    }

    void show() {
        requireFx();if(disposed)return;
        choices=session.scopeConnections();connection.getItems().setAll(choices);
        shown=session.scopeView().orElse(null);shownKey=key(shown);
        consent=session.scopeConsent();syncingConsent=true;
        try{read.setSelected(consent.read());send.setSelected(consent.send());}finally{syncingConsent=false;}
        renderScope();refreshControls();stage.show();poll.play();
    }
    Stage stage() { return stage; }
    boolean isDisposed() { return disposed; }
    CompletableFuture<Void> disposal() { return disposedFuture.copy(); }
    CompletableFuture<?> operation() { return operation; }
    void confirmReauthorizationWith(BooleanSupplier confirmation) { confirmReauthorization=Objects.requireNonNull(confirmation); }
    void closeAfterApplicationSettlement() { dispose(false); }

    private void begin() {
        if(!readyForAuthorization())return;
        var selected=connection.getValue();
        if((shown!=null||candidate!=null)&&!confirmReauthorization.getAsBoolean())return;
        busy(true);
        var future=session.beginScope(selected.id(),schema.getText(),LIMITS,consent);operation=future;
        future.whenComplete((result,failure) -> Platform.runLater(() -> {
            if(disposed){
                if(failure==null&&result!=null&&result.succeeded())session.cancelScopeCandidate(result.value().id());
                return;
            }
            if(failure!=null||result==null||!result.succeeded()) {
                var code=failure!=null?AgentModelSession.ScopeFailure.CHANGED:result.error();
                candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
                shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
                error.setText("读取候选失败（"+code+"）："+authorizationFailure(code)+" 旧范围已失效，请重新授权。");
            } else if(result.value().consentGeneration()==consent.generation()&&consent.allowed()) {
                candidate=result.value();
                objects.getItems().setAll(candidate.objects());objects.getSelectionModel().clearSelection();
                error.setText("");shown=session.scopeView().orElse(null);renderScope();
            }
            busy(false);if(closeRequested)dispose(true);
        }));
    }

    private void apply() {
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
        busy(true);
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
        consent=session.updateScopeConsent(read.isSelected(),send.isSelected());
        candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
        shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();
        error.setText("同意已变化，先前候选及范围已撤销；重新同意后须重新读取候选。");
        refreshControls();
    }
    private void cancelCandidate() {
        session.cancelScopeOperation();
        candidate=null;objects.getItems().clear();objects.getSelectionModel().clearSelection();
        error.setText(session.scopeOperationPending()?"取消已请求；未结束的资源继续由原操作负责，旧范围不会恢复。":"候选已取消；当前无数据库范围。");
        shown=session.scopeView().orElse(null);shownKey=key(shown);renderScope();refreshControls();
    }

    private void busy(boolean value) {
        busy=value;operation=value?operation:null;refreshControls();
    }

    private void pulse() {
        if(disposed)return;
        var next=session.scopeView().orElse(null);String key=key(next);
        if(!Objects.equals(shownKey,key)){shownKey=key;shown=next;renderScope();}
        refreshControls();
    }

    private void refreshControls() {
        boolean active=!disposed&&session.state()==AgentModelSession.State.ACTIVE;
        boolean editable=active&&!busy;
        connection.setDisable(!editable);schema.setDisable(!editable);read.setDisable(!active);send.setDisable(!active);
        objects.setDisable(!editable||candidate==null);
        authorize.setDisable(!editable||!readyForAuthorization());
        apply.setDisable(!editable||!read.isSelected()||!send.isSelected()||candidate==null||candidate.consentGeneration()!=consent.generation()||!currentInputMatches(candidate)||selectedIds().size()<1||selectedIds().size()>20);
        refresh.setDisable(!editable||!read.isSelected()||!send.isSelected()||shown==null||!shown.valid());
        revoke.setDisable(!active||(shown==null&&candidate==null&&!busy&&!session.scopeOperationPending()));
        cancel.setDisable(!active||(candidate==null&&!busy&&!session.scopeOperationPending()));
        close.setDisable(false);
        selection.setText(selectionText());
        if(closeRequested&&busy)status.setText("正在等待范围操作的实际结果，完成后关闭…");
        else if(!active&&!disposed)status.setText("应用正在退出，范围操作已暂停。");
        else if(busy)status.setText("正在处理候选或范围；旧范围与旧对话不保持可用…");
        else if(candidate!=null)status.setText("候选已就绪；请手动选择 1–20 个对象后应用。");
        else if(shown!=null&&!shown.valid())status.setText("范围已失效，请重新授权。");
        else if(shown!=null)status.setText("范围已生效；刷新会清空选集并要求重新确认。");
        else status.setText("未应用数据库范围；未授权不创建数据库工具或 Context。");
    }

    private boolean readyForAuthorization() {
        return !disposed&&session.state()==AgentModelSession.State.ACTIVE&&!busy
                &&connection.getValue()!=null&&!schema.getText().isEmpty()&&read.isSelected()&&send.isSelected();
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
        String base="候选："+connectionDisplay(candidate.connectionId())+" · Schema "+candidate.schema()+" · 目录共 "+candidate.objects().size()+" 个对象 · 已选 "+count+" / 上限 20";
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
        candidate=null;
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
