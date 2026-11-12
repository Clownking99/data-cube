package com.datacube.fx;

import com.datacube.config.AppSettings;
import com.datacube.config.ProxySettings;
import com.datacube.config.ShortcutSettings;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.stage.Window;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 设置对话框“网络代理”段的 FX 行为：模式联动、MANUAL 校验拦截、确定写回与取消不写回。
 * 使用临时路径的 {@link AppSettings}/{@link ShortcutSettings}，绝不触碰真实用户配置。
 */
class SettingsDialogProxyTest {

    @TempDir Path tempDir;

    @Test void directSeedDisablesManualFields() throws Exception {
        var settings = new AppSettings(tempDir.resolve("settings.properties"));
        var shortcuts = new ShortcutSettings(tempDir.resolve("shortcuts.properties"));
        CountDownLatch exited = launch(settings, shortcuts);
        try {
            FxUiTestSupport.call(() -> {
                DialogPane pane = settingsPane();
                assertTrue(((RadioButton) pane.lookup("#proxy-mode-direct")).isSelected());
                assertTrue(pane.lookup("#proxy-host").isDisabled());
                assertTrue(pane.lookup("#proxy-port").isDisabled());
                cancel(pane);
                return null;
            });
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertEquals(ProxySettings.Mode.DIRECT, settings.getProxySettings().mode());
        } finally { closeIfOpen(); }
    }

    @Test void manualSeedPopulatesAndEnablesFields() throws Exception {
        var settings = new AppSettings(tempDir.resolve("settings.properties"));
        settings.setProxySettings(ProxySettings.manual("proxy.internal", 3128, List.of("*.corp")));
        var shortcuts = new ShortcutSettings(tempDir.resolve("shortcuts.properties"));
        CountDownLatch exited = launch(settings, shortcuts);
        try {
            FxUiTestSupport.call(() -> {
                DialogPane pane = settingsPane();
                assertTrue(((RadioButton) pane.lookup("#proxy-mode-manual")).isSelected());
                assertFalse(pane.lookup("#proxy-host").isDisabled());
                assertFalse(pane.lookup("#proxy-port").isDisabled());
                assertEquals("proxy.internal", ((TextField) pane.lookup("#proxy-host")).getText());
                assertEquals(3128, port(pane).getValue());
                assertEquals("*.corp", ((TextArea) pane.lookup("#proxy-bypass")).getText());
                cancel(pane);
                return null;
            });
            assertTrue(exited.await(5, TimeUnit.SECONDS));
        } finally { closeIfOpen(); }
    }

    @Test void modeToggleSyncsManualFieldEnablement() throws Exception {
        var settings = new AppSettings(tempDir.resolve("settings.properties"));
        var shortcuts = new ShortcutSettings(tempDir.resolve("shortcuts.properties"));
        CountDownLatch exited = launch(settings, shortcuts);
        try {
            FxUiTestSupport.call(() -> {
                DialogPane pane = settingsPane();
                var host = pane.lookup("#proxy-host");
                var portNode = pane.lookup("#proxy-port");
                ((RadioButton) pane.lookup("#proxy-mode-manual")).setSelected(true);
                assertFalse(host.isDisabled()); assertFalse(portNode.isDisabled());
                ((RadioButton) pane.lookup("#proxy-mode-system")).setSelected(true);
                assertTrue(host.isDisabled()); assertTrue(portNode.isDisabled());
                ((RadioButton) pane.lookup("#proxy-mode-direct")).setSelected(true);
                assertTrue(host.isDisabled()); assertTrue(portNode.isDisabled());
                cancel(pane);
                return null;
            });
            assertTrue(exited.await(5, TimeUnit.SECONDS));
        } finally { closeIfOpen(); }
    }

    @Test void okPersistsValidManualProxyAndBypass() throws Exception {
        Path file = tempDir.resolve("settings.properties");
        var settings = new AppSettings(file);
        var shortcuts = new ShortcutSettings(tempDir.resolve("shortcuts.properties"));
        CountDownLatch exited = launch(settings, shortcuts);
        try {
            FxUiTestSupport.call(() -> {
                DialogPane pane = settingsPane();
                ((RadioButton) pane.lookup("#proxy-mode-manual")).setSelected(true);
                ((TextField) pane.lookup("#proxy-host")).setText("127.0.0.1");
                port(pane).getValueFactory().setValue(8888);
                ((TextArea) pane.lookup("#proxy-bypass")).setText("*.example.com\n.local\n10.0.0.0/8");
                ok(pane);
                return null;
            });
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            ProxySettings saved = settings.getProxySettings();
            assertEquals(ProxySettings.Mode.MANUAL, saved.mode());
            assertEquals("127.0.0.1", saved.host());
            assertEquals(8888, saved.port());
            assertEquals(List.of("*.example.com", ".local", "10.0.0.0/8"), saved.bypass());
            assertEquals(saved, new AppSettings(file).getProxySettings(), "must round-trip through disk");
        } finally { closeIfOpen(); }
    }

