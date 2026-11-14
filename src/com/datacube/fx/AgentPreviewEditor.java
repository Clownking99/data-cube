package com.datacube.fx;

import com.datacube.agent.catalog.*;
import com.datacube.agent.catalog.PreviewPlans.*;
import com.datacube.agent.protocol.StrictJson;
import com.datacube.spi.model.DbType;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** One local draft/review inside the owned scope window. No additional Stage, JDBC or executor. */
final class AgentPreviewEditor {
    private record Field(StrictJson.Value row,String id,String name,String type,String kind){@Override public String toString(){return name+" · "+type+" · "+kind;}}
    private static final class InvalidField extends RuntimeException {InvalidField(String message){super(message,null,false,false);}}
    private final AgentModelSession session;
    private final AgentModelSession.ScopeCandidate candidate;
    private final DbType db;
    private final int maxRows;
    private final Consumer<AgentModelSession.ScopeView> applied;
    private final Runnable invalid;
    private final VBox root=new VBox(10),form=new VBox(8),conditionsBox=new VBox(8),sortBox=new VBox(8);
    private final ListView<Field> projection=new ListView<>();
    private final List<Field> fields;
    // JavaFX selectedItems follows list index, not the proposed projection order.
    private final List<Field> projectionOrder=new ArrayList<>();
    private final Label projectionSummary=wrap("");
    private final List<ConditionRow> conditions=new ArrayList<>();
    private final List<SortRow> sorts=new ArrayList<>();
    private final TextField rows=new TextField();
    private final Button review=new Button("生成审阅"),approve=new Button("批准此预览计划并开启新对话"),back=new Button("返回编辑（废弃审阅）"),
            addCondition=new Button("添加条件"),addSort=new Button("添加排序");
    private final Label status=new Label(),error=new Label();
    private final TextArea reviewText=new TextArea();
    private CatalogPreview.Review ticket;
    private Object revision=new Object();
    private CompletableFuture<?> operation;
    private boolean busy,disposed;
    private long serial;
    AgentPreviewEditor(AgentModelSession session,AgentModelSession.ScopeCandidate candidate,CatalogPreview.Prepared prepared,DbType db,int maxRows,
                       Consumer<AgentModelSession.ScopeView> applied,Runnable invalid){
        this.session=session;this.candidate=candidate;this.db=db;this.maxRows=maxRows;this.applied=applied;this.invalid=invalid;
        var columnRows=field(prepared.objects().at(0),"columns");var collected=new ArrayList<Field>();
        for(int i=0;i<columnRows.size();i++){var column=columnRows.at(i);String kind;
            try{kind=CatalogPreview.valueKind(db,column);}catch(RuntimeException unsupported){kind="本片不支持";}
            collected.add(new Field(column,field(column,"column_id").string(),field(column,"name").string(),field(column,"type").string(),kind));}
        fields=List.copyOf(collected);object=prepared.objects().at(0);
        root.setId("agent-preview-editor");projection.setMinWidth(0);reviewText.setMinWidth(0);rows.setMinWidth(0);projection.setId("agent-preview-projection");projection.getItems().setAll(fields);projection.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);projection.setPrefHeight(150);
        rows.setId("agent-preview-rows");rows.setPromptText("必填整数：1–"+maxRows+"（保存配置与服务上限求交）");
        review.setId("agent-preview-review");approve.setId("agent-preview-approve");back.setId("agent-preview-edit");addCondition.setId("agent-preview-add-condition");addSort.setId("agent-preview-add-sort");
        status.setId("agent-preview-status");status.setMinWidth(0);error.setMinWidth(0);error.setId("agent-preview-error");error.setWrapText(true);error.getStyleClass().add("error-label");
        reviewText.setId("agent-preview-review-text");reviewText.setEditable(false);reviewText.setWrapText(true);reviewText.setPrefRowCount(16);
        form.getChildren().addAll(wrap("用户批准的原始行预览 · RAW_ROWS 单表。手动选列，不支持任意 SQL、JOIN、聚合或导出。"),
                wrap("列（手动选择 1–32 个；不自动全选）"),projection,projectionSummary,wrap("条件（最多 32 个，IS_NULL/IS_NOT_NULL 不绑定值）"),conditionsBox,addCondition,
                wrap("排序（最多 8 个，不重复字段）"),sortBox,addSort,wrap("最大保留行数（1–"+maxRows+"；超限拒绝，不截断输入）"),rows);
        root.getChildren().addAll(form,new FlowPane(8,8,review,back),status,error,wrap("本地可信审阅（SQL/绑定不会作为元数据发送）"),reviewText,approve);
        projectionSummary.setId("agent-preview-projection-order");
        projection.getSelectionModel().getSelectedItems().addListener((ListChangeListener<Field>)change->{
            var selected=projection.getSelectionModel().getSelectedItems();
            projectionOrder.retainAll(selected);
            for(var field:selected)if(!projectionOrder.contains(field))projectionOrder.add(field);
            projectionSummary.setText(projectionOrder.isEmpty()?"":"输出列顺序："+String.join("、",projectionOrder.stream().map(Field::name).toList()));
            changed();
        });rows.textProperty().addListener((o,a,b)->changed());
        addCondition.setOnAction(e->{if(conditions.size()>=32)return;var row=new ConditionRow(serial++);conditions.add(row);conditionsBox.getChildren().add(row.node);changed();});
        addSort.setOnAction(e->{if(sorts.size()>=8)return;var row=new SortRow(serial++);sorts.add(row);sortBox.getChildren().add(row.node);changed();});
        back.setOnAction(e->changed());review.setOnAction(e->review());approve.setOnAction(e->approve());controls();
    }
    VBox node(){return root;}
    CompletableFuture<?> operation(){return operation;}
    /** All-or-nothing: every name resolves and every value re-parses before any control is set. */
    String prefill(CatalogPreview.Proposal proposal){
        if(disposed)return "编辑器已关闭，无法载入提案。";
        var projectionFields=new ArrayList<Field>();
        for(String name:proposal.projection()){
            var field=field(name);if(field==null)return "提案投影列 "+name+" 已不存在；请手动编制计划。";
            if(!supported(field))return "提案投影列 "+name+" 的类型已不再支持原始行预览；请手动编制计划。";
            projectionFields.add(field);
        }
        var conditionFields=new ArrayList<Field>();
        for(var condition:proposal.conditions()){
            var field=field(condition.columnName());if(field==null)return "提案条件列 "+condition.columnName()+" 已不存在；请手动编制计划。";
            if(!supported(field))return "提案条件列 "+condition.columnName()+" 的类型已不再支持原始行预览；请手动编制计划。";
            if(condition.valueText()!=null)try{CatalogPreview.parseValue(db,field.row(),condition.valueText());}catch(RuntimeException invalid){return "提案条件列 "+condition.columnName()+" 的值不再符合当前类型；请手动编制计划。";}
            conditionFields.add(field);
        }
        var orderFields=new ArrayList<Field>();
        for(var sort:proposal.order()){
            var field=field(sort.columnName());if(field==null)return "提案排序列 "+sort.columnName()+" 已不存在；请手动编制计划。";
            if(!supported(field))return "提案排序列 "+sort.columnName()+" 的类型已不再支持原始行预览；请手动编制计划。";
            orderFields.add(field);
        }
        if(proposal.maxRows()>maxRows)return "提案行限 "+proposal.maxRows()+" 超过当前上限 "+maxRows+"；请手动编制计划。";
        for(var field:projectionFields)projection.getSelectionModel().select(field);
        for(int i=0;i<proposal.conditions().size();i++){
            var condition=proposal.conditions().get(i);var row=new ConditionRow(serial++);conditions.add(row);conditionsBox.getChildren().add(row.node);
            row.column.setValue(conditionFields.get(i));row.operator.setValue(condition.operator());if(condition.valueText()!=null)row.text.setText(condition.valueText());
        }
        for(int i=0;i<proposal.order().size();i++){
            var sort=proposal.order().get(i);var row=new SortRow(serial++);sorts.add(row);sortBox.getChildren().add(row.node);
            row.column.setValue(orderFields.get(i));row.direction.setValue(sort.direction());
        }
        rows.setText(Integer.toString(proposal.maxRows()));
        return null;
    }
    private Field field(String name){return fields.stream().filter(f->f.name().equals(name)).findFirst().orElse(null);}
    private boolean supported(Field field){try{CatalogPreview.valueKind(db,field.row());return true;}catch(RuntimeException unsupported){return false;}}
    private void changed(){
        if(disposed)return;revision=new Object();ticket=null;reviewText.clear();error.setText("");
        session.editPreview(candidate.id());
        // If approval won its backend linearization but its FX acknowledgement is late, editing retires it.
        retireUnacknowledged();status.setText("计划已编辑；必须重新生成审阅并明确批准。");controls();
    }
    private void retireUnacknowledged(){session.scopeView().filter(v->v.candidateId().equals(candidate.id())).ifPresent(v->session.revokeScope());}
    private CatalogPreview.Draft draft(){
        var selected=projectionOrder;
        if(selected.isEmpty()||selected.size()>32)throw new InvalidField("投影列：请明确选择 1–32 个字段。");
        for(var value:selected)try{CatalogPreview.valueKind(db,value.row());}catch(RuntimeException unsupported){throw new InvalidField("投影列："+value.name()+" 的类型不支持原始行预览。");}
        int cap;try{if(!rows.getText().matches("[0-9]+"))throw new NumberFormatException();cap=Integer.parseInt(rows.getText());if(cap<1||cap>maxRows)throw new NumberFormatException();}catch(RuntimeException invalid){throw new InvalidField("最大保留行数：请输入 1–"+maxRows+" 的整数，不增加或截断预算。");}
        var predicates=new ArrayList<Condition>();for(int i=0;i<conditions.size();i++)predicates.add(conditions.get(i).value(i+1));
        var order=new ArrayList<Sort>();var seen=new HashSet<String>();for(int i=0;i<sorts.size();i++){var sort=sorts.get(i).value(i+1);if(!seen.add(sort.columnId()))throw new InvalidField("排序：同一字段不能重复。");order.add(sort);}
        return new CatalogPreview.Draft(field(candidateObject(),"object_id").string(),selected.stream().map(Field::id).toList(),predicates,order,cap);
    }
    private StrictJson.Value object;
    private StrictJson.Value candidateObject(){return object;}
    private void review(){
        if(busy||disposed)return;CatalogPreview.Draft draft;
        try{draft=draft();}catch(InvalidField invalid){error.setText(invalid.getMessage());return;}catch(RuntimeException invalid){error.setText("计划字段不符合受控预览限制，请检查列、条件和行数。");return;}
        ticket=null;reviewText.clear();var expected=revision;busy=true;error.setText("");status.setText("正在编译可信审阅；尚未批准或查询业务行。");controls();
        var future=session.reviewPreview(candidate.id(),draft,session.scopeConsent());operation=future;
        future.whenComplete((result,failure)->Platform.runLater(()->{
            if(disposed)return;busy=false;operation=null;
            if(expected==revision&&failure==null&&result!=null&&result.succeeded()&&session.currentScopeCandidate(candidate.id())){
                ticket=result.value();reviewText.setText(reviewText(ticket));status.setText("请核对实际 SQL、规范绑定、范围和预算；票据最长 10 分钟，仅可批准一次。");
            }else {ticket=null;reviewText.clear();status.setText("审阅未应用。");error.setText("审阅已失效或超出限制（"+(failure==null&&result!=null?result.error():"CHANGED")+"）；重新读取候选后再审阅。");}
            controls();if(!session.currentScopeCandidate(candidate.id()))invalid.run();
        }));
    }
    private void approve(){
        if(busy||disposed||ticket==null)return;var expected=revision;var reviewed=ticket;busy=true;controls();
        var future=session.approvePreview(candidate.id(),reviewed,session.scopeConsent());operation=future;
        future.whenComplete((result,failure)->Platform.runLater(()->{
            if(disposed)return;busy=false;operation=null;
            if(expected==revision&&failure==null&&result!=null&&result.succeeded()&&result.value().valid())applied.accept(result.value());
            else {retireUnacknowledged();ticket=null;reviewText.clear();error.setText("批准未应用或已失效；请重新读取候选并审阅。");controls();invalid.run();}
        }));
    }
    private void controls(){form.setDisable(busy||ticket!=null||disposed);review.setDisable(busy||disposed);approve.setDisable(busy||disposed||ticket==null);back.setDisable(disposed);addCondition.setDisable(conditions.size()>=32);addSort.setDisable(sorts.size()>=8);}
    void dispose(boolean cancel){if(disposed)return;if(cancel){session.editPreview(candidate.id());retireUnacknowledged();}disposed=true;ticket=null;reviewText.clear();for(var condition:conditions)condition.text.clear();projection.getItems().clear();projectionOrder.clear();projectionSummary.setText("");rows.clear();conditions.clear();sorts.clear();conditionsBox.getChildren().clear();sortBox.getChildren().clear();object=null;}
    private final class ConditionRow {
        final ComboBox<Field> column=new ComboBox<>();final ComboBox<Operator> operator=new ComboBox<>();final TextArea text=new TextArea();final VBox node=new VBox(6);
        ConditionRow(long index){
            column.setId("agent-preview-condition-column-"+index);operator.setId("agent-preview-condition-operator-"+index);text.setId("agent-preview-condition-value-"+index);
            text.setMinWidth(0);text.setPrefRowCount(2);text.setWrapText(true);text.setTextFormatter(new TextFormatter<String>(change->{if(change.getControlNewText().length()<=4096)return change;changed();error.setText("条件值：最多 4096 字符，未采纳本次编辑。");return null;}));
            column.getItems().setAll(fields);operator.getItems().setAll(Operator.values());operator.setValue(Operator.EQ);column.setMinWidth(0);column.setMaxWidth(Double.MAX_VALUE);text.setPromptText("明确类型值（不 trim）；布尔 true/false；时间 2026-10-24T01:02:03");
            var remove=new Button("删除条件");remove.setOnAction(e->{conditions.remove(this);conditionsBox.getChildren().remove(node);changed();});node.getChildren().addAll(column,new FlowPane(8,8,operator,remove),text);
            column.valueProperty().addListener((o,a,b)->{if(b!=null)text.setPromptText(switch(b.kind()){case "DATE"->"YYYY-MM-DD（有效日历日期）";case "TIMESTAMP"->"YYYY-MM-DDTHH:mm:ss[.ffffff]，无时区；Oracle DATE 保留时分秒且不接受小数秒";case "BOOLEAN"->"只接受精确 true 或 false";case "TEXT"->"保留空格、换行与 Unicode；Oracle 文本不接受空串";case "DECIMAL"->"精确十进制；按字段精度/标度校验，不舍入";case "INT16","INT32","INT64"->"精确整数，不接受空格或小数";default->"该字段类型不支持预览";});changed();});operator.valueProperty().addListener((o,a,b)->{text.setDisable(b==Operator.IS_NULL||b==Operator.IS_NOT_NULL);changed();});text.textProperty().addListener((o,a,b)->changed());
        }
        Condition value(int index){var selected=column.getValue();if(selected==null||operator.getValue()==null)throw new InvalidField("条件第 "+index+" 行：请选择字段和操作。");
            try{return new Condition(selected.id(),operator.getValue(),operator.getValue()==Operator.IS_NULL||operator.getValue()==Operator.IS_NOT_NULL?null:CatalogPreview.parseValue(db,selected.row(),text.getText()));}
            catch(RuntimeException invalid){throw new InvalidField("条件第 "+index+" 行（"+selected.name()+" / "+selected.type()+"）：值的格式、精度、长度或类型不符合限制；Oracle DATE 使用无时区时间戳，Oracle 文本不接受空串。");}}
    }
    private final class SortRow {
        final ComboBox<Field> column=new ComboBox<>();final ComboBox<Direction> direction=new ComboBox<>();final VBox node=new VBox(6);
        SortRow(long index){column.setId("agent-preview-sort-column-"+index);direction.setId("agent-preview-sort-direction-"+index);column.getItems().setAll(fields);direction.getItems().setAll(Direction.values());direction.setValue(Direction.ASC);column.setMinWidth(0);column.setMaxWidth(Double.MAX_VALUE);
            var remove=new Button("删除排序");remove.setOnAction(e->{sorts.remove(this);sortBox.getChildren().remove(node);changed();});node.getChildren().addAll(column,new FlowPane(8,8,direction,remove));column.valueProperty().addListener((o,a,b)->changed());direction.valueProperty().addListener((o,a,b)->changed());}
        Sort value(int index){if(column.getValue()==null||direction.getValue()==null)throw new InvalidField("排序第 "+index+" 行：请选择字段和方向。");return new Sort(column.getValue().id(),direction.getValue());}
    }
    private static String reviewText(CatalogPreview.Review ticket){
        var details=ticket.details();var envelope=field(details,"review");var plan=field(envelope,"plans").at(0);var description=field(plan,"description");
        return "连接："+field(details,"connection_name").string()+" / "+field(details,"database_type").string()+"\n精确 Schema："+field(description,"schema").string()+"\n精确表："+field(description,"table").string()+
                "\n用途：RAW_ROWS 用户批准的原始行预览（不校核业务指标）\n实际编译 SQL：\n"+field(description,"sql").string()+"\n规范类型绑定：\n"+json(field(description,"bindings"))+
                "\n计划/字段/结构观察：\n"+json(field(description,"plan"))+"\n来源："+json(field(description,"source"))+"\n完整本地指纹："+field(plan,"fingerprint").string()+
                "\n预算与版本（绑定值不作为元数据发送）：\n"+json(details);
    }
    private static StrictJson.Value field(StrictJson.Value value,String name){return value.field(name).orElseThrow();}
    private static String json(StrictJson.Value value){return new String(value.utf8(262144),StandardCharsets.UTF_8);}
    private static Label wrap(String text){var label=new Label(text);label.setWrapText(true);label.setMaxWidth(Double.MAX_VALUE);return label;}
}
