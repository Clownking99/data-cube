package com.datacube.fx;

import com.datacube.httpdebug.protocol.FlowValue;
import com.datacube.httpdebug.protocol.TargetParameters;
import com.datacube.httpdebug.protocol.VariableReferences;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.VariableStore.*;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.VBox;

import java.util.List;
import java.util.function.Supplier;
import static com.datacube.fx.OpsUi.*;

/** Only references are placed into an editable draft. Values are resolved once per review. */
final class ApiVariables {
    private final OpsPage page;
    private final OpsWorkbench owner;
    private final TextField address;
    private final Supplier<Scope> scope;
    private final Supplier<List<String>> references;
    private final CheckBox enabled = new CheckBox("本页引用变量");
    private final Label target = hint("");
    private final VBox rows = new VBox(0);
    private final Button enter, clear, clearAll;
    private final Tab tab;

    ApiVariables(OpsPage page, OpsWorkbench owner, TextField address, Supplier<Scope> scope,
                 Supplier<List<String>> references,Runnable changed) {
        this.page = page;
        this.owner = owner;
        this.address = address;
        this.scope = scope;
        this.references = references;
        enabled.setId("api-variables-enable");
        enabled.selectedProperty().addListener((o,a,b) -> changed.run());
        enter = primary("api-variable-enter","填写变量…",() -> page.attempt(this::fillInputs));
        clear = button("api-variables-clear","清空本服务…",() -> page.attempt(this::clear));
        clearAll = button("api-variables-clear-all","清空全部…",() -> page.attempt(this::clearAll));
        target.setId("api-variable-scope");
        var top = wrap(enabled,enter,clear,clearAll);
        var help = hint("可将 {{orderId}} 放入完整路径段、Query 值、业务请求头或表单值。JSON 写为 \"{{orderId}}\"，发送时保留原类型。");
        var limits = hint("本窗口内同一服务的请求可共用已保存的业务变量。关闭请求页仍保留，退出应用后清空。凭据请在鉴权页填写。");
        tab = tab("变量",scroll(column(top,target,rows,help,limits)));
        tab.setId("api-variables-tab");
        tab.setOnSelectionChanged(e -> {
            if (tab.isSelected()) refresh();
            else rows.getChildren().clear();
        });
    }

    Tab view() { return tab; }
    boolean enabled() { return enabled.isSelected(); }
    void enable() { enabled.setSelected(true); }

    void reset() {
        enabled.setSelected(false);
        target.setText("");
        rows.getChildren().clear();
        tab.setText("变量");
    }

    Use begin() {
        return enabled() ? owner.variables.begin(scope.get()) : null;
    }

    static FlowValue resolve(Use use,String name) {
        if (use==null) throw new IllegalArgumentException("检测到 {{变量名}}，请在「变量」页启用本页引用并核对目标");
        return use.resolve(name);
    }

    void refresh() {
        rows.getChildren().clear();
        clear.setDisable(true);
        enter.setDisable(true);
        enabled.setDisable(true);
        tab.setText("变量");
        if (page.closed()) return;
        var total = owner.variables.inventory().count();
        clearAll.setDisable(total==0);
        clearAll.setTooltip(new Tooltip("本窗口共 "+total+" / 64 项，清空后所有服务的变量都会删除"));
        Scope current;
        try { current=scope.get(); }
        catch (IllegalArgumentException | IllegalStateException invalid) {
            target.setText("请先填写完整 URL，或选择联调、预发布服务。生产查询不使用会话变量。");
            return;
        }
        enabled.setDisable(false);
        enter.setDisable(false);
        var items = owner.variables.list(current);
        tab.setText(items.isEmpty() ? "变量" : "变量 ("+items.size()+")");
        target.setText((current.registration()==null ? "临时服务" : current.service().caption())+"   ·   "
                +current.service().baseUrl()+"   ·   "+items.size()+" 项");
        clear.setDisable(items.isEmpty());
        if (!tab.isSelected()) return;
        if (items.isEmpty()) {
            rows.getChildren().add(label("可直接填写本页需要的变量，或在收到响应后从「断言与提取」保存字段。"));
            return;
        }
        int i = 0;
        for (var item : items) {
            String prefix = "api-variable-"+i++;
            String marker = "{{"+item.name()+"}}";
            var title = label(marker+"    ·    "+item.value().type());
            title.setId(prefix+"-name");
            var copy = button(prefix+"-copy","复制引用",() -> page.attempt(() -> {
                ensure(current,item);
                var content = new ClipboardContent();
                content.putString(marker);
                if (!Clipboard.getSystemClipboard().setContent(content)) throw new IllegalArgumentException("剪贴板不可用");
                page.status("已复制占位符 "+marker+"，未复制实际值。");
            }));
            var inspect = button(prefix+"-inspect","查看",() -> page.attempt(() -> inspect(current,item)));
            var query = button(prefix+"-query","加到 Query",() -> page.attempt(() -> append(current,item)));
            var remove = button(prefix+"-delete","删除",() -> page.attempt(() -> {
                ensure(current,item);
                owner.variables.remove(current,item);
                owner.variablesChanged();
                refresh();
                page.status("变量已删除。引用它的请求须补齐后才能发送。");
            }));
            var line = row(fill(title),inspect,query,copy,remove);
            line.getStyleClass().add("api-flow-row");
            rows.getChildren().add(line);
        }
    }

