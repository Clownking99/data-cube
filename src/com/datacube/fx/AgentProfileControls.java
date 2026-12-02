package com.datacube.fx;

import com.datacube.agent.config.AgentSettings.*;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import java.util.*;

/** Explicit saved upper bounds. It never changes a database consent or approval. */
final class AgentProfileControls {
    private final VBox root=new VBox(8);
    private final CheckBox metadata=check("agent-profile-send-metadata","允许向模型发送元数据（配置上限）"),
            preview=check("agent-profile-send-preview","允许向模型发送已批准的单表查询结果（配置上限）");
    private final EnumMap<SyntheticTool,CheckBox> tools=new EnumMap<>(SyntheticTool.class);
    private final Label budget=new Label(),combination=new Label();
    AgentProfileControls(){
        root.setId("agent-profile-controls");budget.setId("agent-profile-budget");budget.setWrapText(true);
        root.getChildren().addAll(new Separator(),new Label("发送许可与工具上限（默认全关，保存后生效）"),metadata,preview);
        for(var tool:SyntheticTool.values()){
            var box=check("agent-profile-tool-"+tool.name(),switch(tool){case SEARCH_CATALOG->"检索元数据 search_catalog";case DESCRIBE_OBJECTS->"描述对象 describe_objects";case GET_METRIC_DEFINITION->"读取指标定义 get_metric_definition";case PREVIEW_QUERY->"执行已批准预览 preview_query";case GET_JOB_STATUS->"查询本轮预览状态 get_job_status";case PROPOSE_PREVIEW->"提案预览草稿 propose_preview";});
            tools.put(tool,box);root.getChildren().add(box);
        }
        var note=new Label("配置不是数据库授权。每个范围仍需单独同意读取/发送、选择对象并审阅批准；本窗口不自动联动许可。预算只读，超限会拒绝。");note.setWrapText(true);combination.setId("agent-profile-combination");combination.setWrapText(true);root.getChildren().addAll(note,combination,budget);
        metadata.selectedProperty().addListener((o,a,b)->combination());preview.selectedProperty().addListener((o,a,b)->combination());tools.values().forEach(box->box.selectedProperty().addListener((o,a,b)->combination()));
    }
    VBox node(){return root;}
    void populate(AgentProfile profile){
        metadata.setSelected(profile.sendMetadata());preview.setSelected(profile.sendPreview());
        tools.forEach((tool,box)->box.setSelected(profile.tools().contains(tool)));
        var b=profile.budget();budget.setText("预算：每运行行数 "+b.maxRows()+"；每行 "+b.maxRowBytes()+" bytes；请求/响应 "+b.maxRequestBytes()+" / "+b.maxResponseBytes()+" bytes；历史 "+b.maxHistoryBytes()+" bytes；工具/模型轮数 "+b.maxToolCalls()+" / "+b.maxModelTurns()+"；运行 "+b.runTimeoutMs()+" ms；累计估算 "+b.maxEstimatedTokens()+" tokens");
    }
    private void combination(){
        var missing=new ArrayList<String>();if(preview.isSelected()){
            if(!metadata.isSelected())missing.add("发送元数据");
            for(var tool:List.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.DESCRIBE_OBJECTS,SyntheticTool.PREVIEW_QUERY,SyntheticTool.GET_JOB_STATUS))if(!tools.get(tool).isSelected())missing.add(tool.name().toLowerCase(Locale.ROOT));
        }
        combination.setText(missing.isEmpty()?"范围仍需独立授权与审阅批准。":"当前组合不能准备预览，缺少："+String.join("、",missing)+"。可保存为限制；范围入口会明确拒绝，不自动勾选。");
    }
    AgentProfile desired(AgentProfile original){
        var selected=EnumSet.noneOf(SyntheticTool.class);tools.forEach((tool,box)->{if(box.isSelected())selected.add(tool);});
        return new AgentProfile(original.id(),selected,metadata.isSelected(),preview.isSelected(),original.budget());
    }
    private static CheckBox check(String id,String text){var c=new CheckBox(text);c.setId(id);c.setWrapText(true);return c;}
}
