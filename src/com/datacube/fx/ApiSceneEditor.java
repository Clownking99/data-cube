package com.datacube.fx;

import com.datacube.httpdebug.workspace.RequestCollections;
import com.datacube.httpdebug.workspace.RequestCollections.*;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.VBox;
import java.util.*;
import static com.datacube.fx.OpsUi.*;

/** Scene editing uses immutable step copies. A later request edit cannot silently change a saved run. */
final class ApiSceneEditor {
    private final ApiCollectionPane page;
    private final ComboBox<Scenario> scenes=new ComboBox<>();
    private final TextField name=input("scenario-name","场景名，例如 订单核对");
    private final ListView<Entry> steps=new ListView<>();
    private final Label state=hint("");
    private final Button run,save;
    private final Tab tab;
    private Scenario selected;
    private boolean filling;

    ApiSceneEditor(ApiCollectionPane page) {
        this.page=page;
        scenes.setId("scenario-picker");
        scenes.setPromptText("选择已保存的场景");
        scenes.setMaxWidth(Double.MAX_VALUE);
        scenes.setMinWidth(76);
        steps.setId("scenario-steps");
        steps.setMinSize(0,64);
        steps.setPlaceholder(hint("在请求列表选择一项，点「加入步骤」。\n也可以直接按当前集合的顺序生成。"));
        steps.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Entry step,boolean empty) {
                super.updateItem(step,empty);
                setText(null);
                setGraphic(null);
                if (empty || step==null) return;
                var title=label(step.name());
                title.setWrapText(false);
                var path=hint(step.draft().target());
                path.setWrapText(false);
                var details=new VBox(2,title,path);
                details.setMinWidth(0);
                var row=row(label(String.format("%02d",getIndex()+1)),ApiTemplateBrowser.method(step.draft().method()),
                        fill(details),label(step.draft().risk().toString()));
                row.prefWidthProperty().bind(steps.widthProperty().subtract(40));
                setGraphic(row);
                setAccessibleText((getIndex()+1)+" "+step+" "+step.draft().risk());
            }
        });
        steps.setOnMouseClicked(e -> { if (e.getClickCount()==2 && e.getButton()==javafx.scene.input.MouseButton.PRIMARY && !steps.getSelectionModel().isEmpty()) page.attempt(this::viewStep); });
        steps.setOnKeyPressed(e -> { if (e.getCode()==KeyCode.ENTER) page.attempt(this::viewStep); });
        state.setId("scenario-state");
        var create=action("new","新建",() -> { if (discard()) showScene(null); });
        var all=action("all","整组加入",() -> {
            var entries=page.group().requests();
            int existing=steps.getItems().size();
            if (existing>0 && !entries.isEmpty() && !confirm(page,"追加整组请求",
                    "场景已有 "+existing+" 步，将在末尾追加 "+entries.size()+" 步，重复请求也会执行。要单独编排请先点「新建」。","追加到末尾")) return;
            add(entries);
        });
        var other=SqlActionMenus.menu("更多","scenario-more",
                action("view","查看步骤详情",this::viewStep),
                action("replace","用所选请求替换本步",() -> {
                    int i=index();
                    steps.getItems().set(i,page.entry());
                    select(i);
                }),action("duplicate","复制本步",() -> insert(index()+1,List.of(steps.getItems().get(index())))),
                action("copy","另存场景…",this::copy),action("delete","删除已存场景…",this::delete));
        save=action("save","保存场景",() -> persist(name.getText().strip(),selected));
        run=primary("scenario-run","运行场景",() -> page.attempt(() -> {
            if (dirty() || selected==null) throw new IllegalArgumentException("请先保存场景");
            page.launch(selected);
        }));
        var controls=wrap(action("up","上移",() -> shift(-1)),action("down","下移",() -> shift(1)),
                action("remove","移除",() -> {
                    int i=index();
                    steps.getItems().remove(i);
                    select(Math.min(i,steps.getItems().size()-1));
                }),other);
        var box=column(row(fill(scenes),create),row(fill(name),all),fill(steps),controls,state,row(save,run));
        tab=tab("联调场景",box);
        tab.setId("scenario-tab");
        scenes.valueProperty().addListener((o,old,current) -> {
            if (filling) return;
            if (discard()) showScene(current);
            else {
                filling=true;
                try { scenes.setValue(selected); } finally { filling=false; }
            }
        });
        name.textProperty().addListener((o,a,b) -> { if (!filling) refresh(); });
        refresh();
    }

    private Button action(String id,String label,Runnable action) {
        return button("scenario-"+id,label,() -> page.attempt(action));
    }
    Tab view() { return tab; }
    String selection() { return selected==null?"":selected.name(); }
    boolean dirty() {
        return selected==null ? !name.getText().isBlank() || !steps.getItems().isEmpty()
                : !selected.name().equals(name.getText()) || !steps.getItems().equals(selected.steps());
    }

    boolean discard() {
        return !dirty() || confirm(page,"放弃场景编辑","步骤顺序或场景内容尚未保存。","放弃编辑");
    }

    void load(Group group,String scene,boolean preserve) {
        var options=group==null ? List.<Scenario>of():group.scenarios();
        var replacement=options.stream().filter(s -> s.name().equals(scene)).findFirst().orElse(null);
        filling=true;
        try {
            scenes.getItems().setAll(options);
            if (preserve) {
                scenes.setValue(replacement);
                selected=replacement;
            }
        } finally { filling=false; }
        if (!preserve) showScene(replacement!=null ? replacement : options.isEmpty()?null:options.getFirst());
        refresh();
    }

    private void showScene(Scenario existing) {
        filling=true;
        try {
            selected=existing;
            scenes.setValue(existing);
            name.setText(existing==null?"":existing.name());
            steps.getItems().setAll(existing==null?List.of():existing.steps());
            steps.getSelectionModel().selectFirst();
        } finally { filling=false; }
        refresh();
    }

    private void refresh() {
        boolean modified=dirty();
        tab.setText(modified?"联调场景 *":"联调场景");
        save.setDisable(!modified || name.getText().isBlank() || steps.getItems().isEmpty());
        run.setDisable(selected==null || modified);
        state.setText(steps.getItems().size()+" / "+RequestCollections.MAX_STEPS+" 步   ·   "
                +(modified?"未保存，保存时固定各步内容":"独立副本，原请求修改不影响已存步骤"));
    }

    private int index() {
        int index=steps.getSelectionModel().getSelectedIndex();
        if (index<0) throw new IllegalArgumentException("请先选择一个步骤");
        return index;
    }

    private void select(int index) {
        steps.getSelectionModel().clearAndSelect(index);
        if (index>=0) steps.scrollTo(index);
        refresh();
    }

    void add(List<Entry> entries) { insert(steps.getItems().size(),entries); }

    private void insert(int index,List<Entry> entries) {
        if (entries.isEmpty()) throw new IllegalArgumentException("当前集合还没有请求");
        if (steps.getItems().size()+entries.size()>RequestCollections.MAX_STEPS) throw new IllegalArgumentException("场景最多 32 步");
        steps.getItems().addAll(index,entries);
        select(index+entries.size()-1);
        if (name.getText().isBlank()) name.requestFocus();
    }

    private void shift(int offset) {
        int i=index();
        int next=i+offset;
        if (next<0 || next>=steps.getItems().size()) return;
        Collections.swap(steps.getItems(),i,next);
        select(next);
    }

    private void viewStep() {
        var item=steps.getItems().get(index());
        var source=OpsUi.view("step-snapshot","",15);
        source.setText(item.draft().overview());
        source.positionCaret(0);
        if (confirm(page,item.name()+" · 已加入的请求副本",column(source,hint("打开副本不会发送。可另存为请求后替换此步。")),
                "打开副本",null,680)) page.open(item);
    }

    private void persist(String key,Scenario before) {
        var current=page.group();
        var snapshot=List.copyOf(steps.getItems());
        page.calculate("校验目标和前后步骤依赖…",() -> new Scenario(key,snapshot),
                scene -> page.saveScenario(current,current.scenario(before,scene),scene.name()));
    }

    private void copy() {
        var next=input("scenario-copy-name","新场景名");
        if (confirm(page,"另存场景",field("场景名",next),"另存")) persist(next.getText().strip(),null);
    }

    private void delete() {
        if (selected==null) throw new IllegalArgumentException("请先选中已保存的场景");
        var current=page.group();
        if (confirm(page,"删除场景","将删除「"+selected.name()+"」及本页未保存的步骤，不影响集合中的原请求。","删除场景")) {
            page.saveScenario(current,current.scenario(selected,null),"");
        }
    }
}
