package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.workspace.*;
import com.datacube.httpdebug.workspace.RequestCollections.*;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.VBox;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import static com.datacube.fx.OpsUi.*;

/** Explicit local data separate from shareable templates. No request is dispatched on save, selection or open. */
final class ApiCollectionPane extends OpsPage {
    private final OpsWorkbench workbench;
    private final ComboBox<Group> groups=new ComboBox<>();
    private final TextField search=input("collection-search","按名称、方法或路径搜索");
    private final ListView<Entry> requests=new ListView<>();
    private final TextArea preview=view("collection-preview","打开请求完成编辑，或将请求加入联调场景。",12);
    private final Label count=hint("");
    private final ApiSceneEditor editor;
    private final TabPane tabs;
    private CollectionStore store;
    private Group selected;
    private boolean filling;
    private boolean outdated;

    ApiCollectionPane(OpsWorkbench workbench) {
        super("api-collections");
        this.workbench=workbench;
        editor=new ApiSceneEditor(this);
        tabs=tabs("collection-tabs",tab("请求详情",column(fill(preview),
                hint("只保留本机请求定义。凭据、Cookie 和响应数据不会随请求保存。"))),editor.view());
    }

    static Label saveNotice(String text,boolean graphQl) {
        var label=hint(graphQl ? "保存 GraphQL 后，3.2.21 将无法读取整个集合文件。若需回退，请先备份。\n"+text : text);
        label.setId("collection-save-notice");
        if (graphQl) label.getStyleClass().add("ops-warning");
        return label;
    }

    static void saveRequest(ApiRequestPane page,OpsWorkbench owner,RequestDraft draft,String group,Entry previous,
                            BooleanSupplier live,BiConsumer<String,Entry> saved) {
        record SaveOptions(CollectionStore source,RequestDraft relative) {}
        page.background("读取本机集合并检查字段…",() -> {
            draft.inputs();
            return new SaveOptions(owner.loadCollections(),draft.withoutDestination());
        },options -> {
            var source=options.source();
            if (!live.getAsBoolean()) throw new IllegalArgumentException("草稿已变化，请重新核对");
            var book=source.book();
            var picker=new ComboBox<String>();
            picker.setId("collection-save-group");
            picker.setEditable(true);
            picker.setTooltip(new Tooltip("选择已有集合，或输入新名称创建集合。"));
            picker.setMaxWidth(Double.MAX_VALUE);
            picker.getItems().setAll(book.groups().stream().map(Group::name).toList());
            var preferred=book.find(owner.collectionGroup()).map(Group::name).orElse(
                    picker.getItems().isEmpty()?"我的请求":picker.getItems().getFirst());
            picker.setValue(group.isEmpty()?preferred:group);
            picker.getEditor().setText(picker.getValue());
            var name=input("collection-save-name","例如 查询订单");
            if (previous!=null) name.setText(previous.name());
            var detail=view("collection-save-content","",10);
            var relative=new CheckBox("仅保存相对路径，运行时选择服务");
            relative.setId("collection-save-relative");
            relative.setTooltip(new Tooltip("不保存服务根地址和环境，同一场景中的其他步骤若绑定了服务，将统一使用该服务。"));
            show(relative,draft.destination().bound());
            relative.setSelected(!draft.destination().bound() || previous!=null && !previous.draft().destination().bound());
            Runnable refresh=() -> {
                detail.setText((relative.isSelected()?options.relative():draft).editorPreview());
                detail.positionCaret(0);
            };
            refresh.run();
            relative.selectedProperty().addListener((o,a,b) -> refresh.run());
            var note=saveNotice("地址、业务头、正文、断言与提取规则以明文保存在本机，请先移除敏感内容。仅保存鉴权方式和字段名，不含凭据、Cookie、会话变量值或响应。",
                    draft.type()==BodyType.GRAPHQL);
            var form=column(field("集合名称",picker),field("请求名称",name),relative,note,detail);
            form.getStyleClass().add("ops-page");
            if (!confirm(page,"保存请求到本机集合",form,"保存请求",name.textProperty().isEmpty(),670)) return;
            var groupName=picker.getEditor().getText().strip();
            var entry=new Entry(name.getText().strip(),relative.isSelected()?options.relative():draft);
            var existing=book.find(groupName).orElse(null);
            var before=existing==null ? new Group(groupName) : existing;
            var replace=before.find(entry.name()).orElse(null);
            if (replace!=null) {
                if (groupName.equals(group) && previous!=null && previous.name().equals(entry.name()) && !replace.equals(previous)) {
                    throw new IllegalArgumentException("同名请求在打开后已变化，请另存或从集合重新打开");
                }
                if (!confirm(page,"替换已有请求","将覆盖「"+groupName+" / "+entry.name()+"」。已存场景保留原步骤副本。","替换请求")) return;
            }
            if (!live.getAsBoolean()) throw new IllegalArgumentException("草稿已变化，未保存");
            page.background("正在保存到本机集合…",() -> source.save(book.group(existing,before.request(replace,entry))),ignored -> {
                saved.accept(groupName,entry);
                owner.collectionsChanged(groupName,entry.name());
                page.status("已保存到「"+groupName+" / "+entry.name()+"」。可在「请求集合与场景」添加步骤。");
            });
        });
    }

