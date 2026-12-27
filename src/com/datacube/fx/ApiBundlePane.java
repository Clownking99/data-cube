package com.datacube.fx;

import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.*;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.workspace.TemplateBundle.Status;

/** Compose an explicit selection, or inspect an immutable imported package. No transport or site editor. */
final class ApiBundlePane extends OpsPage {
    private final OpsWorkbench owner;
    private final TemplateBundle incoming;
    private final Map<ApiTemplate,TemplateBundle.Item> items = new LinkedHashMap<>();
    private final ListView<ApiTemplate> list = new ListView<>();
    private final StackPane preview = new StackPane();
    private final Label count = title("");
    private final Label noticeLine = hint("");
    private final Button include = button("bundle-include","加入",() -> attempt(this::toggle));
    private final Button attach = button("bundle-attach","附公开对照…",() -> attempt(this::attach));
    private final Button detach = button("bundle-detach","移除对照",() -> attempt(this::detach));
    private final Button inspect = button("bundle-inspect","离线核对",() -> attempt(this::inspect));
    private final Button submit;
    private final String fileHash;
    private final ApiTemplate initial;
    private ApiWorkspace.Snapshot reviewed;

    private ApiBundlePane(OpsWorkbench owner,ApiTemplate template,TemplateBundle incoming,String fileHash) {
        super("api-bundle-page");
        this.owner = owner;
        this.incoming = incoming;
        this.fileHash = fileHash;
        initial = template;
        reviewed = owner.workspace().snapshot();
        if (incoming == null) {
            items.put(template,new TemplateBundle.Item(template,null));
            submit = primary("bundle-export","预览整包并导出…",() -> attempt(this::export));
        } else {
            incoming.items().forEach(item -> items.put(item.template(),item));
            submit = primary("bundle-install","保存新版本…",() -> attempt(this::install));
        }
    }

    static ApiBundlePane pack(OpsWorkbench owner,ApiTemplate selected) {
        return new ApiBundlePane(owner,selected,null,"");
    }

    static ApiBundlePane review(OpsWorkbench owner,TemplateBundle incoming,String fileHash) {
        return new ApiBundlePane(owner,incoming.items().getFirst().template(),incoming,fileHash);
    }

