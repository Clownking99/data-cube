package com.datacube.fx;

import com.datacube.config.AppSettings;
import com.datacube.config.AppSettings.CommentMode;
import com.datacube.config.JvmOptions;
import com.datacube.config.ProxySettings;
import com.datacube.config.ShortcutSettings;

import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.List;

/**
 * 全局设置对话框（模态）。当前仅含“SQL 结果字段注释显示”一项。
 *
 * <p>点击“确定”将选择写回 {@link AppSettings}（触发持久化与属性通知，
 * 已打开的结果表会即时重渲染表头）；“取消”不改动。
 */
public final class SettingsDialog {

    private SettingsDialog() {}

    /** 打开模态设置对话框。 */
    public static void show(AppSettings settings, ShortcutSettings shortcuts, Window owner, ThemeManager themeManager) {
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("设置");
        dialog.setHeaderText(null);
        if (owner != null) dialog.initOwner(owner);

        ToggleGroup group = new ToggleGroup();
        RadioButton off = new RadioButton("不显示");
        off.setUserData(CommentMode.OFF);
        off.setToggleGroup(group);
        RadioButton hover = new RadioButton("悬停显示（鼠标移到表头显示注释）");
        hover.setUserData(CommentMode.HOVER);
        hover.setToggleGroup(group);
        RadioButton inline = new RadioButton("固定显示（表头两行：字段名 + 注释）");
        inline.setUserData(CommentMode.INLINE);
        inline.setToggleGroup(group);

        switch (settings.getCommentMode()) {
            case OFF -> off.setSelected(true);
            case INLINE -> inline.setSelected(true);
            default -> hover.setSelected(true);
        }

        VBox options = new VBox(8, off, hover, inline);
        options.setPadding(new Insets(10));
        TitledPane group1 = new TitledPane("SQL 结果字段注释", options);
        group1.setCollapsible(false);

        Label hint = new Label("仅对映射到真实表列的字段有效；表达式、别名、聚合列无注释。");
        hint.setStyle("-fx-text-fill: #888; -fx-font-size: 12px;");
        hint.setWrapText(true);

        // ---------- 性能与资源 ----------
        Spinner<Integer> rowsSpinner = new Spinner<>(0, 1_000_000, settings.getMaxResultRows(), 500);
        rowsSpinner.setEditable(true);
        rowsSpinner.setPrefWidth(140);
        HBox rowsRow = new HBox(8, new Label("最大结果行数："), rowsSpinner, new Label("（0 = 不限制）"));
        rowsRow.setAlignment(Pos.CENTER_LEFT);

        Spinner<Integer> heapSpinner = new Spinner<>(128, 8192, settings.getMaxHeapMb(), 128);
        heapSpinner.setEditable(true);
        heapSpinner.setPrefWidth(140);
        HBox heapRow = new HBox(8, new Label("最大内存(MB)："), heapSpinner, new Label("（重启后生效）"));
        heapRow.setAlignment(Pos.CENTER_LEFT);

        Label memHint = new Label("最大内存写入启动器配置，需重启程序才能生效；开发环境（非安装/免安装包）不支持修改。");
        memHint.setStyle("-fx-text-fill: #888; -fx-font-size: 12px;");
        memHint.setWrapText(true);

        VBox perfBox = new VBox(8, rowsRow, heapRow, memHint);
        perfBox.setPadding(new Insets(10));
        TitledPane group2 = new TitledPane("性能与资源", perfBox);
        group2.setCollapsible(false);

        // ---------- 外观主题 ----------
        ToggleGroup themeGroup = new ToggleGroup();
        RadioButton darkTheme = new RadioButton("暗色");
        darkTheme.setUserData(AppSettings.Theme.DARK);
        darkTheme.setToggleGroup(themeGroup);
        RadioButton lightTheme = new RadioButton("亮色");
        lightTheme.setUserData(AppSettings.Theme.LIGHT);
        lightTheme.setToggleGroup(themeGroup);
        if (settings.getTheme() == AppSettings.Theme.LIGHT) {
            lightTheme.setSelected(true);
        } else {
            darkTheme.setSelected(true);
        }
        HBox themeRow = new HBox(16, darkTheme, lightTheme);
        themeRow.setAlignment(Pos.CENTER_LEFT);
        themeRow.setPadding(new Insets(10));
        TitledPane themePane = new TitledPane("外观主题", themeRow);
        themePane.setCollapsible(false);

        // ---------- 键盘快捷键 ----------
        ShortcutSettingsPane scPane = new ShortcutSettingsPane(shortcuts);
        TitledPane shortcutPane = new TitledPane("键盘快捷键", scPane.getNode());
        shortcutPane.setCollapsible(false);

        // ---------- 网络代理 ----------
        ToggleGroup proxyGroup = new ToggleGroup();
        RadioButton pDirect = new RadioButton("直连（不使用代理）");
        pDirect.setUserData(ProxySettings.Mode.DIRECT);
        pDirect.setToggleGroup(proxyGroup);
        pDirect.setId("proxy-mode-direct");
        RadioButton pSystem = new RadioButton("使用系统代理");
        pSystem.setUserData(ProxySettings.Mode.SYSTEM);
        pSystem.setToggleGroup(proxyGroup);
        pSystem.setId("proxy-mode-system");
        RadioButton pManual = new RadioButton("手动 HTTP(S) 代理");
        pManual.setUserData(ProxySettings.Mode.MANUAL);
        pManual.setToggleGroup(proxyGroup);
        pManual.setId("proxy-mode-manual");
        ProxySettings currentProxy = settings.getProxySettings();
        switch (currentProxy.mode()) {
            case SYSTEM -> pSystem.setSelected(true);
            case MANUAL -> pManual.setSelected(true);
            default -> pDirect.setSelected(true);
        }
        TextField proxyHost = new TextField(currentProxy.host());
        proxyHost.setPromptText("代理主机，如 127.0.0.1");
        proxyHost.setPrefWidth(220);
        proxyHost.setId("proxy-host");
        Spinner<Integer> proxyPort = new Spinner<>(1, 65535,
                currentProxy.port() < 1 ? 7890 : currentProxy.port(), 1);
        proxyPort.setEditable(true);
        proxyPort.setPrefWidth(110);
        proxyPort.setId("proxy-port");
        HBox manualRow = new HBox(8, new Label("主机："), proxyHost, new Label("端口："), proxyPort);
        manualRow.setAlignment(Pos.CENTER_LEFT);
        TextArea bypassArea = new TextArea(String.join("\n", currentProxy.bypass()));
        bypassArea.setPromptText("每行一个：*.example.com、.example.com、IP、CIDR、<local>");
        bypassArea.setPrefRowCount(4);
        bypassArea.setId("proxy-bypass");
        Label proxyHint = new Label("仅作用于模型 API 与应用更新检查；数据库连接不走此代理。loopback 恒直连；不支持 SOCKS。");
        proxyHint.setStyle("-fx-text-fill: #888; -fx-font-size: 12px;");
        proxyHint.setWrapText(true);
        Runnable syncProxyEnable = () -> {
            boolean manual = proxyGroup.getSelectedToggle() != null
                    && proxyGroup.getSelectedToggle().getUserData() == ProxySettings.Mode.MANUAL;
            proxyHost.setDisable(!manual);
            proxyPort.setDisable(!manual);
        };
        proxyGroup.selectedToggleProperty().addListener((obs, o, n) -> syncProxyEnable.run());
        syncProxyEnable.run();
        var automaticUpdate = new javafx.scene.control.CheckBox("启动时访问 GitHub 检查更新（内网建议关闭）");
        automaticUpdate.setId("updates-on-startup");
        automaticUpdate.setSelected(settings.startupUpdateEnabled());
        automaticUpdate.setDisable(Boolean.getBoolean("datacube.intranet"));
        VBox proxyBox = new VBox(8, automaticUpdate, pDirect, pSystem, pManual, manualRow,
                new Label("跳过代理（域名/IP）："), bypassArea, proxyHint);
        proxyBox.setPadding(new Insets(10));
        TitledPane proxyPane = new TitledPane("网络代理", proxyBox);
        proxyPane.setCollapsible(false);

        VBox content = new VBox(10, themePane, group1, hint, group2, proxyPane, shortcutPane);
        content.setPadding(new Insets(12));
        content.setPrefWidth(460);
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportHeight(560);
        dialog.getDialogPane().setContent(scroll);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        if (themeManager != null) themeManager.applyTo(dialog.getDialogPane());

        // 保存前拦截：存在快捷键冲突则阻止关闭并提示
        final Button okBtn = (Button) dialog.getDialogPane().lookupButton(ButtonType.OK);
        okBtn.addEventFilter(ActionEvent.ACTION, ev -> {
            if (scPane.hasConflict()) {
                ev.consume();
                Alert warn = new Alert(Alert.AlertType.WARNING,
                        "存在快捷键冲突，请先解决后再保存。", ButtonType.OK);
                warn.setHeaderText(null);
                if (owner != null) warn.initOwner(owner);
                warn.showAndWait();
                return;
            }
            if (proxyGroup.getSelectedToggle() != null
                    && proxyGroup.getSelectedToggle().getUserData() == ProxySettings.Mode.MANUAL) {
                try {
                    Integer port = proxyPort.getValue();
                    ProxySettings.manual(proxyHost.getText(), port == null ? 0 : port,
                            parseBypassLines(bypassArea.getText()));
                } catch (IllegalArgumentException invalid) {
                    ev.consume();
                    Alert warn = new Alert(Alert.AlertType.WARNING,
                            "代理设置无效：" + invalid.getMessage(), ButtonType.OK);
                    warn.setHeaderText(null);
                    if (owner != null) warn.initOwner(owner);
                    warn.showAndWait();
                }
            }
        });

        dialog.showAndWait().ifPresent(bt -> {
            if (bt == ButtonType.OK) {
                scPane.apply();
                settings.setStartupUpdateEnabled(automaticUpdate.isSelected());
                if (themeGroup.getSelectedToggle() != null) {
                    settings.setTheme((AppSettings.Theme) themeGroup.getSelectedToggle().getUserData());
                }
                if (group.getSelectedToggle() != null) {
                    settings.setCommentMode((CommentMode) group.getSelectedToggle().getUserData());
                }
                ProxySettings.Mode proxyMode = proxyGroup.getSelectedToggle() == null
                        ? ProxySettings.Mode.DIRECT
                        : (ProxySettings.Mode) proxyGroup.getSelectedToggle().getUserData();
                List<String> bypassLines = parseBypassLines(bypassArea.getText());
                ProxySettings desiredProxy = switch (proxyMode) {
                    case MANUAL -> ProxySettings.manual(proxyHost.getText(),
                            proxyPort.getValue() == null ? 0 : proxyPort.getValue(), bypassLines);
                    case SYSTEM -> new ProxySettings(ProxySettings.Mode.SYSTEM, "", 0, bypassLines);
                    default -> new ProxySettings(ProxySettings.Mode.DIRECT, "", 0, bypassLines);
                };
                settings.setProxySettings(desiredProxy);
                Integer rows = rowsSpinner.getValue();
                if (rows != null) settings.setMaxResultRows(rows);
                Integer heap = heapSpinner.getValue();
                boolean heapChanged = heap != null && heap != settings.getMaxHeapMb();
                if (heap != null) settings.setMaxHeapMb(heap);
                // 将最大堆写入启动器配置（下次启动生效），仅在变更时提示
                if (heapChanged) {
                    boolean applied = JvmOptions.applyMaxHeap(settings.getMaxHeapMb());
                    Alert info = new Alert(Alert.AlertType.INFORMATION,
                            applied
                                    ? "最大内存已写入启动器配置，重启程序后生效。"
                                    : "当前为开发/非打包运行，无法写入启动器配置；已保存设置值。",
                            ButtonType.OK);
                    info.setHeaderText(null);
                    if (owner != null) info.initOwner(owner);
                    info.showAndWait();
                }
            }
        });
    }

    /** 跳过列表按换行/逗号分隔，逐项 trim，过滤空白与超长，限制总数（与 AppSettings 容错一致）。 */
    private static List<String> parseBypassLines(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<String> out = new ArrayList<>();
        for (String line : text.replace(',', '\n').split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.length() > ProxySettings.MAX_BYPASS_LENGTH) continue;
            out.add(t);
            if (out.size() >= ProxySettings.MAX_BYPASS_ENTRIES) break;
        }
        return out;
    }
}
