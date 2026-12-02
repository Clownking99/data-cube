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
    private final Consumer<String> invalid;
    private final AgentExportForm export;
    private final AgentTemplateForm template;
    private final AgentTemplateForm.Choose chooseTemplate;
    private final VBox rawInputs=new VBox(8);
    private boolean templatePending;
    private CatalogExport.Review exportTicket;
    private final VBox root=new VBox(10),form=new VBox(8),conditionsBox=new VBox(8),sortBox=new VBox(8);
    private final CheckBox aggregateMode = new CheckBox("统计单表数据");
    private enum Measure {
        COUNT_ROWS("行数", "row_count", "每行计一次。"),
        COUNT_NON_NULL("列的非空值个数", "non_null_count", "只计所选列非空的行，列值全空为 0。"),
        SUM_EXACT("列的精确和", "exact_sum", "累加所选列的非空值，列值全空返回 NULL。无法保证精度时拒绝返回结果。");

        final String label, outputId, rule;
        Measure(String label, String outputId, String rule) {
            this.label = label;
            this.outputId = outputId;
            this.rule = rule;
        }
        @Override public String toString() { return label; }
    }
    private final CheckBox limitTime = new CheckBox("限定源时间范围");
    private final ComboBox<Field> timeColumn = new ComboBox<>();
    private final TextField timeStart = new TextField(), timeEnd = new TextField(), timeZone = new TextField();
    private final CheckBox groupBy = new CheckBox("按字段分组");
    private final ComboBox<Field> groupColumn = new ComboBox<>();
    private final TextField groupLimit = new TextField();
    private final ComboBox<Measure> measure = new ComboBox<>();
    private final ComboBox<Field> measureColumn = new ComboBox<>();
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
    private final Runnable earlierExportSaved;
    private final Label status=new Label(),error=new Label();
    private final TextArea reviewText=new TextArea();
    private CatalogPreview.Review ticket;
    private Object revision=new Object();
    private CompletableFuture<?> operation;
    private boolean busy,disposed;
    private long serial;
    AgentPreviewEditor(AgentModelSession session,AgentModelSession.ScopeCandidate candidate,CatalogPreview.Prepared prepared,DbType db,int maxRows,
                       Consumer<AgentModelSession.ScopeView> applied,Consumer<String> invalid,AgentTemplateForm.Choose chooseTemplate,
                       Runnable earlierExportSaved) {
        this.earlierExportSaved=earlierExportSaved;
        this.chooseTemplate=chooseTemplate;
        template=new AgentTemplateForm(this::changed);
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
        export = new AgentExportForm(this::changed);
        export.enabled.selectedProperty().addListener((obs, oldValue, newValue) -> changed());
        export.approve.setOnAction(event -> approveExport());
        approve.visibleProperty().bind(export.enabled.selectedProperty().not());
        approve.managedProperty().bind(approve.visibleProperty());
        var previewLimit = new VBox(6, wrap("最大保留行数（1–"+maxRows+"）"), rows);
        previewLimit.visibleProperty().bind(export.enabled.selectedProperty().not());
        previewLimit.managedProperty().bind(previewLimit.visibleProperty());
        var rawForm = new VBox(8);
        aggregateMode.setId("agent-preview-count-rows");
        rawForm.visibleProperty().bind(aggregateMode.selectedProperty().not());
        rawForm.managedProperty().bind(rawForm.visibleProperty());
        aggregateMode.selectedProperty().addListener((observable, previous, selected) -> {
            if (selected) export.enabled.setSelected(false);
            changed();
        });
        form.getChildren().addAll(aggregateMode, aggregateControls(), rawForm);
        rawInputs.getChildren().addAll(
                wrap("列（手动选择 1–32 个；不自动全选）"),projection,projectionSummary,wrap("条件（最多 32 个，IS_NULL/IS_NOT_NULL 不绑定值）"),conditionsBox,addCondition,
                wrap("排序（最多 8 个，不重复字段）"),sortBox,addSort,previewLimit);
        rawInputs.visibleProperty().bind(template.fields.visibleProperty().not());
        rawInputs.managedProperty().bind(rawInputs.visibleProperty());
        aggregateMode.visibleProperty().bind(template.fields.visibleProperty().not());
        aggregateMode.managedProperty().bind(aggregateMode.visibleProperty());
        rawForm.getChildren().addAll(rawInputs,template.fields,export.enabled,export.fields);
        template.load.setOnAction(e->templateFile(false));
        template.save.setOnAction(e->templateFile(true));
        template.clear.setOnAction(e->{template.reset();changed();});
        var templateActions=new FlowPane(8,8,template.load,template.save);
        templateActions.visibleProperty().bind(aggregateMode.selectedProperty().not());
        templateActions.managedProperty().bind(templateActions.visibleProperty());
        root.getChildren().addAll(templateActions,form,new FlowPane(8,8,review,back),status,error,wrap("本地可信审阅（SQL/绑定不会作为元数据发送）"),reviewText,approve,export.approve);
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
    private VBox aggregateControls() {
        measure.setId("agent-preview-measure");
        measure.getItems().setAll(Measure.values());
        measure.setValue(Measure.COUNT_ROWS);
        measure.setAccessibleText("统计方式");
        measureColumn.setId("agent-preview-measure-column");
        measureColumn.setPromptText("选择字段");
        measureColumn.setAccessibleText("统计字段");
        measureColumn.visibleProperty().bind(measure.valueProperty().isNotEqualTo(Measure.COUNT_ROWS));
        measureColumn.managedProperty().bind(measureColumn.visibleProperty());
        measure.valueProperty().addListener((observable, previous, selected) -> {
            measureColumn.setValue(null);
            measureColumn.getItems().setAll(fields.stream().filter(this::supported)
                    .filter(field -> selected != Measure.SUM_EXACT ||
                            Set.of("INT16", "INT32", "INT64", "DECIMAL").contains(field.kind())).toList());
            changed();
        });
        measureColumn.valueProperty().addListener((observable, previous, selected) -> changed());
        groupBy.setId("agent-preview-group-by");
        groupColumn.setId("agent-preview-group-column");
        groupColumn.setPromptText("选择分组字段");
        groupColumn.setAccessibleText("分组字段");
        groupColumn.getItems().setAll(fields.stream().filter(this::supported).toList());
        groupLimit.setId("agent-preview-group-limit");
        groupLimit.setAccessibleText("最多保留组数");
        groupLimit.setPromptText("1–" + maxRows);
        var groupFields = new VBox(6, groupColumn, wrap("最多保留组数"), groupLimit);
        groupFields.visibleProperty().bind(groupBy.selectedProperty());
        groupFields.managedProperty().bind(groupFields.visibleProperty());
        groupBy.selectedProperty().addListener((observable, previous, selected) -> changed());
        groupColumn.valueProperty().addListener((observable, previous, selected) -> changed());
        groupLimit.textProperty().addListener((observable, previous, selected) -> changed());
        var controls = new VBox(6, wrap("统计方式"), measure, measureColumn, groupBy, groupFields, limitTime, timeControls());
        controls.visibleProperty().bind(aggregateMode.selectedProperty());
        controls.managedProperty().bind(controls.visibleProperty());
        return controls;
    }

    private VBox timeControls() {
        limitTime.setId("agent-preview-time-range");
        timeColumn.setId("agent-preview-time-column");
        timeColumn.setAccessibleText("源时间字段");
        timeColumn.setPromptText("选择日期或时间戳字段");
        timeColumn.getItems().setAll(fields.stream()
                .filter(field -> field.kind().equals("DATE") || field.kind().equals("TIMESTAMP")).toList());
        timeStart.setId("agent-preview-time-start");
        timeEnd.setId("agent-preview-time-end");
        timeZone.setId("agent-preview-time-zone");
        timeStart.setAccessibleText("起点（包含）");
        timeEnd.setAccessibleText("终点（排除）");
        timeZone.setAccessibleText("源字段的时区");
        timeZone.setPromptText("例如 Asia/Shanghai 或 UTC");
        timeColumn.valueProperty().addListener((observable, previous, selected) -> {
            timeStart.clear();
            timeEnd.clear();
            String format = selected != null && selected.kind().equals("DATE")
                    ? "YYYY-MM-DD" : "YYYY-MM-DDTHH:mm:ss[.ffffff]";
            timeStart.setPromptText(format);
            timeEnd.setPromptText(format);
            changed();
        });
        for (TextField input : List.of(timeStart, timeEnd, timeZone))
            input.textProperty().addListener((observable, previous, selected) -> changed());
        limitTime.selectedProperty().addListener((observable, previous, selected) -> changed());
        var controls = new VBox(6, timeColumn, wrap("源字段的时区"), timeZone,
                wrap("起点（包含）"), timeStart, wrap("终点（排除）"), timeEnd);
        controls.visibleProperty().bind(limitTime.selectedProperty());
        controls.managedProperty().bind(controls.visibleProperty());
        return controls;
    }

    private AggregatePlans.TimeScope timeScope() {
        if (!limitTime.isSelected()) return new AggregatePlans.AllRows();
        Field column = timeColumn.getValue();
        if (column == null) throw new InvalidField("请选择源时间字段。");
        java.time.ZoneId zone;
        try {
            zone = java.time.ZoneId.of(timeZone.getText().strip());
        } catch (java.time.DateTimeException invalidZone) {
            throw new InvalidField("请输入有效的源时区，例如 Asia/Shanghai。");
        }
        var start = timeBound(column, timeStart.getText(), "起点");
        var end = timeBound(column, timeEnd.getText(), "终点");
        try {
            return new AggregatePlans.LocalRange(column.id(), start, end, zone);
        } catch (AgentCatalogService.Failure invalidRange) {
            if (invalidRange.code() == AgentCatalogService.Code.NEEDS_CLARIFICATION)
                throw new InvalidField("边界在源时区内重复或不存在，请选择明确的本地时间。");
            throw new InvalidField("时间起点必须早于终点。");
        }
    }

    private Value timeBound(Field column, String text, String label) {
        try {
            return CatalogPreview.parseValue(db, column.row(), text);
        } catch (AgentCatalogService.Failure invalidValue) {
            throw new InvalidField(label + "须符合字段「" + column.name() + "」的 " + column.type() + " 格式和精度。");
        }
    }

    private AggregatePlans.Draft aggregateDraft() {
        var selected = measure.getValue();
        if (selected == null) throw new InvalidField("请选择统计方式。");
        String columnId = null;
        if (selected != Measure.COUNT_ROWS) {
            Field column = measureColumn.getValue();
            if (column == null || !measureColumn.getItems().contains(column))
                throw new InvalidField("请选择适用于“" + selected.label + "”的字段。");
            columnId = column.id();
        }
        var term = new AggregatePlans.Term(selected.outputId, AggregatePlans.Function.valueOf(selected.name()), columnId);
        String version = selected == Measure.COUNT_ROWS ? "whole-table-count-v1" : "whole-table-column-v1";
        String groupId = null;
        int cap = 1;
        if (groupBy.isSelected()) {
            Field group = groupColumn.getValue();
            if (group == null || !groupColumn.getItems().contains(group))
                throw new InvalidField("请选择分组字段。");
            groupId = group.id();
            cap = outputLimit(groupLimit.getText(), "最多保留组数");
            version = "single-column-group-v1";
        }
        var time = timeScope();
        if (time instanceof AggregatePlans.LocalRange) version = "source-time-aggregate-v1";
        var policy = new AggregatePlans.Policy(version, groupId, List.of(term), time,
                AggregatePlans.NullHandling.SQL_NULLS, AggregatePlans.Duplicates.KEEP);
        return new AggregatePlans.Draft(field(candidateObject(), "object_id").string(), policy, cap);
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
        aggregateMode.setSelected(false);
        aggregateMode.setDisable(true); // A model proposal can only populate the raw-row form.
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
        if(disposed)return;revision=new Object();ticket=null;exportTicket=null;reviewText.clear();error.setText("");
        session.editPreview(candidate.id());
        // If approval won its backend linearization but its FX acknowledgement is late, editing retires it.
        retireUnacknowledged();status.setText("计划已编辑；必须重新生成审阅并明确批准。");controls();
    }
    private void retireUnacknowledged(){session.scopeView().filter(v->v.candidateId().equals(candidate.id())).ifPresent(v->session.revokeScope());}
    private int outputLimit(String text, String label) {
        if (text.matches("[0-9]+")) {
            try {
                int value = Integer.parseInt(text);
                if (value >= 1 && value <= maxRows) return value;
            } catch (NumberFormatException ignored) {
                // Oversized integer input has the same feedback as an out-of-budget value.
            }
        }
        throw new InvalidField(label + "：请输入 1–" + maxRows + " 的整数，不增加或截断预算。");
    }
    private CatalogPreview.Draft draft(){
        if (template.loaded()) {
            try { return template.draft(); }
            catch (IllegalArgumentException faulty) { throw new InvalidField(faulty.getMessage()); }
        }
        var selected=projectionOrder;
        if(selected.isEmpty()||selected.size()>32)throw new InvalidField("投影列：请明确选择 1–32 个字段。");
        for(var value:selected)try{CatalogPreview.valueKind(db,value.row());}catch(RuntimeException unsupported){throw new InvalidField("投影列："+value.name()+" 的类型不支持原始行预览。");}
        // Full export uses the raw compiler's SQL body. Its own row budget is reviewed separately.
        int cap = export.enabled.isSelected() ? 1 : outputLimit(rows.getText(), "最大保留行数");
        var predicates=new ArrayList<Condition>();for(int i=0;i<conditions.size();i++)predicates.add(conditions.get(i).value(i+1));
        var order=new ArrayList<Sort>();var seen=new HashSet<String>();for(int i=0;i<sorts.size();i++){var sort=sorts.get(i).value(i+1);if(!seen.add(sort.columnId()))throw new InvalidField("排序：同一字段不能重复。");order.add(sort);}
        return new CatalogPreview.Draft(field(candidateObject(),"object_id").string(),selected.stream().map(Field::id).toList(),predicates,order,cap);
    }
    private StrictJson.Value object;
    private StrictJson.Value candidateObject(){return object;}
    private void review(){
        if(busy||disposed)return;
        if (export.enabled.isSelected()) { reviewExport(); return; }
        CompletableFuture<AgentModelSession.ScopeResult<CatalogPreview.Review>> future;
        try {
            if (aggregateMode.isSelected()) {
                future = session.reviewAggregate(candidate.id(), aggregateDraft(), session.scopeConsent());
            } else {
                future = session.reviewPreview(candidate.id(), draft(), session.scopeConsent());
            }
        }catch(InvalidField invalid){error.setText(invalid.getMessage());return;}catch(RuntimeException invalid){error.setText("计划字段不符合受控预览限制，请检查列、条件和行数。");return;}
        ticket=null;reviewText.clear();var expected=revision;busy=true;error.setText("");status.setText("正在编译可信审阅；尚未批准或查询业务行。");controls();
        operation=future;
        future.whenComplete((result,failure)->Platform.runLater(()->{
            if(disposed)return;busy=false;operation=null;
            if(expected==revision&&failure==null&&result!=null&&result.succeeded()&&session.currentScopeCandidate(candidate.id())){
                ticket=result.value();reviewText.setText(reviewText(ticket));status.setText("请核对实际 SQL、规范绑定、范围和预算；票据最长 10 分钟，仅可批准一次。");
            }else {ticket=null;reviewText.clear();status.setText("审阅未应用。");error.setText("审阅已失效或超出限制（"+(failure==null&&result!=null?result.error():"CHANGED")+"）；重新读取候选后再审阅。");}
            controls();if(!session.currentScopeCandidate(candidate.id()))invalid.accept("计划或审阅已失效，请重新读取候选。");
        }));
    }
    private void approve(){
        if(busy||disposed||ticket==null)return;var expected=revision;var reviewed=ticket;busy=true;controls();
        var future=session.approvePreview(candidate.id(),reviewed,session.scopeConsent());operation=future;
        future.whenComplete((result,failure)->Platform.runLater(()->{
            if(disposed)return;busy=false;operation=null;
            if(expected==revision&&failure==null&&result!=null&&result.succeeded()&&result.value().valid())applied.accept(result.value());
            else {retireUnacknowledged();ticket=null;reviewText.clear();error.setText("批准未应用或已失效；请重新读取候选并审阅。");controls();invalid.accept(error.getText());}
        }));
    }
    private void reviewExport() {
        final CatalogExport.Request request;
        final CatalogPreview.Draft plan;
        try {
            request = export.request();
            plan = draft();
        } catch (InvalidField | IllegalArgumentException invalidInput) {
            error.setText(invalidInput.getMessage());
            return;
        } catch (RuntimeException invalidDraft) {
            error.setText("请检查投影列、排序和筛选值。");
            return;
        }
        var expected = revision;
        busy = true;
        exportTicket = null;
        error.setText("");
        reviewText.clear();
        status.setText("正在生成本地导出审阅。");
        controls();
        var future = session.reviewExport(candidate.id(), plan, request, session.scopeConsent());
        operation = future;
        future.whenComplete((result, failure) -> Platform.runLater(() -> {
            if (disposed) return;
            busy = false;
            operation = null;
            if (expected == revision && failure == null && result != null && result.succeeded()
                    && session.currentScopeCandidate(candidate.id())) {
                exportTicket = result.value();
                reviewText.setText(AgentExportForm.review(exportTicket));
                status.setText("请核对目标文件、SQL、绑定和上限，再批准本次导出。");
            } else {
                exportFailed(result == null ? null : result.error());
            }
            controls();
        }));
    }

    private void approveExport() {
        if (busy || disposed || exportTicket == null) return;
        var reviewed = exportTicket;
        var expected = revision;
        exportTicket = null;
        busy = true;
        var consent = session.scopeConsent();
        reviewText.clear();
        status.setText("正在执行已批准的只读导出。");
        controls();
        var future = session.approveExport(candidate.id(), reviewed, consent).thenCompose(approval ->
                approval.succeeded() ? session.executeExport(candidate.id(), approval.value(), consent)
                        : CompletableFuture.completedFuture(new AgentModelSession.ScopeResult<com.datacube.export.CompleteExport.Receipt>(null, approval.error())));
        operation = future;
        future.whenComplete((result, failure) -> Platform.runLater(() -> {
            boolean published = failure == null && result != null && result.succeeded();
            if (disposed) {
                if (published) earlierExportSaved.run();
                return;
            }
            busy = false;
            operation = null;
            if (published) {
                if (expected == revision && consent.equals(session.scopeConsent())
                        && session.currentScopeCandidate(candidate.id()) && reviewed.currentForDisplay()) {
                    status.setText("导出完成。");
                    reviewText.setText(AgentExportForm.receipt(reviewed, result.value()));
                } else {
                    reviewText.clear();
                    status.setText("");
                    earlierExportSaved.run();
                }
            } else if (expected != revision) {
                exportFailed(AgentModelSession.ScopeFailure.CANCELLED);
            } else {
                exportFailed(result == null ? null : result.error());
            }
            controls();
        }));
    }

    private void exportFailed(AgentModelSession.ScopeFailure reason) {
        String message = switch (reason == null ? AgentModelSession.ScopeFailure.CHANGED : reason) {
            case RESULT_LIMIT -> "导出超出预算，请核对行数、字节数和单行大小。";
            case UNSUPPORTED_PREVIEW -> "当前驱动无法保证对象绑定，或字段类型不支持完整导出。";
            case EXPORT_TARGET -> "目标文件已变化或无法写入，请重新选择。";
            case TIMEOUT -> "导出超时。";
            case CANCELLED, AUTHORIZATION -> "导出已取消或授权已撤回。";
            case READ_FAILED -> "读取数据或释放数据库资源失败。";
            default -> "候选或导出审阅已失效。";
        };
        reviewText.clear();
        status.setText("");
        error.setText(message);
        if (!session.currentScopeCandidate(candidate.id())) invalid.accept(message + " 请重新读取候选。");
    }

    private void templateFile(boolean saving) {
        if (disposed || busy) return;
        var source=ticket!=null?ticket:exportTicket==null?null:exportTicket.sourcePlan();
        if (saving && source==null) return;
        if (!saving) {
            template.reset();
            changed();
        }
        var expected=revision;
        var file=chooseTemplate.file(root.getScene().getWindow(),saving);
        if (disposed || expected!=revision) return;
        if (file==null) {
            status.setText(saving?"已取消保存模板。":"已取消加载模板。");
            return;
        }
        var path=file.toPath().toAbsolutePath();
        busy=true;
        templatePending=true;
        controls();
        error.setText("");
        status.setText(saving?"正在保存模板。":"正在检查模板和当前表结构。");
        if (saving) {
            var future=session.saveTemplate(candidate.id(),source,path,session.scopeConsent());
            operation=future;
            future.whenComplete((result,failure)->Platform.runLater(()->{
                if (disposed) return;
                if (result!=null && result.succeeded()) {
                    status.setText("模板已保存："+path+(result.value().isEmpty()?"":"；待清理临时文件："+result.value()));
                } else templateError(result);
                endTemplateOperation();
            }));
        } else {
            var future=session.loadTemplate(candidate.id(),path,session.scopeConsent());
            operation=future;
            future.whenComplete((result,failure)->Platform.runLater(()->{
                if (disposed) return;
                if (expected==revision && result!=null && result.succeeded() && session.currentScopeCandidate(candidate.id())) {
                    template.show(path,result.value());
                    status.setText("模板已加载。请核对参数并生成新的审阅。");
                } else templateError(result);
                endTemplateOperation();
            }));
        }
    }

    private void templateError(AgentModelSession.ScopeResult<?> result) {
        var reason=result==null || result.error()==null?AgentModelSession.ScopeFailure.CHANGED:result.error();
        String message=switch (reason) {
            case ARGUMENTS,PREVIEW_LIMIT -> "模板格式、大小或行数上限不符合要求。";
            case UNSUPPORTED_PREVIEW -> "当前模板版本或字段类型不受支持。";
            case READ_FAILED -> "无法读取所选模板文件。";
            case EXPORT_TARGET -> "无法保存模板，请检查目标文件。";
            default -> "模板操作已失效，请核对授权、表名及字段结构。";
        };
        status.setText("");
        error.setText(message);
        if (!session.currentScopeCandidate(candidate.id())) invalid.accept(message+" 请重新读取候选。");
    }

    private void endTemplateOperation() {
        busy=false;
        templatePending=false;
        operation=null;
        controls();
    }

    boolean localFilePending() { return busy && (templatePending || export.enabled.isSelected()); }

    private void controls() {
        export.approve.setDisable(busy || disposed || exportTicket == null);
        review.setText(export.enabled.isSelected()?"生成导出审阅":"生成审阅");
        back.setText(templatePending?"取消模板操作":localFilePending()?"取消本次导出":"返回编辑（废弃审阅）");
        template.load.setDisable(busy || disposed);
        template.save.setDisable(busy || disposed || (ticket==null && exportTicket==null));
        form.setDisable(busy || (ticket != null && !template.loaded()) || disposed);
        review.setDisable(busy || disposed);
        approve.setDisable(busy || disposed || ticket == null);
        back.setDisable(disposed);
        addCondition.setDisable(conditions.size() >= 32);
        addSort.setDisable(sorts.size() >= 8);
    }
    void dispose(boolean cancel){if(disposed)return;if(cancel){session.editPreview(candidate.id());retireUnacknowledged();}disposed=true;template.reset();ticket=null;exportTicket=null;reviewText.clear();timeStart.clear();timeEnd.clear();timeZone.clear();for(var condition:conditions)condition.text.clear();projection.getItems().clear();projectionOrder.clear();projectionSummary.setText("");rows.clear();conditions.clear();sorts.clear();conditionsBox.getChildren().clear();sortBox.getChildren().clear();object=null;}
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
    private String reviewText(CatalogPreview.Review ticket){
        var details=ticket.details();var envelope=field(details,"review");var plan=field(envelope,"plans").at(0);var description=field(plan,"description");
        boolean aggregate = field(field(description,"plan"),"purpose").string().equals("SINGLE_TABLE_AGGREGATE");
        String purpose = "RAW_ROWS 用户批准的原始行预览（不校核业务指标）";
        if (aggregate) {
            var reviewedPlan = field(description, "plan");
            var term = field(field(reviewedPlan, "aggregate_policy"), "terms").at(0);
            var selected = Measure.valueOf(field(term, "function").string());
            var policy = field(reviewedPlan, "aggregate_policy");
            var projection = field(reviewedPlan, "projection");
            boolean grouped = !field(policy, "group_column_id").isNull();
            String grain = grouped
                    ? "按字段「" + field(projection.at(0), "name").string() + "」分组，NULL 单独成组，空表返回 0 组。"
                    : "不分组，空表的结果为 " + (selected == Measure.SUM_EXACT ? "NULL" : "0") + "。";
            String outputType = field(projection.at(grouped ? 1 : 0), "type").string();
            var time = field(policy, "time_scope");
            String period = "全部时间";
            if (field(time, "kind").string().equals("SOURCE_LOCAL_HALF_OPEN")) {
                String id = field(time, "column_id").string();
                Field column = fields.stream().filter(entry -> entry.id().equals(id)).findFirst().orElseThrow();
                var bindings = field(description, "bindings");
                period = "源字段「" + column.name() + "」 " + column.type() + "（" + field(time, "source_zone").string()
                        + "），起点（包含）" + field(bindings.at(0), "value").string()
                        + "，终点（排除）" + field(bindings.at(1), "value").string();
            }
            purpose = selected.label + " · " + selected.rule + " 重复行分别计入。输出类型 " + outputType
                    + "。" + period + "。" + grain + "输出上限 " + field(reviewedPlan, "max_rows").integer()
                    + " 组，扫描量取决于数据库执行计划。" + (grouped ? "截断时总组数未知。" : "");
        }
        return "连接："+field(details,"connection_name").string()+" / "+field(details,"database_type").string()+"\n精确 Schema："+field(description,"schema").string()+"\n精确表："+field(description,"table").string()+
                "\n用途："+purpose+"\n实际编译 SQL：\n"+field(description,"sql").string()+"\n规范类型绑定：\n"+json(field(description,"bindings"))+
                "\n计划/字段/结构观察：\n"+json(field(description,"plan"))+"\n来源："+json(field(description,"source"))+"\n完整本地指纹："+field(plan,"fingerprint").string()+
                "\n预算与版本（绑定值不作为元数据发送）：\n"+json(details);
    }
    private static StrictJson.Value field(StrictJson.Value value,String name){return value.field(name).orElseThrow();}
    private static String json(StrictJson.Value value){return new String(value.utf8(262144),StandardCharsets.UTF_8);}
    private static Label wrap(String text){var label=new Label(text);label.setWrapText(true);label.setMaxWidth(Double.MAX_VALUE);return label;}
}
