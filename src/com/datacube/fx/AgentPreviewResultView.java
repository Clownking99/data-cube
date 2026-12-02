package com.datacube.fx;

import com.datacube.agent.protocol.StrictJson;
import com.datacube.agent.protocol.ProtocolData.*;
import com.datacube.agent.runtime.ConversationData.ConversationView;
import com.datacube.agent.runtime.RuntimeData.*;
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import java.nio.charset.StandardCharsets;

/** One bounded current-result view, derived only from an accepted runtime ToolOutput. */
final class AgentPreviewResultView {
    private final Label status=label("agent-preview-result-status"),source=label("agent-preview-result-source");
    private final TableView<StrictJson.Value> table=new TableView<>();
    private final TitledPane root=new TitledPane();
    private final TitledPane example = AgentAggregateExample.pane();
    private ToolOutput displayed;
    AgentPreviewResultView(){
        root.setId("agent-preview-results");root.setText("原始行预览 · 宿主事实");root.setExpanded(true);
        table.setId("agent-preview-result-table");table.setPrefHeight(240);table.setMinWidth(0);table.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);table.setPlaceholder(new Label("尚无当前运行的已确认预览结果"));
        var note=new Label("每次查询使用独立的只读事务。COMPLETE 表示本次查询的结果已读完。");note.setWrapText(true);
        example.managedProperty().bind(example.visibleProperty());
        root.setContent(new VBox(8,status,source,table,note,example));clear();
    }
    TitledPane node(){return root;}
    void clear(){example.setExpanded(false);example.setVisible(false);displayed=null;table.getItems().clear();table.getColumns().clear();status.setText("尚无当前授权运行的已确认结果");source.setText("");root.setVisible(false);root.setManaged(false);}
    void update(AgentModelSession.ScopeView scope,ConversationView conversation){
        if(scope==null||!scope.valid()||conversation==null||!conversation.current()||!scope.conversationId().equals(conversation.conversationId())||conversation.attempts().isEmpty()){clear();return;}
        var run=conversation.attempts().getLast().run();
        if(run.state()!=State.COMPLETED||run.settlement()!=Settlement.COMPLETE){clear();return;}
        ToolOutput next=null;
        for(var fact:run.facts())if(fact.tool().equals("preview_query")&&fact.state()==ToolState.SUCCESS&&fact.output().isPresent()){
            var output=fact.output().orElseThrow();var s=output.source();
            if(s.sensitivity()==Sensitivity.PREVIEW&&output.status()==FactStatus.SUCCESS&&scope.contexts().stream().anyMatch(c->c.source().scope().equals(s.scope())&&c.source().revision().equals(s.revision())))next=output;
        }
        if(next==null){clear();return;}if(next==displayed)return;
        try {
            var p = next.payload();
            String purpose = field(p,"purpose").string();
            boolean aggregate = purpose.equals("SINGLE_TABLE_AGGREGATE");
            if (!aggregate && !purpose.equals("RAW_ROWS")) throw new IllegalArgumentException();
            if (aggregate && !field(field(p,"aggregate_policy"),"row_unit").string().equals("OUTPUT_GROUPS"))
                throw new IllegalArgumentException();
            String title = aggregate ? "单表聚合" : "原始行预览";
            root.setText(title + " · 宿主事实");
            var columns=field(p,"columns");
            if(columns.size()<1||columns.size()>32||next.rows().size()>200||field(p,"retained_rows").integer().intValueExact()!=next.rows().size())throw new IllegalArgumentException();
            for(var row:next.rows())if(!row.isArray()||row.size()!=columns.size())throw new IllegalArgumentException();
            table.getItems().clear();table.getColumns().clear();
            for(int i=0;i<columns.size();i++){
                int at=i;var descriptor=columns.at(i);var col=new TableColumn<StrictJson.Value,String>(field(descriptor,"name").string()+" · "+field(descriptor,"type").string());col.setPrefWidth(190);
                col.setCellValueFactory(cell->new SimpleStringProperty(cell(cell.getValue().at(at))));table.getColumns().add(col);
            }
            table.getItems().setAll(next.rows());boolean complete=next.source().completeness()==Completeness.COMPLETE;
            status.setText(title+" · 已保留 "+next.rows().size()+(aggregate?" 组 · ":" 行 · ")+next.source().completeness().name()+(complete?" · 此查询已读到 EOF":" · 可能还有数据 · 截断原因 "+field(p,"truncated_reason").string())+
                    (aggregate?" · 总组数 ":" · 总量 ")+(field(p,"total_rows").isNull()?"未知":field(p,"total_rows").integer().toString()));
            source.setText("查询 "+field(p,"query_id").string()+"\n计划指纹 "+field(p,"plan_fingerprint").string()+"\n结构观察 "+field(p,"structure_observation_id").string()+
                    "\n查询观察时间 "+field(p,"query_observed_at").string()+"\n来源 "+json(field(p,"plan_source"))+"\n授权 "+next.source().scope()+" / "+next.source().revision());
            example.setExpanded(false);
            example.setVisible(aggregate);
            displayed=next;root.setVisible(true);root.setManaged(true);
        }catch(RuntimeException invalid){clear();}
    }
    static String cell(StrictJson.Value cell){var value=field(cell,"value");String kind=field(cell,"kind").string();return value.isNull()?"NULL · "+kind:(kind.equals("BOOLEAN")?String.valueOf(value.toJava()):value.string())+" · "+kind;}
    private static StrictJson.Value field(StrictJson.Value value,String name){return value.field(name).orElseThrow();}
    private static String json(StrictJson.Value value){return new String(value.utf8(262144),StandardCharsets.UTF_8);}
    private static Label label(String id){var l=new Label();l.setId(id);l.setMinWidth(0);l.setWrapText(true);l.setMaxWidth(Double.MAX_VALUE);return l;}
}
