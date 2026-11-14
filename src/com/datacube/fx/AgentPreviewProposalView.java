package com.datacube.fx;

import javafx.scene.control.*;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.VBox;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/** One bounded pending-proposal card; local trusted display of host-issued data, never model markup. */
final class AgentPreviewProposalView {
    private final Label status=label("agent-proposal-status"),source=label("agent-proposal-source");
    private final TextArea details=new TextArea();
    private final Button load=new Button("载入审阅"),dismiss=new Button("丢弃");
    private final TitledPane root=new TitledPane();
    private final Function<String,String> connectionName;
    private AgentModelSession.PreviewProposalView current;
    AgentPreviewProposalView(Consumer<AgentModelSession.PreviewProposalView> load,Consumer<AgentModelSession.PreviewProposalView> dismiss,Function<String,String> connectionName){
        this.connectionName=connectionName;
        root.setId("agent-proposal");root.setText("模型提案 · 待用户审阅");root.setExpanded(true);
        details.setId("agent-proposal-details");details.setEditable(false);details.setWrapText(true);details.setMinWidth(0);details.setPrefRowCount(8);
        this.load.setId("agent-proposal-load");this.dismiss.setId("agent-proposal-dismiss");
        this.load.setOnAction(e->{var view=current;if(view!=null)load.accept(view);});
        this.dismiss.setOnAction(e->{var view=current;if(view!=null)dismiss.accept(view);clear();});
        var note=new Label("这只是模型草稿，宿主已按封闭语法校验；载入后仍须显式同意、生成审阅并明确批准。模型不能批准或执行任何计划。");
        note.setWrapText(true);note.setMinWidth(0);
        root.setContent(new VBox(8,status,details,source,new FlowPane(8,8,this.load,this.dismiss),note));clear();
    }
    TitledPane node(){return root;}
    void clear(){current=null;details.clear();status.setText("");source.setText("");root.setVisible(false);root.setManaged(false);}
    void update(AgentModelSession.PreviewProposalView view){
        if(view==null){clear();return;}
        if(current!=null&&current.proposal().proposalId().equals(view.proposal().proposalId()))return;
        current=view;var proposal=view.proposal();
        status.setText("模型提案 · 待用户审阅 · 尚未批准、未编译、未查询业务行");
        var text=new StringBuilder();
        text.append("对象：").append(proposal.schema()).append('.').append(proposal.objectName()).append("（TABLE）\n");
        text.append("投影列：").append(String.join(", ",proposal.projection())).append('\n');
        text.append("条件：").append(proposal.conditions().isEmpty()?"无":proposal.conditions().stream()
                .map(c->c.columnName()+" "+c.operator().name()+(c.valueText()==null?"":" "+c.valueText())).collect(Collectors.joining("；"))).append('\n');
        text.append("排序：").append(proposal.order().isEmpty()?"无":proposal.order().stream()
                .map(s->s.columnName()+" "+s.direction().name()).collect(Collectors.joining("；"))).append('\n');
        text.append("最大保留行数：").append(proposal.maxRows());
        details.setText(text.toString());
        source.setText("来源连接："+connectionName.apply(view.connectionId())+" · Schema "+view.schema()+
                "\n结构观察 "+proposal.observationId()+" · 观察时间 "+proposal.observedAt()+"\n提案编号 "+proposal.proposalId());
        root.setVisible(true);root.setManaged(true);
    }
    private static Label label(String id){var l=new Label();l.setId(id);l.setMinWidth(0);l.setWrapText(true);l.setMaxWidth(Double.MAX_VALUE);return l;}
}