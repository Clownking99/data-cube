package com.datacube.fx;

import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.RequestRecipe.Header;
import com.datacube.httpdebug.workspace.ApiTemplate;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

import static com.datacube.fx.OpsUi.*;

/** The raw input remains authoritative. A pending invalid row blocks every consumer, including identity setup. */
final class ApiHeaderEditor {
    private static final int MAX_ROWS = 64;
    private final ApiTemplate template;
    private final TextArea raw;
    private final Runnable changed;
    private final VBox rows = new VBox(6);
    private final List<ApiFieldRow> entries = new ArrayList<>();
    private final Label notice = hint("");
    private final Button add = WorkspaceIcon.PLUS.on(button("api-header-add","添加请求头",this::add));
    private final Button mode = button("api-header-mode","批量编辑",this::toggle);
    private final ScrollPane table = scroll(rows);
    private boolean updating;
    private boolean loaded;
    private String problem;

    ApiHeaderEditor(ApiTemplate template,TextArea raw,Runnable changed) {
        this.template = template;
        this.raw = raw;
        this.changed = changed;
        raw.setAccessibleText("业务请求头，每行一个名称和值");
        raw.textProperty().addListener((o,before,after) -> {
            if (updating) return;
            clear();
            if (table.isManaged()) load();
            else if (raw.isManaged()) showTable(false);
        });
        table.setPrefViewportHeight(110);
        rows.setPadding(new Insets(3,4,3,0));
        notice.setId("api-header-note");
    }

    Node view(Button identity,Label status) {
        if (template != null && template.headerNames().isEmpty()) {
            show(raw,false);
            show(table,false);
            return column(label("此版本没有需要填写的业务头。"),raw);
        }
        var title = row(fill(title("业务请求头")),mode,add);
        var fields = new StackPane(table,raw);
        fields.setMinSize(0,0);
        var panel = column(title);
        if (ApiSiteIdentity.supported(template)) {
            title.getChildren().add(1,identity);
            panel.getChildren().add(status);
        }
        panel.getChildren().addAll(fill(fields),notice);
        load();
        return panel;
    }

    List<Header> read() {
        if (problem != null) throw new IllegalArgumentException(problem);
        var headers = ApiMessageEditor.headers(raw.getText());
        // Keep existing versioned protocols readable. New freeform credentials have their own masked slot.
        if (template == null && headers.stream().anyMatch(h -> h.name().toLowerCase(java.util.Locale.ROOT).contains("api_key"))) {
            throw new IllegalArgumentException("API Key 请在鉴权区配置，值不会写入业务头草稿");
        }
        return headers;
    }

    void clear() {
        entries.clear();
        rows.getChildren().clear();
        problem = null;
        loaded = false;
    }

    void reset() {
        clear();
        if (template == null || !template.headerNames().isEmpty()) load();
    }

    private void toggle() {
        if (problem != null) { warn(problem); return; }
        if (table.isVisible()) {
            showTable(false);
            raw.requestFocus();
        } else if (loaded) showTable(true);
        else load();
    }

    private void showTable(boolean visible) {
        show(raw,!visible);
        show(table,visible);
        show(add,visible && template == null);
        add.setDisable(entries.size() >= MAX_ROWS);
        mode.setText(visible ? "批量编辑" : "逐行编辑");
        mode.setDisable(false);
        notice.getStyleClass().remove("ops-warning");
        if (!visible && entries.stream().anyMatch(e -> !e.enabled.isSelected())) {
            notice.setText("只显示已启用的请求头。编辑原文后会丢弃未启用的行。");
        } else if (!visible) notice.setText("每行一个请求头，例如 X-Tenant-Id: example。授权和签名头由对应设置生成。");
        else notice.setText(template == null ? "授权和签名头由对应设置生成。未勾选的行不会参与签名或发送。"
                : "按模板顺序填写。已从现场标识读取的头请留空值。");
    }

    private void load() {
        clear();
        try {
            var headers = ApiMessageEditor.headers(raw.getText());
            if (headers.size() > MAX_ROWS) throw new IllegalArgumentException("业务请求头最多 64 行。");
            if (template != null && !headers.stream().map(Header::name).toList().equals(template.headerNames())) {
                throw new IllegalArgumentException("请保留模板头名和顺序。");
            }
            if (headers.stream().anyMatch(h -> h.value().chars().anyMatch(Character::isISOControl))) {
                throw new IllegalArgumentException("请先移除请求头中的控制字符。");
            }
            for (var h : headers) insert(h.name(),h.value());
            if (entries.isEmpty() && template == null) insert("","");
            loaded = true;
            showTable(true);
        } catch (IllegalArgumentException invalid) {
            showTable(false);
            warn(invalid.getMessage());
        }
    }

    private void add() {
        if (template != null || entries.size() >= MAX_ROWS || !loaded) return;
        insert("","");
        entries.getLast().key.requestFocus();
        add.setDisable(entries.size() >= MAX_ROWS);
    }

    private void insert(String key,String value) {
        var field = new ApiFieldRow("api-header","请求头","名称，如 X-Trace-Id",template != null,this::remove);
        field.key.setText(key);
        field.value.setText(value);
        field.watch(this::write);
        entries.add(field);
        rows.getChildren().add(field.row);
    }

    private void remove(ApiFieldRow field) {
        if (template != null || !entries.remove(field)) return;
        rows.getChildren().remove(field.row);
        add.setDisable(false);
        write();
    }

    private void warn(String message) {
        notice.setText(message);
        if (!notice.getStyleClass().contains("ops-warning")) notice.getStyleClass().add("ops-warning");
    }

    private void write() {
        if (updating || !loaded) return;
        var text = new StringJoiner("\n");
        try {
            var names = new java.util.TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
            for (var field : entries) {
                if (!field.enabled.isSelected()) continue;
                String key = field.key.getText(), value = field.value.getText();
                if (key.isEmpty() && value.isEmpty()) continue;
                if (key.isEmpty()) throw new IllegalArgumentException("请填写请求头名称。");
                HttpFields.businessName(key);
                if (!names.add(key)) throw new IllegalArgumentException("请求头名称重复，忽略大小写。");
                if (value.length() > 8192) throw new IllegalArgumentException("请求头值过长。");
                text.add(key+": "+value);
                if (text.length() > 32768) throw new IllegalArgumentException("业务头超出上限。");
            }
            updating = true;
            String next = text.toString();
            if (!raw.getText().equals(next)) raw.setText(next);
            else if (problem != null) changed.run();
            problem = null;
            showTable(true);
        } catch (IllegalArgumentException invalid) {
            problem = "请求头未同步，"+invalid.getMessage();
            warn(problem);
            mode.setDisable(true);
            changed.run();
        } finally { updating = false; }
    }
}
