package com.datacube.fx;

import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.TargetParameters;
import com.datacube.httpdebug.workspace.RequestAddress;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.StringJoiner;

import static com.datacube.fx.OpsUi.*;

/** A view of the address bar, never a second set of parameters appended at dispatch time. */
final class ApiQueryEditor {
    private static final int MAX_ROWS = 64;
    private static final String TIP = "改动同步到地址栏。只编码编辑过的内容，保留原有顺序和重复项。";
    private final TextField address;
    private final Runnable changed;
    private final boolean template;
    private final VBox rows = new VBox(6);
    private final List<Entry> entries = new ArrayList<>();
    private final Label notice = hint("");
    private final Button add = WorkspaceIcon.PLUS.on(button("api-query-add","添加参数",this::add));
    private final Tab tab;
    private boolean updating;
    private boolean loaded;
    private String prefix = "";
    private String problem;

    ApiQueryEditor(TextField address, Runnable changed, boolean template, Button parameters) {
        this.address = address;
        this.changed = changed;
        this.template = template;
        var actions = row(fill(title("Query 参数")),parameters,add);
        show(add,!template);
        var list = scroll(rows);
        list.setFitToWidth(true);
        list.setPrefViewportHeight(110);
        rows.setPadding(new Insets(3,4,3,0));
        tab = tab("参数",column(actions,fill(list),notice));
        tab.setId("api-query-tab");
        tab.selectedProperty().addListener((o,old,selected) -> { if (selected && !loaded) load(); });
        address.textProperty().addListener((o,old,value) -> {
            if (updating) return;
            clear();
            if (tab.isSelected()) load();
        });
    }

    Tab view() { return tab; }

    void reset() {
        clear();
        if (tab.isSelected()) load();
    }

    void clear() {
        entries.clear();
        rows.getChildren().clear();
        loaded = false;
        prefix = "";
        problem = null;
    }

    void validate() {
        if (problem != null) throw new IllegalArgumentException(problem);
    }

    private void load() {
        loaded = true;
        add.setDisable(true);
        String value = address.getText();
        int query = value.indexOf('?');
        prefix = query < 0 ? value : value.substring(0,query);
        if (TargetParameters.present(value)) {
            notice.setText("地址中有占位符，请通过「路径参数」填写。修改地址后需要重新填写。");
            return;
        }
        try { RequestAddress.parse(value); }
        catch (IllegalArgumentException invalid) {
            notice.setText("请先修正地址栏中的 URL。"+invalid.getMessage());
            return;
        }
        if (query >= 0 && query + 1 < value.length()) {
            String[] parts = value.substring(query+1).split("&",MAX_ROWS+1);
            if (parts.length > MAX_ROWS) {
                notice.setText("超过 "+MAX_ROWS+" 个参数，请直接编辑地址栏。");
                return;
            }
            for (String part : parts) insert(part);
        }
        if (entries.isEmpty() && !template) insert(null);
        add.setDisable(entries.size() >= MAX_ROWS);
        notice.setText(template ? (entries.isEmpty() ? "该模板没有 Query 参数。" : "模板参数仅供查看，修改请点「填写参数」。") : TIP);
    }

    private void add() {
        if (template || !loaded || entries.size() >= MAX_ROWS) return;
        insert(null);
        entries.getLast().key.requestFocus();
        add.setDisable(entries.size() >= MAX_ROWS);
    }

    private void insert(String original) {
        var entry = new Entry(original);
        entries.add(entry);
        rows.getChildren().add(entry.row);
    }

    /** Any invalid edit makes the previous URL unsendable until corrected or replaced. */
    private void write() {
        if (updating || template) return;
        var query = new StringJoiner("&");
        int active = 0;
        try {
            for (var entry : entries) {
                if (!entry.enabled.isSelected()) continue;
                String pair = entry.pair();
                if (pair == null) continue;
                query.add(pair);
                active++;
                if (query.length() > 8192) throw new IllegalArgumentException("Query 过长，请缩短参数。");
            }
            String next = active == 0 ? prefix : (prefix.isEmpty() ? "/" : prefix)+"?"+query;
            RequestAddress.parse(next);
            updating = true;
            boolean same = next.equals(address.getText());
            if (!same) address.setText(next);
            if (!next.equals(address.getText())) throw new IllegalArgumentException("地址已锁定，请核对当前目标。");
            if (same && problem != null) changed.run();
            problem = null;
            notice.setText(TIP);
        } catch (IllegalArgumentException e) {
            problem = "参数未同步，"+e.getMessage();
            notice.setText(problem);
            changed.run();
        } finally {
            updating = false;
        }
    }

    private final class Entry {
        final TextField key = input(null,"参数名");
        final TextField value = input(null,"值");
        final CheckBox enabled = new CheckBox();
        final HBox row;
        final String original;
        final String rawKey, rawValue, initialKey, initialValue;

        Entry(String original) {
            this.original = original;
            int eq = original == null ? -1 : original.indexOf('=');
            rawKey = original == null ? "" : eq < 0 ? original : original.substring(0,eq);
            rawValue = eq < 0 ? "" : original.substring(eq+1);
            initialKey = decode(rawKey);
            initialValue = decode(rawValue);
            key.setText(initialKey);
            value.setText(initialValue);
            key.getStyleClass().add("api-query-key");
            value.getStyleClass().add("api-query-value");
            key.setAccessibleText("Query 参数名");
            value.setAccessibleText("Query 参数值");
            enabled.setAccessibleText("启用此参数");
            enabled.setSelected(true);
            key.setEditable(!template);
            value.setEditable(!template);
            key.setPrefColumnCount(10);
            value.setPrefColumnCount(21);
            var remove = WorkspaceIcon.CLEAR.on(button(null,"",this::remove));
            remove.getStyleClass().add("api-query-remove");
            remove.setAccessibleText("移除此参数");
            remove.setTooltip(new Tooltip("移除此参数"));
            show(enabled,!template);
            show(remove,!template);
            row = row(enabled,fill(key),fill(value),remove);
            row.getStyleClass().add("api-query-row");
            key.disableProperty().bind(enabled.selectedProperty().not());
            value.disableProperty().bind(enabled.selectedProperty().not());
            if (!template) {
                key.textProperty().addListener((o,a,b) -> write());
                value.textProperty().addListener((o,a,b) -> write());
                enabled.selectedProperty().addListener((o,a,b) -> write());
            }
        }

        private void remove() {
            if (template || !entries.remove(this)) return;
            rows.getChildren().remove(row);
            add.setDisable(false);
            write();
        }

        private String pair() {
            String name = key.getText(), text = value.getText();
            if (name.equals(initialKey) && text.equals(initialValue)) return original;
            if (name.isEmpty() && text.isEmpty()) return null;
            if (name.isEmpty()) throw new IllegalArgumentException("请填写参数名。");
            return (name.equals(initialKey) ? rawKey : HttpFields.encodeComponent(name))+"="
                    +(text.equals(initialValue) ? rawValue : HttpFields.encodeComponent(text));
        }

        private static String decode(String raw) {
            // URI query semantics, not form encoding. A literal plus must not turn into a space.
            return URLDecoder.decode(raw.replace("+","%2B"),StandardCharsets.UTF_8);
        }
    }
}