    @Override void init() {
        boolean importing = incoming != null;
        list.setId("bundle-templates");
        list.setMinSize(0,0);
        list.setCellFactory(view -> new ListCell<>() {
            @Override protected void updateItem(ApiTemplate template,boolean empty) {
                super.updateItem(template,empty);
                if (empty || template == null || closed()) { setText(null); setTooltip(null); return; }
                var item = items.get(template);
                String state = importing ? item.status(reviewed).toString() : item != null ? "已选" : "可选";
                String sample = item != null && item.vector() != null ? "  ·  附对照" : "";
                setText(state+"    "+template.name()+"  v"+template.version()+"\n"+template.group()+"  ·  "+template.method()+sample);
                setTooltip(new Tooltip(template.label()+"\n"+template.method()+"  "+template.path()));
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((o,old,next) -> update());
        preview.setMinSize(0,0);
        count.setId("bundle-count");
        noticeLine.setId("bundle-notice");
        var head = column(row(fill(count),submit),noticeLine);
        if (importing) {
            var hash = input("bundle-file-hash","");
            hash.setEditable(false);
            hash.setText(fileHash);
            head.getChildren().add(field("文件 SHA-256",hash));
            list.getItems().setAll(items.keySet());
        } else {
            list.getItems().setAll(reviewed.templates());
        }
        var controls = importing ? wrap(inspect) : wrap(include,attach,detach,inspect);
        var detail = split(Orientation.HORIZONTAL,.36,column(fill(list),controls),column(fill(preview)));
        setTop(head);
        setCenter(detail);
        head.disableProperty().bind(busyProperty());
        detail.disableProperty().bind(busyProperty());
        list.getSelectionModel().select(initial);
        list.scrollTo(initial);
        status(importing ? "仅检查了包结构、校验值和模板对应关系。请独立确认来源，核对样例后再保存。"
                : "选中左侧其他版本可继续加入。对照只从明确指定的公开文件载入，不会读取请求页的材料。");
    }

    @Override void catalogChanged() {
        if (closed() || reviewed == owner.workspace().snapshot()) return;
        if (incoming == null) {
            // Keep the operator's explicit selection frozen. Nothing from a refreshed catalog is added.
            status("本机目录已变化。当前仍使用打开时的模板版本，新版本请重新制作。");
        } else {
            reviewed = owner.workspace().snapshot();
            update();
            status("已按最新本机目录刷新对照，请重新核对。");
        }
    }

    private void update() {
        if (closed()) return;
        var template = list.getSelectionModel().getSelectedItem();
        var current = items.get(template);
        boolean sample = current != null && current.vector() != null;
        long samples = items.values().stream().filter(i -> i.vector() != null).count();
        if (incoming == null) {
            include.setText(current == null ? "加入" : "移出");
            include.setDisable(template == null || current == null && items.size() >= TemplateBundle.MAX_ITEMS);
            boolean signed = template != null && template.signing().algorithm() != SignatureRule.Algorithm.NONE;
            attach.setDisable(current == null || !signed);
            show(attach,!sample);
            show(detach,sample);
            count.setText("已选 "+items.size()+" / "+TemplateBundle.MAX_ITEMS+" 个版本  ·  "+samples+" 份对照");
            noticeLine.setText("只附可公开的合成材料。请逐项核对路径、业务头、正文及预期原文，不要附上真实数据或密钥。");
            submit.setDisable(items.isEmpty());
        } else {
            long added = items.values().stream().filter(i -> i.status(reviewed) == Status.NEW).count();
            long conflicts = items.values().stream().filter(i -> i.status(reviewed) == Status.CONFLICT).count();
            count.setText("新增 "+added+"  ·  已有 "+(items.size()-added-conflicts)+"  ·  冲突 "+conflicts+"  ·  对照 "+samples);
            noticeLine.setText(conflicts > 0 ? "有同名同版本但协议不同的模板，整包暂停保存。请提供新的独立版本。"
                    : added == 0 ? "本机已有全部版本。仍可从包内打开公开对照。"
                    : "只保存新增模板。公开对照留在原文件中，现场服务与已有许可保持原状。");
            submit.setDisable(added == 0 || conflicts != 0);
        }
        show(inspect,sample);
        list.refresh();
        preview.getChildren().clear();
        if (template != null) {
            var panel = new ApiTemplateReview(reviewed,template,null);
            if (sample) panel.attachPublicSample(current.publicJson());
            preview.getChildren().setAll(panel.node());
        }
    }

    private void toggle() {
        var template = list.getSelectionModel().getSelectedItem();
        if (template == null) return;
        if (!items.containsKey(template)) {
            if (items.size() >= TemplateBundle.MAX_ITEMS) throw new IllegalArgumentException("已达单包版本上限，请分开制作");
            items.put(template,new TemplateBundle.Item(template,null));
        } else items.remove(template);
        update();
    }

    private void attach() {
        Path file = choose(this,"选择已获授权的公开对照文件",null);
        if (file != null) attachFile(file);
    }

    void attachFile(Path file) {
        var t = list.getSelectionModel().getSelectedItem();
        if (incoming != null || !items.containsKey(t)) return;
        background("正在核对文件与模板版本…",
                () -> new TemplateBundle.Item(t,TemplateFile.loadLocal(file,PublicVector.LIMIT)),item -> {
                    items.put(t,item);
                    update();
                    status("已附上 "+t.label()+" 的公开对照。请在右侧核对完整内容，签名输出需另行验证。");
                });
    }

    private void detach() {
        var t = list.getSelectionModel().getSelectedItem();
        if (items.containsKey(t)) items.put(t,new TemplateBundle.Item(t,null));
        update();
        status("已从待导出内容中移除对照，原文件保留。");
    }

    private void inspect() {
        var item = items.get(list.getSelectionModel().getSelectedItem());
        if (item != null && item.vector() != null) owner.inspectVector(item);
    }

    private void export() {
        var selection = List.copyOf(items.values());
        background("正在生成联调包并检查大小…",() -> new TemplateBundle(selection),bundle -> {
            var content = view("bundle-export-preview","",17);
            content.setText(bundle.content());
            var info = column(label("共 "+selection.size()+" 个模板版本。请检查将写入文件的全部文字。"),content,
                    hint("只可交付授权公开样例。请确认不含现场资料、测试密钥、真实凭据或业务值。"));
            if (!confirm(this,"预览联调包",info,"确认内容并选择新文件",null,760)) {
                status("已取消导出，未写入文件。");
                return;
            }
            var target = choose(this,"保存联调包","datacube-bundle-"+bundle.sha256().substring(0,12)+".json");
            if (target == null) { status("未选择文件，已取消导出。"); return; }
            background("正在保存到新文件…",() -> { bundle.saveNew(target); return bundle.sha256(); },
                    hash -> status("联调包已导出 · 文件 SHA-256  "+hash));
        });
    }

    private void install() {
        var state = reviewed;
        var summary = view("bundle-install-summary","",9);
        summary.setText(incoming.items().stream().map(i -> i.status(state)+"   "+i.template().label()+"   "+i.template().shortId())
                .collect(java.util.stream.Collectors.joining("\n")));
        if (!confirm(this,"核对整包变更",column(summary,
                hint("仅新增独立模板版本，不替换已有内容或分配许可。需要再次核对公开样例时请保留联调包。")),
                "保存新增版本",null,680)) return;
        background("正在一次性保存新增模板…",() -> {
            int added = owner.workspace().install(incoming,state);
            owner.load();
            return added;
        },added -> {
            owner.refresh();
            status("已保存 "+added+" 个版本，未绑定现场。可在「模板管理」查找并打开。");
        });
    }

    @Override void dispose() {
        preview.getChildren().clear();
        list.getItems().clear();
        items.clear();
    }
}