    @Test void okRejectsInvalidManualAndKeepsDialogOpen() throws Exception {
        var settings = new AppSettings(tempDir.resolve("settings.properties"));
        var shortcuts = new ShortcutSettings(tempDir.resolve("shortcuts.properties"));
        CountDownLatch exited = launch(settings, shortcuts);
        try {
            FxUiTestSupport.call(() -> {
                DialogPane pane = settingsPane();
                ((RadioButton) pane.lookup("#proxy-mode-manual")).setSelected(true);
                ((TextField) pane.lookup("#proxy-host")).setText("");
                AtomicBoolean dismissed = new AtomicBoolean();
                // 校验告警使用嵌套 FX 事件循环：仅关闭该校验 Alert。
                Platform.runLater(() -> {
                    for (Window w : List.copyOf(Window.getWindows())) {
                        if (w.isShowing() && w.getScene().getRoot() instanceof DialogPane warn
                                && warn != pane && warn.getButtonTypes().equals(List.of(ButtonType.OK))) {
                            dismissed.set(true);
                            ((Button) warn.lookupButton(ButtonType.OK)).fire();
                        }
                    }
                });
                ok(pane);
                assertTrue(dismissed.get(), "invalid MANUAL must surface a warning");
                assertNotNull(settingsPane(), "invalid form must keep the dialog open");
                assertEquals(ProxySettings.Mode.DIRECT, settings.getProxySettings().mode(),
                        "rejected OK must not write back");
                cancel(pane);
                return null;
            });
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertEquals(ProxySettings.Mode.DIRECT, settings.getProxySettings().mode());
        } finally { closeIfOpen(); }
    }

    @Test void cancelDoesNotPersistChanges() throws Exception {
        var settings = new AppSettings(tempDir.resolve("settings.properties"));
        var shortcuts = new ShortcutSettings(tempDir.resolve("shortcuts.properties"));
        CountDownLatch exited = launch(settings, shortcuts);
        try {
            FxUiTestSupport.call(() -> {
                DialogPane pane = settingsPane();
                ((RadioButton) pane.lookup("#proxy-mode-manual")).setSelected(true);
                ((TextField) pane.lookup("#proxy-host")).setText("127.0.0.1");
                port(pane).getValueFactory().setValue(8888);
                cancel(pane);
                return null;
            });
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            assertEquals(ProxySettings.direct(), settings.getProxySettings(), "cancel must not write back");
        } finally { closeIfOpen(); }
    }

    @Test void systemModePreservesBypassAndClearsHostPort() throws Exception {
        var settings = new AppSettings(tempDir.resolve("settings.properties"));
        settings.setProxySettings(ProxySettings.manual("127.0.0.1", 7890, List.of("*.corp", "10.0.0.0/8")));
        var shortcuts = new ShortcutSettings(tempDir.resolve("shortcuts.properties"));
        CountDownLatch exited = launch(settings, shortcuts);
        try {
            FxUiTestSupport.call(() -> {
                DialogPane pane = settingsPane();
                ((RadioButton) pane.lookup("#proxy-mode-system")).setSelected(true);
                ok(pane);
                return null;
            });
            assertTrue(exited.await(5, TimeUnit.SECONDS));
            ProxySettings saved = settings.getProxySettings();
            assertEquals(ProxySettings.Mode.SYSTEM, saved.mode());
            assertEquals("", saved.host());
            assertEquals(0, saved.port());
            assertEquals(List.of("*.corp", "10.0.0.0/8"), saved.bypass(), "bypass survives mode switch");
        } finally { closeIfOpen(); }
    }

    // ---------- helpers ----------

    private static CountDownLatch launch(AppSettings settings, ShortcutSettings shortcuts) throws Exception {
        CountDownLatch exited = new CountDownLatch(1);
        // 先经 call 初始化 FX 工具包，再排队模态 show（其 showAndWait 进入嵌套事件循环）。
        FxUiTestSupport.call(() -> {
            Platform.runLater(() -> {
                try { SettingsDialog.show(settings, shortcuts, null, null); }
                finally { exited.countDown(); }
            });
            return null;
        });
        return exited;
    }

    /** 在显示中的窗口里定位设置对话框面板（以代理单选钮 id 为标识）。 */
    private static DialogPane settingsPane() {
        for (Window w : Window.getWindows()) {
            if (w.isShowing() && w.getScene() != null && w.getScene().getRoot() instanceof DialogPane dp) {
                dp.applyCss();
                dp.layout();
                if (dp.lookup("#proxy-mode-direct") != null) return dp;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Spinner<Integer> port(DialogPane pane) {
        return (Spinner<Integer>) pane.lookup("#proxy-port");
    }

    private static void ok(DialogPane pane) { ((Button) pane.lookupButton(ButtonType.OK)).fire(); }

    private static void cancel(DialogPane pane) { ((Button) pane.lookupButton(ButtonType.CANCEL)).fire(); }

    private static void closeIfOpen() throws Exception {
        FxUiTestSupport.call(() -> {
            DialogPane pane = settingsPane();
            if (pane != null) cancel(pane);
            return null;
        });
    }
}