    @Override void init() {
        groups.setId("collection-group");
        groups.setMaxWidth(Double.MAX_VALUE);
        groups.setMinWidth(84);
        groups.setPromptText("选择或新建集合");
        groups.valueProperty().addListener((o,old,next) -> {
            if (filling || store==null || old==next) return;
            if (!editor.discard()) {
                filling=true;
                try { groups.setValue(old); } finally { filling=false; }
            } else display(store,next==null?"":next.name(),"","",false);
        });
        var menu=SqlActionMenus.menu("管理","collection-manage",
                command("rename","重命名集合…",() -> rename(false)),
                command("up","集合上移",() -> reorder(-1)),command("down","集合下移",() -> reorder(1)),
                command("delete","删除整个集合…",this::delete));
        var top=column(row(title("请求集合"),fill(groups),command("new","新建集合",() -> rename(true)),
                command("import","导入",() -> workbench.importRequests("")),
                command("export","导出",() -> workbench.exportRequests(group().name(),group().requests(),
                        requests.getSelectionModel().getSelectedItem(),RequestExport.Format.POSTMAN)),menu,
                command("reload","重载",() -> { if (editor.discard()) reload(selectedName(),"",false); })));
        top.setPadding(new javafx.geometry.Insets(8,10,3,10));
        requests.setId("collection-list");
        requests.setMinSize(0,48);
        requests.setPlaceholder(hint("请求页按 Ctrl+S 保存到集合。\n也可以导入 OpenAPI 或 Postman 集合。"));
        requests.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Entry item,boolean empty) {
                super.updateItem(item,empty);
                setGraphic(null);
                setText(null);
                if (item==null || empty) return;
                var name=label(item.name());
                name.setWrapText(false);
                var detail=hint(item.draft().target());
                detail.setWrapText(false);
                var row=new VBox(3,row(ApiTemplateBrowser.method(item.draft().method()),fill(name)),detail);
                row.prefWidthProperty().bind(requests.widthProperty().subtract(38));
                setAccessibleText(item.toString());
                setTooltip(new Tooltip(item+"\n"+item.draft().destination().label()));
                setGraphic(row);
            }
        });
        requests.setOnMouseClicked(e -> {
            if (e.getButton()==MouseButton.PRIMARY && e.getClickCount()==2) attempt(() -> open(entry()));
        });
        requests.setOnKeyPressed(e -> { if (e.getCode()==KeyCode.ENTER) attempt(() -> open(entry())); });
        requests.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> {
            if (!filling && b!=null) workbench.rememberCollection(selectedName(),b.name());
            preview.setText(b==null?"":b.draft().editorPreview());
            preview.positionCaret(0);
        });
        search.textProperty().addListener((o,a,b) -> filter(""));
        count.setId("collection-count");
        var more=SqlActionMenus.menu("更多","collection-request-more",command("request-rename","重命名请求…",this::renameEntry),
                command("request-export","导出为 cURL…",() -> workbench.exportRequests(group().name(),List.of(entry()),entry(),RequestExport.Format.POWERSHELL)),
                command("request-copy","复制到…",() -> transfer(true)),command("request-move","移动到…",() -> transfer(false)),
                command("request-up","请求上移",() -> reorderEntry(-1)),command("request-down","请求下移",() -> reorderEntry(1)),
                command("request-delete","删除请求…",this::deleteEntry));
        var add=primary("collection-add-step","加入步骤",() -> attempt(() -> {
            var item=entry();
            tabs.getSelectionModel().select(editor.view());
            editor.add(List.of(item));
        }));
        var left=column(row(fill(count),command("request-new","新建请求",() -> workbench.newInCollection(selectedName()))),
                search,fill(requests),wrap(command("edit","打开编辑",() -> open(entry())),add,more));
        left.setPadding(new javafx.geometry.Insets(8));
        var content=split(Orientation.HORIZONTAL,0.36,left,tabs);
        content.widthProperty().addListener((o,a,width) -> {
            boolean narrow=width.doubleValue()<610;
            var mode=narrow ? Orientation.VERTICAL : Orientation.HORIZONTAL;
            if (content.getOrientation()!=mode) { content.setOrientation(mode); content.setDividerPositions(narrow?0.41:0.36); }
        });
        content.disableProperty().bind(busyProperty());
        top.disableProperty().bind(busyProperty());
        setTop(top);
        setCenter(content);
        reload(workbench.collectionGroup(),workbench.collectionEntry(),false);
    }

    private Button command(String key,String label,Runnable run) {
        return button("collection-"+key,label,() -> attempt(run));
    }

    private String selectedName() { return selected==null?"":selected.name(); }

    private void reload(String group,String name,boolean keep) {
        var old=selected;
        String scene=editor.selection();
        outdated=false;
        background("加载本机集合…",workbench::loadCollections,loaded -> {
            if (keep && old!=null && !loaded.book().find(group).map(g -> g.scenarios().equals(old.scenarios())).orElse(false)) {
                outdated=true;
                warning("已保存的场景在其他窗口发生变化。请先核对当前编辑，再重载。");
                return;
            }
            display(loaded,group,name,scene,keep);
        });
    }

    void changed(String group,String name) {
        if (busy()) { outdated=true;return; }
        boolean keep=editor.dirty();
        reload(keep?selectedName():group,keep && !group.equals(selectedName())?"":name,keep);
    }

    private void display(CollectionStore loaded,String preferred,String name,String scene,boolean preserve) {
        filling=true;
        try {
            store=loaded;
            selected=loaded.book().find(preferred).orElse(loaded.book().groups().isEmpty()?null:loaded.book().groups().getFirst());
            groups.getItems().setAll(loaded.book().groups());
            groups.setValue(selected);
            search.clear();
            filter(name);
            editor.load(selected,scene,preserve);
            var current=requests.getSelectionModel().getSelectedItem();
            workbench.rememberCollection(selectedName(),current==null?"":current.name());
        } finally { filling=false; }
        if (outdated) warning("集合已在其他页面更新，请重载后操作。");
        else status(selected==null?"先新建集合，或在请求页按 Ctrl+S 保存第一个请求。"
                :"双击请求打开编辑。保存场景只记录步骤副本，运行时会先核对目标。");
    }

    private void filter(String selectedEntry) {
        String key=search.getText().strip().toLowerCase(Locale.ROOT);
        var rows=selected==null?List.<Entry>of():selected.requests().stream().filter(item ->
                (item.name()+" "+item.draft().method()+" "+item.draft().target()).toLowerCase(Locale.ROOT).contains(key)).toList();
        requests.getItems().setAll(rows);
        var pick=rows.stream().filter(e -> e.name().equals(selectedEntry)).findFirst().orElse(rows.isEmpty()?null:rows.getFirst());
        requests.getSelectionModel().select(pick);
        if (pick!=null) requests.scrollTo(pick);
        count.setText(rows.size()+" 个请求   ·   "+(selected==null?0:selected.scenarios().size())+" 个场景");
    }

    private RequestCollections book() {
        if (store==null || outdated) throw new IllegalArgumentException("请先重载本机集合");
        return store.book();
    }

    Group group() {
        book();
        if (selected==null) throw new IllegalArgumentException("请先新建或选择集合");
        return selected;
    }

    Entry entry() {
        var current=requests.getSelectionModel().getSelectedItem();
        if (current==null) throw new IllegalArgumentException("请先在请求列表里选择一项");
        return current;
    }

    void open(Entry entry) { workbench.openSaved(group().name(),entry); }
    void launch(Scenario scene) { book(); workbench.scenario(store,scene); }

    private void persist(RequestCollections next,String preferred,String name,String scene,boolean preserve) {
        var current=store;
        background("正在保存本机集合…",() -> current.save(next),saved -> {
            display(saved,preferred,name,scene,preserve);
            if (!outdated) status("已保存本机集合。");
        });
    }

    void saveScenario(Group before,Group after,String name) {
        persist(book().group(before,after),after.name(),"",name,false);
    }

    private void replace(Group before,Group after,String entry) {
        persist(book().group(before,after),after.name(),entry,editor.selection(),editor.dirty());
    }

    private void rename(boolean create) {
        book();
        var before=create?null:group();
        var value=input("collection-name","集合名称");
        if (before!=null) value.setText(before.name());
        if (!confirm(this,create?"新建请求集合":"重命名集合",field("集合名称",value),"保存")) return;
        var group=create ? new Group(value.getText().strip()) : before.rename(value.getText().strip());
        if (create && !editor.discard()) return;
        persist(book().group(before,group),group.name(),"",editor.selection(),!create && editor.dirty());
    }

    private void reorder(int delta) {
        persist(book().move(group(),delta),selectedName(),"",editor.selection(),editor.dirty());
    }

    private void delete() {
        var item=group();
        if (!confirm(this,"删除整个集合","将从本机删除「"+item.name()+"」的 "+item.requests().size()+" 个请求、"
                +item.scenarios().size()+" 个场景和当前未保存编辑。此操作无法撤销。","删除整个集合")) return;
        persist(book().group(item,null),"","","",false);
    }

    private void renameEntry() {
        var item=entry();
        var name=input("collection-entry-name","请求名称");
        name.setText(item.name());
        if (confirm(this,"重命名请求",field("名称",name),"保存")) {
            var changed=item.rename(name.getText().strip());
            replace(group(),group().request(item,changed),changed.name());
        }
    }

    private void transfer(boolean copy) {
        var from=group();
        var item=entry();
        var to=new ComboBox<Group>();
        to.setId("collection-destination");
        to.setMaxWidth(Double.MAX_VALUE);
        to.getItems().setAll(book().groups().stream().filter(g -> copy || g!=from).toList());
        if (to.getItems().isEmpty()) throw new IllegalArgumentException("请先新建另一个集合。");
        to.getSelectionModel().selectFirst();
        var name=input("collection-entry-name","请求名称");
        name.setText(copy?item.name()+" 副本":item.name());
        if (!confirm(this,copy?"复制请求":"移动请求",column(field("目标集合",to),field("名称",name)),copy?"复制":"移动")) return;
        var next=item.rename(name.getText().strip());
        boolean preserve=editor.dirty();
        persist(book().transfer(from,item,to.getValue(),next,copy),preserve?from.name():to.getValue().name(),
                next.name(),editor.selection(),preserve);
    }

    private void reorderEntry(int delta) {
        var item=entry();
        replace(group(),group().move(item,delta),item.name());
    }

    private void deleteEntry() {
        var item=entry();
        if (confirm(this,"删除请求","将从本机集合删除「"+item.name()+"」。已存场景仍保留自己的步骤副本。","删除请求")) {
            replace(group(),group().request(item,null),"");
        }
    }

    @Override boolean confirmClose() { return editor.discard(); }
    @Override void dispose() {
        store=null;
        selected=null;
        filling=true;
        groups.getItems().clear();
        requests.getItems().clear();
        preview.clear();
        editor.load(null,"",false);
    }
}
