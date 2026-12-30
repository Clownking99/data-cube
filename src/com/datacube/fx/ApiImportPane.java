package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import com.datacube.httpdebug.workspace.*;
import com.datacube.httpdebug.workspace.ApiImport.Row;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.Callable;

import static com.datacube.fx.OpsUi.*;

/** Review an untrusted document in its own tab. Only the selected definitions can reach the local store. */
final class ApiImportPane extends OpsPage {
    static final String TAB_TITLE="导入 · 接口文档";
    private final OpsWorkbench workbench;
    private final TextArea source=text("import-source","拖入一份本机文件，或粘贴 OpenAPI、Swagger、Postman 集合、HAR 或一条 cURL 命令",14);
    private final TextArea details=view("import-preview","选中接口后在这里核对地址、正文和变量",10);
    private final TextField search=input("import-search","搜索名称、方法或路径");
    private final ComboBox<String> folders=new ComboBox<>();
    private final ComboBox<String> target=new ComboBox<>();
    private final CheckBox values=check("values","保留业务值",false);
    private final CheckBox prefix=check("prefix","使用服务路径前缀",true);
    private final CheckBox optional=check("optional","包含可选参数",true);
    private final CheckBox pretty=check("pretty","排版 JSON",true);
    private final CheckBox selectedOnly=check("selected","仅看已选",false);
    private final Label counter=hint(""),tips=hint(""),summary=title("");
    private final ListView<Row> list=new ListView<>();
    private final TabPane pages=tabs("import-pages");
    private final Button save=primary("import-save","保存所选",() -> attempt(this::save));
    private final Button open=button("import-open","打开为草稿",() -> attempt(this::open));
    private final Set<Integer> picked=new HashSet<>();
    private Tab tab;
    private String initial;
    private int revision;
    private ApiImport catalog;
    private CollectionStore store;

    ApiImportPane(OpsWorkbench workbench,String initial) {
        super("api-import");
        this.workbench=workbench;
        this.initial=initial;
    }

    private static CheckBox check(String name,String caption,boolean on) {
        var item=new CheckBox(caption);
        item.setSelected(on);
        item.setId("import-"+name);
        return item;
    }

    @Override void attach(Tab tab) { this.tab=tab; }

    void openFile(Path path) {
        if (!closed() && !busy()) replace(() -> TemplateFile.loadLocal(path,ApiImport.LIMIT));
    }