    private void fillInputs() {
        if (page.closed() || page.busy()) return;
        var expected=scope.get();
        var before=owner.variables.list(expected);
        List<String> missing;
        try {
            var existing=before.stream().map(Item::name).toList();
            missing=references.get().stream().filter(name -> !existing.contains(name)).toList();
        } catch (IllegalArgumentException incomplete) {
            // Still allow the user to prepare variables while editing an incomplete request.
            missing=List.of();
        }
        var form=new ApiVariableEditor(missing,before,owner.variables.inventory().count());
        var items=form.open(page,(expected.registration()==null?"临时服务":expected.service().caption())+"   ·   "+expected.service().baseUrl());
        if (items.isEmpty() || page.closed() || page.busy()) return;
        var names=items.stream().map(Item::name).toList();
        var replacing=before.stream().map(Item::name).filter(names::contains).toList();
        if (!replacing.isEmpty() && !confirm(page,"替换同名变量",
                "将替换 "+String.join("、",replacing)+"。其他请求下一次核对时将使用新值。","替换变量")) return;
        if (page.closed() || page.busy()) return;
        if (!scope.get().equals(expected)) throw new IllegalArgumentException("服务已更换，请重新核对变量");
        owner.variables.put(expected,items,before);
        enable();
        owner.variablesChanged();
        refresh();
        page.status("已填写 "+items.size()+" 个业务变量，同一服务的其他请求也可引用。未发送。");
    }

    private void inspect(Scope expected,Item selected) {
        ensure(expected,selected);
        var dialog = new Dialog<Void>();
        dialog.initOwner(owner(page));
        dialog.setTitle("DataCube · 核对变量");
        dialog.setHeaderText("{{"+selected.name()+"}}   ·   "+selected.value().type());
        var value = label(selected.value().literal());
        value.setId("api-variable-inspected");
        var content = column(hint(expected.service().baseUrl()),value,
                hint("按 JSON 字面量展示。路径、Query、表单和请求头使用值本身。"));
        var pane = dialog.getDialogPane();
        pane.setPrefWidth(480);
        pane.setContent(scroll(content));
        pane.getButtonTypes().setAll(ButtonType.CLOSE);
        dialog.setResizable(true);
        try { dialog.showAndWait(); }
        finally { value.setText(""); }
    }

    private void ensure(Scope expected,Item selected) {
        if (!scope.get().equals(expected) || owner.variables.list(expected).stream().noneMatch(x -> x==selected)) {
            refresh();
            throw new IllegalArgumentException("变量或目标已变化，请重新选择");
        }
    }

    private void append(Scope expected,Item item) {
        ensure(expected,item);
        var raw = address.getText();
        var parsed = RequestAddress.parse(raw);
        var path = parsed.target();
        if (TargetParameters.present(path) && !VariableReferences.present(path)) {
            throw new IllegalArgumentException("请勿混用手填路径参数与变量引用");
        }
        if (!item.name().matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
            throw new IllegalArgumentException("请用英文参数名，在地址栏手动填入该变量引用");
        }
        String next = parsed.origin()+path+(!path.contains("?") ? "?" : path.endsWith("?") || path.endsWith("&") ? "" : "&")
                +item.name()+"={{"+item.name()+"}}";
        RequestAddress.parse(next);
        address.setText(next);
        if (!next.equals(address.getText())) throw new IllegalArgumentException("地址未更新，请核对已锁定的目标");
        enabled.setSelected(true);
        page.status("已添加 Query 引用并启用本页变量。请检查地址和同名参数，未发送。");
    }

    private void clearAll() {
        var before = owner.variables.inventory();
        if (before.count()==0 || !confirm(page,"清空本窗口的全部变量",
                "将删除所有服务的 "+before.count()+" 个变量，其他请求页也会受影响。已发出的请求不会撤销。","全部清空")) return;
        if (page.closed() || page.busy()) return;
        owner.variables.clearAll(before);
        owner.variablesChanged();
        refresh();
        page.status("已清空本窗口的全部变量。");
    }

    private void clear() {
        var current = scope.get();
        List<Item> before = owner.variables.list(current);
        if (!confirm(page,"清空本服务的变量","其他请求页也将失去这些引用，已发出的请求不会撤销。","清空")) return;
        if (page.closed() || page.busy() || !current.equals(scope.get())) return;
        var after = owner.variables.list(current);
        if (before.size()!=after.size() || before.stream().anyMatch(item -> after.stream().noneMatch(i -> i==item))) {
            throw new IllegalArgumentException("变量已变化，请重新确认");
        }
        owner.variables.clear(current);
        owner.variablesChanged();
        refresh();
        page.status("已清空本服务变量。");
    }
}
