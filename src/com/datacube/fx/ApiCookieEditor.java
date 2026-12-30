package com.datacube.fx;

import com.datacube.httpdebug.protocol.CookieSession;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;

import static com.datacube.fx.OpsUi.*;

/** Session controls belong to the request, including when a second tab uses the same address. */
final class ApiCookieEditor {
    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());
    private final CookieSession jar = new CookieSession();
    private final OpsPage page;
    private final Runnable changed;
    private final Supplier<ServiceBinding> service;
    private final Supplier<String> target;
    private final Tab tab;
    private final CheckBox enabled = new CheckBox("启用本页 Cookie");
    private final Label state = hint("");
    private final Label last = hint("");
    private final Label help = hint("仅当前标签和同一 HTTPS 服务。开启后接收 Set-Cookie，每次发送前按路径和有效期筛选。值不回显，切换目标或关闭标签后清除。");
    private final VBox list = new VBox(0);
    private final Button add = button("api-cookie-add","添加",() -> edit(null));
    private final Button clear = button("api-cookie-clear","清空",this::clear);
    private final TextField name = input("api-cookie-name","如 SESSIONID");
    private final PasswordField value = secret("api-cookie-value","只填值，不带名称和属性");
    private final TextField path = input("api-cookie-path","以 / 开头的完整路径");
    private final TextField ttl = input("api-cookie-ttl","有效秒数，留空至本页关闭");
    private final javafx.scene.layout.HBox tools;
    private final Label heading = title("");
    private final javafx.animation.PauseTransition expires = new javafx.animation.PauseTransition();
    private final VBox editing;
    private final ScrollPane pane;
    private CookieSession.Key replacing;
    private boolean production;

    ApiCookieEditor(OpsPage page, Runnable changed, Supplier<ServiceBinding> service, Supplier<String> target) {
        this.page = page;
        this.changed = changed;
        this.service = service;
        this.target = target;
        enabled.setId("api-cookie-enable");
        enabled.setOnAction(e -> page.attempt(this::toggle));
        state.setId("api-cookie-state");
        last.setId("api-cookie-last");
        list.setId("api-cookie-list");
        var save = primary("api-cookie-save","保存到本页",() -> page.attempt(this::save));
        var cancel = button("api-cookie-cancel","取消",this::cancel);
        editing = column(row(fill(heading),save,cancel),field("名称",name),field("值",value),field("路径",path),field("有效期（秒）",ttl));
        editing.setPadding(javafx.geometry.Insets.EMPTY);
        show(editing,false);
        tools = row(enabled,fill(new javafx.scene.layout.Region()),add,clear);
        tools.setId("api-cookie-tools");
        pane = scroll(column(tools,state,deferHiddenFields(editing),last,list,help));
        tab = tab("Cookie",pane);
        tab.setId("api-cookie-tab");
        expires.setOnFinished(e -> {
            if (page.closed()) return;
            if (page.busy()) {
                expires.setDuration(javafx.util.Duration.seconds(1));
                expires.playFromStart();
            } else {
                int before = list.getChildren().size();
                refresh();
                if (before != list.getChildren().size()) changed.run();
            }
        });
        tab.setOnSelectionChanged(e -> { if (tab.isSelected()) refresh(); });
        refresh();
    }

    Tab view() { return tab; }
    boolean hasState() { return jar.hasState(); }

    void production(boolean production) {
        if (this.production == production) return;
        this.production = production;
        if (production) reset();
        else refresh();
    }

    private void toggle() {
        try {
            if (enabled.isSelected()) {
                if (production) throw new IllegalArgumentException("生产环境不能启用本页 Cookie");
                jar.enable(service.get().baseUrl());
            } else jar.pause();
            changed.run();
        } finally { refresh(); }
    }

    CookieSession.Plan plan(ServiceBinding binding, String requestTarget) {
        if (editing.isVisible()) throw new IllegalArgumentException("请在 Cookie 页保存或取消正在编辑的条目");
        return jar.plan(binding == null ? null : binding.baseUrl(),requestTarget,Instant.now());
    }

    boolean receive(CookieSession.Updates updates) {
        var result = jar.apply(updates,Instant.now());
        if (result == null) return false;
        last.setText("上次接收   保存 "+result.stored()+" 项   ·   到期删除 "+result.deleted()+" 项   ·   忽略 "+result.ignored()+" 项");
        refresh();
        return true;
    }

    void reset() {
        jar.reset();
        last.setText("");
        cancel();
    }

    private void clear() {
        jar.clear();
        last.setText("");
        refresh();
        changed.run();
    }

    private void edit(CookieSession.Key key) {
        replacing = key;
        heading.setText(key == null ? "添加 Cookie" : "替换 Cookie");
        name.setText(key == null ? "" : key.name());
        path.setText(key == null ? "/" : key.path());
        name.setEditable(key == null);
        path.setEditable(key == null);
        value.setText("");
        ttl.setText("");
        value.setPromptText(key == null ? "只填值，不带名称和属性" : "输入新值，原值不回显");
        show(editing,true);
        refresh();
        pane.setVvalue(0);
        (key == null ? name : value).requestFocus();
        changed.run();
    }

    private void cancel() {
        replacing = null;
        show(editing,false);
        name.setText("");
        path.setText("");
        value.setText("");
        ttl.setText("");
        refresh();
    }

    private void save() {
        if (!editing.isVisible()) return;
        if (value.getText().isEmpty()) throw new IllegalArgumentException("请填写 Cookie 值，要移除时请选择删除");
        Instant now = Instant.now();
        var seconds = ttl.getText().strip();
        if (!seconds.isEmpty() && (!seconds.matches("[1-9][0-9]{0,7}") || Integer.parseInt(seconds) > 34_560_000)) {
            throw new IllegalArgumentException("有效期请填 1 至 34560000 秒，或留空使用本页会话");
        }
        var key = new CookieSession.Key(name.getText(),path.getText());
        boolean exists = jar.list(null,now).stream().anyMatch(i -> i.key().equals(key));
        if (replacing == null && exists) throw new IllegalArgumentException("同名、同路径 Cookie 已存在，请在原条目选择替换");
        if (replacing != null && (!replacing.equals(key) || !exists)) throw new IllegalArgumentException("原条目已变化或过期，请取消后重新添加");
        jar.put(key.name(),value.getText(),key.path(),seconds.isEmpty() ? null : now.plusSeconds(Integer.parseInt(seconds)),now);
        cancel();
        changed.run();
    }

    void refresh() {
        enabled.setSelected(jar.enabled());
        boolean edit = editing.isVisible();
        show(tools,!edit);
        show(state,!edit);
        enabled.setDisable(production || edit);
        String requestTarget = null;
        if (jar.hasState()) {
            try { requestTarget = target.get(); }
            catch (IllegalArgumentException invalid) { /* An unfinished address has no match. */ }
        }
        Instant now = Instant.now();
        var items = jar.list(requestTarget,now);
        expires.stop();
        items.stream().map(CookieSession.Info::until).filter(java.util.Objects::nonNull)
                .min(Instant::compareTo).ifPresent(until -> {
                    long wait = until.isAfter(now.plusSeconds(60)) ? 60_000 : Math.max(1,Duration.between(now,until).toMillis()+1);
                    expires.setDuration(javafx.util.Duration.millis(wait));
                    expires.playFromStart();
                });
        int size = items.size();
        long sending = items.stream().filter(i -> i.selected() && i.matches()).count();
        tab.setText(size == 0 ? "Cookie" : "Cookie ("+size+")");
        state.setText(production ? "生产查询沿用已核准的模板，不能启用 Cookie。"
                : !jar.enabled() ? size == 0 ? "未启用，不发送也不保存 Cookie。" : "已暂停收发，本页保留 "+size+" 项。"
                : size == 0 ? "已启用。可手动添加，或先发送一次请求接收 Cookie。"
                : "当前路径将发送 "+sending+" 项   ·   本页 "+size+" / "+CookieSession.LIMIT+" 项");
        add.setDisable(!jar.enabled() || edit || size >= CookieSession.LIMIT);
        clear.setDisable(edit || size == 0);
        show(list,size > 0 && !edit);
        show(last,!last.getText().isEmpty() && !edit);
        show(help,!edit && !production);
        list.getChildren().clear();
        if (edit) return;
        int index = 0;
        for (var info : items) {
            var key = info.key();
            var selected = new CheckBox();
            selected.setId("api-cookie-selected-"+index);
            selected.setAccessibleText("允许发送 "+key.name());
            selected.setSelected(info.selected());
            selected.setDisable(!jar.enabled());
            selected.setOnAction(e -> page.attempt(() -> {
                jar.select(key,selected.isSelected());
                refresh();
                changed.run();
            }));
            String status = !jar.enabled() ? "暂停" : !info.selected() ? "停用" : info.matches() ? "将发送" : "路径不匹配";
            var caption = label(key.name()+"    "+key.path()+"    ·    "+status);
            caption.getStyleClass().add("api-cookie-name");
            var expiry = info.until() == null ? "本页会话" : "有效至 "+LOCAL.format(info.until());
            var meta = hint(info.flags()+"    ·    "+expiry);
            var content = new VBox(2,caption,meta);
            content.setMinWidth(0);
            var change = button("api-cookie-edit-"+index,"替换",() -> edit(key));
            change.setDisable(!jar.enabled());
            var remove = button("api-cookie-remove-"+index,"删除",() -> {
                jar.remove(key);
                refresh();
                changed.run();
            });
            var line = row(selected,fill(content),change,remove);
            line.getStyleClass().add("api-cookie-row");
            list.getChildren().add(line);
            index++;
        }
    }
}