    @Override void init() {
        fileInput(this,source,ApiImport.LIMIT,this::openFile);
        var file=button("import-file","打开文件…",() -> attempt(() -> {
            var path=choose(this,"选择 UTF-8 接口文档或命令文本",null);
            if (path!=null) openFile(path);
        }));
        var fetch=button("import-get","通过 URL 获取…",workbench::documentRequest);
        var samples=SqlActionMenus.menu("载入示例","import-examples",
                button("import-openapi","OpenAPI · 订单接口",() -> attempt(() -> sample("openapi.yaml"))),
                button("import-postman","Postman · 订单集合",() -> attempt(() -> sample("postman_collection.json"))),
                button("import-har","HAR · 浏览器请求",() -> attempt(() -> sample("har.json"))),
                button("import-curl","cURL · 查询订单",() -> attempt(() -> replace(() -> ApiCurlPane.EXAMPLE))));
        var top=wrap(title("导入接口"),file,fetch,samples,button("import-clear","清空",source::clear));
        top.setPadding(new Insets(8,10,3,10));
        top.disableProperty().bind(busyProperty());
        setTop(top);
        var parse=primary("import-parse","解析文档",() -> attempt(this::parse));
        parse.disableProperty().bind(source.textProperty().isEmpty());
        var hint=hint("OpenAPI 3.0–3.2 / Swagger 2.0（JSON、YAML）  ·  Postman v2.0 / v2.1  ·  HAR 1.2  ·  cURL（128 KiB）");
        var options=wrap(values,prefix,optional);
        values.setTooltip(new Tooltip("勾选后保留可识别的示例或业务参数。导入 HAR 前请先清理原文中的凭据和客户数据。"));
        prefix.setTooltip(new Tooltip("OpenAPI 和 Swagger 可拼入服务器地址中的路径。若登记的服务已含相同前缀，请取消。"));
        optional.setTooltip(new Tooltip("取消后将省略 OpenAPI 中非必填的参数和已声明结构中的可选字段。未声明结构的示例保留原有字段。"));
        var input=column(hint,fill(source),options,
                row(fill(hint("保留名称和路径。默认以示例替换业务值，不绑定主机。")),parse));
        folders.setId("import-folder");
        folders.setMaxWidth(Double.MAX_VALUE);
        folders.setMinWidth(52);
        target.setId("import-target");
        target.setEditable(true);
        target.setMinWidth(60);
        target.setMaxWidth(Double.MAX_VALUE);
        target.getEditor().setPromptText("选择或输入集合名");
        counter.setId("import-count");
        tips.setId("import-notes");
        summary.setId("import-summary");
        list.setId("import-rows");
        list.setMinSize(0,40);
        list.setPlaceholder(hint("当前没有匹配的接口"));
        list.setCellFactory(ignored -> new OperationCell());
        list.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> display(b));
        list.setOnKeyPressed(e -> {
            var item=list.getSelectionModel().getSelectedItem();
            if (e.getCode()==KeyCode.SPACE && item!=null && item.supported()) {
                toggle(item,!picked.contains(item.number()));
                e.consume();
            }
        });
        selectedOnly.setOnAction(e -> filter());
        folders.valueProperty().addListener((o,a,b) -> filter());
        search.textProperty().addListener((o,a,b) -> filter());
        pretty.setOnAction(e -> display(list.getSelectionModel().getSelectedItem()));
        var controls=wrap(button("import-all","选中筛选结果",() -> {
            for (var item:list.getItems()) if (item.supported()) picked.add(item.number());
            update();
        }),button("import-none","清除选择",() -> {
            picked.clear();
            filter();
        }),selectedOnly);
        var left=column(row(fill(folders)),search,controls,fill(list),counter);
        var right=column(row(fill(summary),pretty,open),fill(details),tips);
        var body=split(Orientation.HORIZONTAL,0.40,left,right);
        body.widthProperty().addListener((o,a,b) -> {
            var direction=b.doubleValue()<565?Orientation.VERTICAL:Orientation.HORIZONTAL;
            if (body.getOrientation()!=direction) {
                body.setOrientation(direction);
                body.setDividerPositions(direction==Orientation.VERTICAL?0.50:0.40);
            }
        });
        tips.setMaxHeight(52);
        var destination=label("保存到");
        destination.setMinWidth(Region.USE_PREF_SIZE);
        var footer=row(destination,fill(target),save);
        footer.setPadding(new Insets(5,10,7,10));
        var preview=new BorderPane(body);
        preview.setBottom(footer);
        pages.getTabs().setAll(tab("接口文档",input),tab("选择接口",preview));
        pages.disableProperty().bind(busyProperty());
        setCenter(pages);
        source.textProperty().addListener((o,a,b) -> invalidate());
        for (var choice:List.of(values,prefix,optional)) choice.selectedProperty().addListener((o,a,b) -> invalidate());
        invalidate();
        if (!initial.isEmpty()) {
            var raw=initial;
            initial="";
            loadText(raw);
        }
    }

    private void sample(String name) {
        replace(() -> {
            try (var in=ApiImportPane.class.getResourceAsStream("orders."+name)) {
                if (in==null) throw new IOException();
                return JsonMessage.decode(in.readAllBytes());
            }
        });
    }

    private void replace(Callable<String> load) {
        if (!source.getText().isBlank() && !confirm(this,"替换当前文档","已保存的集合不受影响，当前选择将清空。","载入")) return;
        int expected=revision;
        calculate("正在读取本机文档…",load,raw -> {
            if (expected!=revision) return;
            pages.getSelectionModel().selectFirst();
            loadText(raw);
        });
    }

    private void loadText(String raw) {
        String expected=raw.replace("\r\n","\n");
        source.setText(expected);
        if (!source.getText().equals(expected)) {
            warning("未使用这份文档，内容过长或含有编辑器不支持的控制字符。");
            return;
        }
        values.setSelected(false);
        parse();
    }

    private void invalidate() {
        if (tab!=null && catalog!=null) { tab.setText(TAB_TITLE);tab.setTooltip(null); }
        revision++;
        catalog=null;
        store=null;
        picked.clear();
        list.getItems().clear();
        target.getItems().clear();
        target.getEditor().clear();
        pages.getSelectionModel().selectFirst();
        pages.getTabs().getLast().setDisable(true);
        notice.setTooltip(null);
        display(null);
        status("只在本机解析，不执行脚本、不请求外部引用。UTF-8，最多 4 MiB、256 个接口。");
    }

    private record Loaded(ApiImport catalog,CollectionStore store) {}

    private void parse() {
        invalidate();
        var options=new ApiImport.Options(values.isSelected(),prefix.isSelected(),optional.isSelected());
        var raw=source.getText();
        int expected=revision;
        calculate("正在读取文档和本机集合…",() -> new Loaded(ApiImport.parse(raw,options),workbench.loadCollections()),result -> {
            if (revision!=expected) return;
            store=result.store();
            var doc=result.catalog();
            folders.getItems().setAll("全部分组");
            folders.getItems().addAll(doc.rows().stream().map(Row::folder).distinct().toList());
            folders.getSelectionModel().selectFirst();
            search.clear();
            selectedOnly.setSelected(false);
            target.getItems().setAll(store.book().groups().stream().map(RequestCollections.Group::name).toList());
            target.setValue(doc.title());
            target.getEditor().setText(doc.title());
            catalog=doc;
            if (tab!=null) {
                tab.setText("导入 · "+doc.format().split(" ",2)[0]);
                tab.setTooltip(new Tooltip(doc.format()+" · "+doc.title()));
            }
            filter();
            pages.getTabs().getLast().setDisable(false);
            pages.getSelectionModel().selectLast();
            layoutPreview();
            var count=doc.rows().stream().filter(Row::supported).count();
            var report=doc.format()+"   ·   "+count+" 可导入   ·   "+(doc.rows().size()-count)+" 需手动处理";
            if (doc.notices().isEmpty()) status(report+"   ·   未发送，未保存");
            else {
                warning(report+"   ·   "+doc.notices().getFirst());
                notice.setTooltip(new Tooltip(String.join("\n",doc.notices())));
            }
        });
    }

    private void layoutPreview() {
        var scene=getScene();
        if (scene==null || scene.getWindow()==null) return;
        // The first layout of the selected inner tab may leave its list graphics at zero width.
        // Invalidate the enclosing tab once after that pass, including when import completes before the next pulse.
        scene.addPostLayoutPulseListener(new Runnable() {
            @Override public void run() {
                scene.removePostLayoutPulseListener(this);
                if (!closed() && getScene()==scene) requestLayout();
            }
        });
        javafx.application.Platform.requestNextPulse();
    }

    private void filter() {
        if (catalog==null) return;
        String key=search.getText().strip().toLowerCase(Locale.ROOT);
        var previous=list.getSelectionModel().getSelectedItem();
        var visible=catalog.rows().stream().filter(item -> (!selectedOnly.isSelected() || picked.contains(item.number()))
                && (folders.getSelectionModel().getSelectedIndex()<=0 || item.folder().equals(folders.getValue()))
                && (item.name()+" "+item.method()+" "+item.path()+" "+item.folder()).toLowerCase(Locale.ROOT).contains(key)).toList();
        list.getItems().setAll(visible);
        if (previous!=null && visible.contains(previous)) list.getSelectionModel().select(previous);
        else list.getSelectionModel().selectFirst();
        display(list.getSelectionModel().getSelectedItem());
        update();
    }

    private void display(Row item) {
        open.setDisable(item==null || !item.supported());
        summary.setText(item==null?"请求预览":item.name());
        summary.setWrapText(false);
        var draft=item!=null && item.supported()?item.entry().draft():null;
        boolean format=draft!=null && draft.type()==BodyType.JSON
                && !draft.body().isEmpty() && draft.body().length()<=16384;
        show(pretty,format);
        if (item==null) { details.clear();tips.setText("");tips.setTooltip(null);return; }
        String note=String.join("。",item.notices());
        tips.setText(draft==null?"此项不能选中。可修改原文后重新解析，或单独新建请求。"
                :note.isEmpty()?"草稿未绑定服务。发送前请核对业务值和操作影响。":note);
        tips.setTooltip(draft==null || note.isEmpty()?null:new Tooltip(note));
        String content=draft==null?"需手动处理\n\n"+note:draft.editorPreview();
        if (format && pretty.isSelected()) {
            content=content.substring(0,content.length()-draft.body().length())+JsonMessage.format(draft.body(),true);
        }
        details.setWrapText(content.length()<=65536);
        details.setText(content);
        details.positionCaret(0);
    }

    private void toggle(Row item,boolean checked) {
        if (checked) picked.add(item.number());
        else picked.remove(item.number());
        list.getSelectionModel().select(item);
        if (selectedOnly.isSelected()) filter();
        else update();
    }

    private void update() {
        list.refresh();
        long hidden=picked.size()-list.getItems().stream().filter(item -> picked.contains(item.number())).count();
        counter.setText("显示 "+list.getItems().size()+"   ·   已选 "+picked.size()+(hidden>0?"（含筛选外 "+hidden+"）":""));
        save.setText(picked.isEmpty()?"保存所选":"保存所选 ("+picked.size()+")");
        save.setDisable(picked.isEmpty());
    }

    private void open() {
        var item=list.getSelectionModel().getSelectedItem();
        if (item!=null && item.supported() && catalog!=null) workbench.openSaved("",item.entry());
    }

    private void save() {
        var selected=Set.copyOf(picked);
        var doc=catalog;
        var sourceStore=store;
        if (doc==null || sourceStore==null || selected.isEmpty()) return;
        String name=target.getEditor().getText().strip();
        calculate("正在检查集合容量和同名请求…",() -> {
            if (!sourceStore.current()) throw new IllegalArgumentException("本机集合已变化，请重新解析后再保存");
            return doc.plan(sourceStore.book(),name,selected);
        },plan -> {
            if (doc!=catalog || store!=sourceStore) return;
            var list=new ComboBox<RequestCollections.Entry>();
            list.setId("import-review");
            list.setMaxWidth(Double.MAX_VALUE);
            list.getItems().setAll(plan.added());
            var text=view("import-review-text","",9);
            list.valueProperty().addListener((o,a,b) -> {
                if (b!=null) { text.setText(b.draft().editorPreview());text.positionCaret(0); }
            });
            list.getSelectionModel().selectFirst();
            String changes=(plan.append()?"追加到":"新建")+"「"+plan.group().name()+"」   ·   "+plan.added().size()+" 个请求";
            if (plan.renamed()>0) changes+="   ·   "+plan.renamed()+" 个同名请求已自动编号";
            var panel=column(title(changes),hint("不会替换原请求或修改已保存的场景。可逐项切换预览。"),list,text,
                    ApiCollectionPane.saveNotice("路径和业务内容以明文保存在本机。请先检查敏感信息。导入后需要重新选择服务、核对影响并补充鉴权。",
                            plan.added().stream().anyMatch(entry -> entry.draft().type()==BodyType.GRAPHQL)));
            panel.getStyleClass().add("ops-page");
            if (!confirm(this,"保存所选接口",panel,"确认保存",null,670) || closed() || doc!=catalog || store!=sourceStore) return;
            background("正在保存到本机集合…",() -> sourceStore.save(plan.book()),updated -> {
                store=updated;
                picked.clear();
                selectedOnly.setSelected(false);
                filter();
                target.getItems().setAll(updated.book().groups().stream().map(RequestCollections.Group::name).toList());
                target.setValue(plan.group().name());
                target.getEditor().setText(plan.group().name());
                status("已保存 "+plan.added().size()+" 个请求到「"+plan.group().name()+"」。未发送。");
                workbench.collectionsChanged(plan.group().name(),plan.added().getFirst().name());
                workbench.collections();
            });
        });
    }

    @Override void dispose() {
        tab=null;
        source.clear();
        details.clear();
        picked.clear();
        catalog=null;
        store=null;
    }

    private final class OperationCell extends ListCell<Row> {
        private final CheckBox chosen=new CheckBox();
        OperationCell() {
            chosen.setOnAction(e -> {
                var item=getItem();
                if (item!=null && item.supported()) toggle(item,chosen.isSelected());
            });
        }
        @Override protected void updateItem(Row item,boolean empty) {
            super.updateItem(item,empty);
            setText(null);
            setGraphic(null);
            setTooltip(null);
            if (empty || item==null) return;
            chosen.setSelected(picked.contains(item.number()));
            chosen.setDisable(!item.supported());
            chosen.setId("import-pick-"+item.number());
            chosen.setAccessibleText("选择 "+item.name());
            var name=label(item.name());
            name.setWrapText(false);
            var detail=hint(item.supported()?item.path():"需手动处理");
            detail.setWrapText(false);
            if (!item.supported()) detail.getStyleClass().add("api-check-fail");
            var content=new VBox(2,row(ApiTemplateBrowser.method(item.method()),fill(name)),detail);
            var line=row(chosen,fill(content));
            line.prefWidthProperty().bind(list.widthProperty().subtract(38));
            setGraphic(line);
            setTooltip(new Tooltip(item.folder()+" · "+item+"\n"+item.path()));
            setAccessibleText(item+" "+detail.getText());
        }
    }
}
