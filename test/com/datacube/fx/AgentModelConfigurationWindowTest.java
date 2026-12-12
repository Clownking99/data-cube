package com.datacube.fx;

import com.datacube.agent.config.*;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static com.datacube.agent.config.AgentSettings.*;
import static org.junit.jupiter.api.Assertions.*;

/** Actual FX controls, synthetic files/protector only; never constructs default AppShell. */
class AgentModelConfigurationWindowTest {
    @FunctionalInterface interface FxAction { void run() throws Exception; }
    private static final String KEY="SYNTHETIC-UI-ONLY-5198";
    @TempDir Path directory;

    @Test void createsGeminiFromEmptyConfigurationReopensAndReplacesSessionKeyWithoutSending() throws Exception {
        var protector=new Protector();
        String replacement="SYNTHETIC-GEMINI-SESSION-REPLACEMENT";
        try(var model=new AgentConversationPaneTest.Model((body,n)->new AgentConversationPaneTest.Reply("{}",false));
            var h=new Harness(protector,false)) {
            h.open();assertFalse(Files.exists(h.file));
            h.fx(()->{
                var protocols=h.node("agent-protocol",ComboBox.class);
                assertTrue(protocols.getItems().contains(Protocol.GEMINI_TEXT));
                assertEquals(List.of(Authentication.NONE,Authentication.BEARER),h.node("agent-auth",ComboBox.class).getItems());
                h.select("agent-protocol",Protocol.GEMINI_TEXT);
                var auth=h.node("agent-auth",ComboBox.class);
                assertEquals(Authentication.GEMINI_API_KEY,auth.getValue());
                assertEquals(List.of(Authentication.GEMINI_API_KEY),auth.getItems());assertTrue(auth.isDisabled());
                assertEquals(List.of(KeyMode.SESSION),h.node("agent-key-mode",ComboBox.class).getItems());
                assertEquals(List.of(AgentModelConfigurationWindow.Intent.REPLACE),h.node("agent-key-intent",ComboBox.class).getItems());
                assertEquals("http://127.0.0.1/",h.node("agent-base-url",TextField.class).getText());
                assertFalse(h.node("agent-base-url",TextField.class).isDisabled());
                assertFalse(h.node("agent-max-output-tokens",TextField.class).isVisible());
                var notice=h.node("agent-gemini-notice",Label.class);
                assertTrue(notice.isVisible());assertTrue(notice.getText().contains("桌面暂未开放发送"));
                assertTrue(h.node("agent-key-action",Label.class).getText().contains("http://127.0.0.1[:端口]/"));
                for(var tool:SyntheticTool.values())assertTrue(h.node("agent-profile-tool-"+tool.name(),CheckBox.class).isDisabled());
                assertTrue(h.node("agent-profile-send-metadata",CheckBox.class).isDisabled());
                assertTrue(h.node("agent-profile-send-preview",CheckBox.class).isDisabled());
                geminiFields(h,model.uri().resolve("/").toString(),"fixture.gemini_2-flash");
                h.node("agent-key",PasswordField.class).setText(KEY);
            });
            h.save();
            var saved=h.service.get().snapshot().settings();
            assertEquals(Protocol.GEMINI_TEXT,saved.model().protocol());assertEquals(Authentication.GEMINI_API_KEY,saved.model().authentication());
            assertEquals(KeyMode.SESSION,saved.keyMode());assertNull(saved.model().maxOutputTokens());
            assertEquals(12288,saved.profile().budget().maxEstimatedTokens());assertGeminiProfile(saved.profile());
            assertStoredKey(h,KEY);
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(replacement);
                h.node("agent-close",Button.class).fire();
            });
            h.window.disposal().get(5,TimeUnit.SECONDS);
            assertTrue(h.window.isDisposed());
            h.fx(()->assertEquals("",h.node("agent-key",PasswordField.class).getText()));
            assertStoredKey(h,KEY);
            h.open();
            h.fx(()->{
                assertEquals(saved.model().modelName(),h.node("agent-model-name",TextField.class).getText());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertEquals(AgentModelConfigurationWindow.Intent.KEEP,h.node("agent-key-intent",ComboBox.class).getValue());
                h.node("agent-display-name",TextField.class).setText("Edited Gemini");
            });
            h.save();assertStoredKey(h,KEY);
            reload(h);
            assertEquals(AgentConfigurationService.KeyStatus.INPUT_REQUIRED,h.service.get().view().keyStatus());
            h.fx(()->{
                assertEquals(AgentModelConfigurationWindow.Intent.REPLACE,h.node("agent-key-intent",ComboBox.class).getValue());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                h.node("agent-key",PasswordField.class).setText(replacement);
            });
            h.save();assertStoredKey(h,replacement);
            assertEquals("Edited Gemini",h.service.get().snapshot().settings().model().displayName());
            assertTrue(model.requests.isEmpty());assertEquals(0,protector.calls.get());
        }
    }

    @Test void geminiRejectsInvalidBindingsAndRequiresReplacementForChangedAddressAndModel() throws Exception {
        var protector=new Protector();
        String replacement="SYNTHETIC-GEMINI-PERSISTENT-REPLACEMENT";
        try(var oldModel=new AgentConversationPaneTest.Model((body,n)->new AgentConversationPaneTest.Reply("{}",false));
            var newModel=new AgentConversationPaneTest.Model((body,n)->new AgentConversationPaneTest.Reply("{}",false));
            var h=new Harness(protector,true)) {
            var original=geminiSettings(oldModel.uri().resolve("/"));
            seedConfiguration(h,original);
            h.open();
            byte[] before=Files.readAllBytes(h.file);long revision=h.service.get().view().revision();
            for(String invalid:List.of("http://localhost/","http://127.0.0.1:0/","http://127.0.0.1/%2F",
                    newModel.uri().toString(),"https://127.0.0.1/")) {
                h.fx(()->h.node("agent-base-url",TextField.class).setText(invalid));h.save();
                h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("Gemini 地址")));
                assertEquals(revision,h.service.get().view().revision());assertArrayEquals(before,Files.readAllBytes(h.file));
            }
            h.fx(()->h.node("agent-base-url",TextField.class).setText(original.model().baseUri().toString()));
            for(String invalid:List.of("","../fixture","fixture%2Fother","fixture:generateContent","雪")) {
                h.fx(()->h.node("agent-model-name",TextField.class).setText(invalid));h.save();
                h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("Gemini 模型名")));
                assertEquals(revision,h.service.get().view().revision());assertArrayEquals(before,Files.readAllBytes(h.file));
            }
            h.fx(()->{
                h.node("agent-model-name",TextField.class).setText(original.model().modelName());
                h.node("agent-base-url",TextField.class).setText(original.model().baseUri().toString().replace("http:","HTTP:"));
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.KEEP);
                h.node("agent-timeout",TextField.class).setText("4000");
            });
            h.save();assertStoredKey(h,KEY);
            assertEquals(4000,h.service.get().snapshot().settings().model().timeoutMs());
            assertEquals(original.model().baseUri(),h.service.get().snapshot().settings().model().baseUri());
            before=Files.readAllBytes(h.file);revision=h.service.get().view().revision();
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(KEY);
                h.node("agent-base-url",TextField.class).setText(newModel.uri().resolve("/").toString());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                h.node("agent-key",PasswordField.class).setText(KEY);
                h.node("agent-model-name",TextField.class).setText("fixture.other-model");
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertEquals(List.of(AgentModelConfigurationWindow.Intent.REPLACE),h.node("agent-key-intent",ComboBox.class).getItems());
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.KEEP);
            });
            h.save();
            h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("对应的新密钥")));
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(before,Files.readAllBytes(h.file));assertStoredKey(h,KEY);
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(replacement);
            });
            protector.failProtect=true;
            h.save();
            h.fx(()->{
                String error=h.node("agent-error",Label.class).getText();
                assertTrue(error.contains("密钥保护失败"));assertFalse(error.contains(KEY));assertFalse(error.contains(replacement));
            });
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(before,Files.readAllBytes(h.file));assertStoredKey(h,KEY);
            protector.failProtect=false;
            h.save();reload(h);
            assertEquals(AgentConfigurationService.KeyStatus.READY,h.service.get().view().keyStatus());assertStoredKey(h,replacement);
            assertEquals(KeyMode.PERSISTENT,h.service.get().snapshot().settings().keyMode());
            assertEquals("fixture.other-model",h.service.get().snapshot().settings().model().modelName());
            assertEquals(newModel.uri().resolve("/"),h.service.get().snapshot().settings().model().baseUri());
            assertEquals(original.profile(),h.service.get().snapshot().settings().profile());
            h.fx(()->assertEquals("",h.node("agent-key",PasswordField.class).getText()));
            protector.failUnprotect=true;
            reload(h);
            h.fx(()->{
                assertTrue(h.node("agent-key-status",Label.class).getText().contains("持久密钥不可用"));
                assertEquals(List.of(AgentModelConfigurationWindow.Intent.REPLACE),h.node("agent-key-intent",ComboBox.class).getItems());
            });
            protector.failUnprotect=false;
            reload(h);assertStoredKey(h,replacement);
            assertTrue(oldModel.requests.isEmpty()&&newModel.requests.isEmpty());
        }
    }

    @Test void existingGeminiPersistentModeRequiresExplicitSessionChoiceWhenProtectionUnavailable() throws Exception {
        try(var h=new Harness(new Protector(),false)) {
            var desired=geminiSettings(URI.create("http://127.0.0.1:14444/"));
            seedConfiguration(h,desired);
            byte[] before=Files.readAllBytes(h.file);
            h.open();
            h.fx(()->{
                var mode=h.node("agent-key-mode",ComboBox.class);
                assertEquals(KeyMode.PERSISTENT,mode.getValue());
                assertEquals(List.of(KeyMode.SESSION),mode.getItems());
                h.node("agent-display-name",TextField.class).setText("Changed display name");
            });
            h.save();
            h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("明确选择仅本次应用会话")));
            assertArrayEquals(before,Files.readAllBytes(h.file));
            assertEquals(desired,h.service.get().snapshot().settings());
            h.fx(()->h.select("agent-key-mode",KeyMode.SESSION));
            h.save();assertStoredKey(h,KEY);
            assertEquals(KeyMode.SESSION,h.service.get().snapshot().settings().keyMode());
        }
    }

    @Test void geminiProtocolDraftsAndCredentialsStayIsolatedAndPreserveLegacy512Budget() throws Exception {
        var profile=new AgentProfile("legacy-512",Set.of(SyntheticTool.SEARCH_CATALOG),true,true,
                new Budget(20,8192,16384,16384,65536,8,4,10000,512));
        String replacement="SYNTHETIC-GEMINI-SWITCH";
        try(var model=new AgentConversationPaneTest.Model((body,n)->new AgentConversationPaneTest.Reply("{}",false));
            var h=new Harness(new Protector(),true)) {
            var original=new AgentSettings(new ModelConnection("fixture","Legacy 512",Protocol.RESPONSES,model.uri(),"legacy-original",
                    Authentication.BEARER,10000),profile,KeyMode.PERSISTENT);
            seedConfiguration(h,original);h.open();
            assertStoredKey(h,KEY);
            byte[] before=Files.readAllBytes(h.file);long revision=h.service.get().view().revision();
            h.fx(()->{
                h.node("agent-model-name",TextField.class).setText("legacy-draft");
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(KEY);
                h.select("agent-protocol",Protocol.GEMINI_TEXT);
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                geminiFields(h,model.uri().resolve("/").toString(),"gemini-draft");
                h.select("agent-key-mode",KeyMode.PERSISTENT);
                h.node("agent-key",PasswordField.class).setText(replacement);
                h.select("agent-protocol",Protocol.CLAUDE_MESSAGES_TEXT);
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertEquals(List.of(Authentication.NONE,Authentication.BEARER),h.node("agent-auth",ComboBox.class).getItems());
                h.node("agent-model-name",TextField.class).setText("claude:draft");
                h.node("agent-max-output-tokens",TextField.class).setText("73");
                h.node("agent-key",PasswordField.class).setText(KEY);
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                h.node("agent-model-name",TextField.class).setText("ollama:draft");
                h.select("agent-protocol",Protocol.CHAT_COMPLETIONS);
                assertEquals("legacy-draft",h.node("agent-model-name",TextField.class).getText());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertTrue(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isSelected());
                h.select("agent-protocol",Protocol.CLAUDE_MESSAGES_TEXT);
                assertEquals("claude:draft",h.node("agent-model-name",TextField.class).getText());
                assertEquals("73",h.node("agent-max-output-tokens",TextField.class).getText());
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                assertEquals("ollama:draft",h.node("agent-model-name",TextField.class).getText());
                h.select("agent-protocol",Protocol.GEMINI_TEXT);
                assertEquals("gemini-draft",h.node("agent-model-name",TextField.class).getText());
                assertEquals(model.uri().resolve("/").toString(),h.node("agent-base-url",TextField.class).getText());
                assertEquals(KeyMode.PERSISTENT,h.node("agent-key-mode",ComboBox.class).getValue());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertFalse(h.node("agent-max-output-tokens",TextField.class).isVisible());
                assertTrue(h.node("agent-profile-budget",Label.class).getText().contains("累计估算 512 tokens"));
                assertFalse(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isSelected());
                assertFalse(h.node("agent-profile-send-preview",CheckBox.class).isSelected());
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.KEEP);
            });
            h.save();
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(before,Files.readAllBytes(h.file));
            assertStoredKey(h,KEY);
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(replacement);
            });
            h.save();assertStoredKey(h,replacement);
            var gemini=h.service.get().snapshot().settings();
            assertEquals(profile.id(),gemini.profile().id());assertEquals(profile.budget(),gemini.profile().budget());
            assertGeminiProfile(gemini.profile());
            before=Files.readAllBytes(h.file);revision=h.service.get().view().revision();
            h.fx(()->{
                h.select("agent-protocol",Protocol.CLAUDE_MESSAGES_TEXT);
                assertTrue(h.node("agent-key-status",Label.class).getText().contains("新 Bearer"));
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                assertTrue(h.node("agent-key-status",Label.class).getText().contains("将清除已有 Gemini"));
                h.select("agent-protocol",Protocol.RESPONSES);
                h.select("agent-auth",Authentication.NONE);
                assertTrue(h.node("agent-key-status",Label.class).getText().contains("将清除已有 Gemini"));
                h.select("agent-auth",Authentication.BEARER);
                assertTrue(h.node("agent-key-status",Label.class).getText().contains("新 Bearer"));
                h.node("agent-base-url",TextField.class).setText(model.uri().toString());
                h.node("agent-model-name",TextField.class).setText("legacy-new");
                assertFalse(h.node("agent-key-intent",ComboBox.class).getItems().contains(AgentModelConfigurationWindow.Intent.KEEP));
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.KEEP);
            });
            h.save();
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(before,Files.readAllBytes(h.file));
            assertStoredKey(h,replacement);
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(KEY);
            });
            h.save();assertStoredKey(h,KEY);
            assertEquals(Protocol.RESPONSES,h.service.get().snapshot().settings().model().protocol());
            assertEquals(profile.budget(),h.service.get().snapshot().settings().profile().budget());
            assertTrue(model.requests.isEmpty());
        }
    }

    private static void geminiFields(Harness h,String base,String model) {
        h.node("agent-display-name",TextField.class).setText("Synthetic Gemini");
        h.node("agent-base-url",TextField.class).setText(base);
        h.node("agent-model-name",TextField.class).setText(model);
    }

    private static AgentSettings geminiSettings(URI base) {
        return new AgentSettings(new ModelConnection("gemini","Synthetic Gemini",Protocol.GEMINI_TEXT,base,
                "fixture.gemini",Authentication.GEMINI_API_KEY,3000),
                new AgentProfile("fixture",Set.of(),false,false,new Budget(10,512,4096,8192,16384,4,2,10000,2048)),KeyMode.PERSISTENT);
    }

    private static void assertGeminiProfile(AgentProfile profile) {
        assertTrue(profile.tools().isEmpty());
        assertFalse(profile.sendMetadata());
        assertFalse(profile.sendPreview());
    }

    private static void reload(Harness h) throws Exception {
        h.fx(()->{h.window.confirmReloadWith(()->true);h.node("agent-reload",Button.class).fire();});
        h.settle();
    }

    static class Protector implements SecretProtector {
        volatile boolean failProtect,failUnprotect;
        volatile CountDownLatch entered,release;
        final AtomicInteger calls=new AtomicInteger();
        public String scheme() { return "synthetic-ui-only"; }
        public byte[] protect(byte[] input) throws Exception {
            calls.incrementAndGet();
            if (entered!=null) { entered.countDown(); if (!release.await(5,TimeUnit.SECONDS)) throw new IllegalStateException("GATE_TIMEOUT"); }
            if (failProtect) throw new IllegalStateException(KEY);
            return xor(input);
        }
        public byte[] unprotect(byte[] input) { if (failUnprotect) throw new IllegalStateException(KEY); return xor(input); }
        private byte[] xor(byte[] input) { byte[] copy=input.clone(); for(int i=0;i<copy.length;i++) copy[i]^=0x41; return copy; }
    }
    final class Harness implements AutoCloseable {
        final Path file=directory.resolve("synthetic-model.properties");
        final Protector protector;
        final AtomicReference<AgentConfigurationService> service=new AtomicReference<>();
        final AtomicInteger loads=new AtomicInteger();
        final AgentModelConfigurations configs;
        AgentModelConfigurationWindow window;
        Harness(Protector protector,boolean persistent) {
            this.protector=protector;
            configs=new AgentModelConfigurations(() -> {
                assertFalse(Platform.isFxApplicationThread()); loads.incrementAndGet();
                var created=new AgentConfigurationService(file,protector); service.set(created); return created;
            },persistent);
        }
        void open() throws Exception {
            FxUiTestSupport.call(() -> { configs.open(null,AgentModelConfigurationWindowTest::theme); window=configs.window(); return null; });
            settle();
        }
        void settle() throws Exception {
            var operation=FxUiTestSupport.call(() -> window.operation()); operation.get(5,TimeUnit.SECONDS);
            eventually(() -> !node("agent-reload",Button.class).isDisabled() || configs.session().state()!=AgentModelSession.State.ACTIVE || window.isDisposed());
        }
        <T> T node(String id,Class<T> type) { return type.cast(window.stage().getScene().lookup("#"+id)); }
        void fx(FxAction action) throws Exception { FxUiTestSupport.call(() -> { action.run(); return null; }); }
        void fill() throws Exception { fx(() -> {
            node("agent-display-name",TextField.class).setText("Synthetic display");
            node("agent-base-url",TextField.class).setText("https://synthetic.invalid/v1");
            node("agent-model-name",TextField.class).setText("synthetic-model"); node("agent-key",PasswordField.class).setText(KEY);
        }); }
        void save() throws Exception { fx(() -> node("agent-save",Button.class).fire()); settle(); }
        void select(String id,Object value) { node(id,ComboBox.class).setValue(value); }
        void eventually(BooleanSupplier check) throws Exception {
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while (!FxUiTestSupport.call(check::getAsBoolean)) {
                if (System.nanoTime()>end) fail("FX_SETTLEMENT_TIMEOUT"); Thread.sleep(10);
            }
        }
        public void close() { if (protector.release!=null) protector.release.countDown(); configs.closeFromBackground(); }
    }
    private static void theme(Scene scene) {
        scene.getStylesheets().setAll(AgentModelConfigurationWindowTest.class.getResource("theme-base.css").toExternalForm(),
                AgentModelConfigurationWindowTest.class.getResource("theme-dark.css").toExternalForm());
    }
    private static AgentSettings settings(KeyMode mode) {
        return new AgentSettings(new ModelConnection("existing","Synthetic",Protocol.CHAT_COMPLETIONS,URI.create("https://synthetic.invalid/v1"),"synthetic-model",Authentication.BEARER,30000),
                new AgentProfile("existing-profile",Set.of(SyntheticTool.SEARCH_CATALOG),true,false,new Budget(13,999,1999,2999,3999,3,2,9999,777)),mode);
    }
    private void seed(Protector protector,KeyMode mode) {
        try (var service=new AgentConfigurationService(directory.resolve("synthetic-model.properties"),protector); var change=SecretChange.replace(KEY.toCharArray())) {
            service.save(service.view().revision(),settings(mode),change);
        }
    }

    @Test void createsClaudeWithExplicitSessionOutputCapAndReloadDoesNotSend() throws Exception {
        var protector=new Protector();
        try(var model=new AgentConversationPaneTest.Model((body,n)->new AgentConversationPaneTest.Reply("{}",false));
            var h=new Harness(protector,false)) {
            h.open();assertFalse(Files.exists(h.file));
            h.fx(()->{
                var selector=h.node("agent-protocol",ComboBox.class);
                assertTrue(selector.getItems().contains(Protocol.CLAUDE_MESSAGES_TEXT));
                assertFalse(h.node("agent-max-output-tokens",TextField.class).isVisible());
                h.select("agent-protocol",Protocol.CLAUDE_MESSAGES_TEXT);
                var cap=h.node("agent-max-output-tokens",TextField.class);
                assertTrue(cap.isVisible());assertEquals("",cap.getText());
                assertTrue(cap.getParent().getChildrenUnmodifiable().stream().anyMatch(node->node instanceof Label label&&label.getLabelFor()==cap));
                assertEquals("http://127.0.0.1/",h.node("agent-base-url",TextField.class).getText());
                assertEquals(Authentication.BEARER,h.node("agent-auth",ComboBox.class).getValue());
                assertTrue(h.node("agent-auth",ComboBox.class).isDisabled());
                assertTrue(h.node("agent-key-action",Label.class).getText().contains("每次只提交当前输入"));
                assertEquals(java.util.List.of(AgentModelConfigurationWindow.Intent.KEEP,AgentModelConfigurationWindow.Intent.REPLACE),
                        h.node("agent-key-intent",ComboBox.class).getItems());
                assertTrue(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isDisabled());
                assertTrue(h.node("agent-profile-send-metadata",CheckBox.class).isDisabled());
                assertTrue(h.node("agent-profile-send-preview",CheckBox.class).isDisabled());
                h.node("agent-display-name",TextField.class).setText("Synthetic Claude");
                h.node("agent-base-url",TextField.class).setText(model.uri().resolve("/").toString());
                h.node("agent-model-name",TextField.class).setText("synthetic:tag");
                cap.setText("97");
                h.node("agent-key",PasswordField.class).setText(KEY);
            });
            h.save();
            var saved=h.service.get().snapshot().settings();
            assertEquals(Protocol.CLAUDE_MESSAGES_TEXT,saved.model().protocol());assertEquals(97,saved.model().maxOutputTokens());
            assertEquals(Authentication.BEARER,saved.model().authentication());assertEquals(KeyMode.SESSION,saved.keyMode());
            assertEquals(12288,saved.profile().budget().maxEstimatedTokens());
            assertTrue(saved.profile().tools().isEmpty());assertFalse(saved.profile().sendMetadata());assertFalse(saved.profile().sendPreview());
            assertStoredKey(h,KEY);
            h.fx(()->{h.window.confirmReloadWith(()->true);h.node("agent-reload",Button.class).fire();});h.settle();
            h.fx(()->{
                assertEquals("97",h.node("agent-max-output-tokens",TextField.class).getText());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertEquals(AgentModelConfigurationWindow.Intent.REPLACE,h.node("agent-key-intent",ComboBox.class).getValue());
            });
            assertEquals(saved,h.service.get().snapshot().settings());
            assertEquals(AgentConfigurationService.KeyStatus.INPUT_REQUIRED,h.service.get().view().keyStatus());
            assertTrue(model.requests.isEmpty());assertEquals(0,protector.calls.get());
        }
    }

    @Test void claudeCapAndOriginErrorsDoNotWriteAndCanBeCorrectedWithTheRightKey() throws Exception {
        var protector=new Protector();
        var original=claudeSettings(KeyMode.PERSISTENT);
        try(var h=new Harness(protector,true)) {
            seedConfiguration(h,original);h.open();
            byte[] saved=Files.readAllBytes(h.file);long revision=h.service.get().view().revision();
            for(String invalid:java.util.List.of("","0","2147483648")) {
                h.fx(()->h.node("agent-max-output-tokens",TextField.class).setText(invalid));h.save();
                h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("输出 token 上限")));
                assertEquals(revision,h.service.get().view().revision());assertArrayEquals(saved,Files.readAllBytes(h.file));
            }
            h.fx(()->h.node("agent-max-output-tokens",TextField.class).setText("2147483647"));
            for(String invalid:java.util.List.of("https://synthetic.invalid/","http://127.0.0.1:14444/v1/messages","http://localhost:14444/")) {
                h.fx(()->h.node("agent-base-url",TextField.class).setText(invalid));h.save();
                h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("Claude 地址")));
                assertEquals(revision,h.service.get().view().revision());assertArrayEquals(saved,Files.readAllBytes(h.file));
            }
            h.fx(()->{
                h.node("agent-base-url",TextField.class).setText(original.model().baseUri().toString());
                assertEquals(AgentModelConfigurationWindow.Intent.KEEP,h.node("agent-key-intent",ComboBox.class).getValue());
            });h.save();
            var kept=h.service.get().snapshot().settings();
            assertEquals(Integer.MAX_VALUE,kept.model().maxOutputTokens());assertEquals(original.profile().budget(),kept.profile().budget());
            assertStoredKey(h,KEY);

            String replacement="SYNTHETIC-CLAUDE-REPLACEMENT";
            h.fx(()->{
                h.node("agent-max-output-tokens",TextField.class).setText("101");
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(replacement);
            });h.save();
            assertEquals(101,h.service.get().snapshot().settings().model().maxOutputTokens());assertStoredKey(h,replacement);

            saved=Files.readAllBytes(h.file);revision=h.service.get().view().revision();
            h.fx(()->h.node("agent-base-url",TextField.class).setText("http://127.0.0.1:14445/"));h.save();
            h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("替换为新输入")));
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(saved,Files.readAllBytes(h.file));
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(replacement);
                h.node("agent-base-url",TextField.class).setText("http://127.0.0.1:14446/");
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                h.node("agent-key",PasswordField.class).setText(KEY);
            });h.save();
            h.fx(()->{h.window.confirmReloadWith(()->true);h.node("agent-reload",Button.class).fire();});h.settle();
            h.fx(()->{
                assertEquals("101",h.node("agent-max-output-tokens",TextField.class).getText());
                assertEquals("http://127.0.0.1:14446/",h.node("agent-base-url",TextField.class).getText());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertEquals(KeyMode.PERSISTENT,h.node("agent-key-mode",ComboBox.class).getValue());
            });
            assertStoredKey(h,KEY);
        }
    }

    private static AgentSettings claudeSettings(KeyMode mode) {
        return new AgentSettings(new ModelConnection("claude","Claude offline",Protocol.CLAUDE_MESSAGES_TEXT,
                URI.create("http://127.0.0.1:14444/"),"synthetic:tag",Authentication.BEARER,30000,97),
                new AgentProfile("text",Set.of(),false,false,settings(mode).profile().budget()),mode);
    }

    private static void seedConfiguration(Harness h,AgentSettings desired) {
        try(var service=new AgentConfigurationService(h.file,h.protector);var replace=SecretChange.replace(KEY.toCharArray())) {
            service.save(service.view().revision(),desired,replace);
        }
    }

    private static void assertStoredKey(Harness h,String expected) {
        char[] copy=h.service.get().snapshot().copyKey();
        try{assertArrayEquals(expected.toCharArray(),copy);}finally{Arrays.fill(copy,'\0');}
    }

    @Test void claudeOllamaAndLegacyDraftSwitchesCannotTransferKeysOrWriteUntilSaved() throws Exception {
        var protector=new Protector();var original=claudeSettings(KeyMode.PERSISTENT);
        String address=original.model().baseUri().toString();
        try(var h=new Harness(protector,true)) {
            seedConfiguration(h,original);h.open();
            byte[] disk=Files.readAllBytes(h.file);long revision=h.service.get().view().revision();
            h.fx(()->{
                h.node("agent-max-output-tokens",TextField.class).setText("343");
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText("SYNTHETIC-UNSAVED-CLAUDE");
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                assertEquals("http://127.0.0.1:11434/",h.node("agent-base-url",TextField.class).getText());
                assertEquals(Authentication.NONE,h.node("agent-auth",ComboBox.class).getValue());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                h.node("agent-base-url",TextField.class).setText("http://127.0.0.1:11555/local/");
                h.select("agent-protocol",Protocol.RESPONSES);
                assertEquals("",h.node("agent-base-url",TextField.class).getText());
                assertEquals(AgentModelConfigurationWindow.Intent.REPLACE,h.node("agent-key-intent",ComboBox.class).getValue());
                h.node("agent-base-url",TextField.class).setText(address);
                h.node("agent-model-name",TextField.class).setText("legacy-draft");
                h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).setSelected(true);
                h.select("agent-protocol",Protocol.CHAT_COMPLETIONS);
                assertEquals("legacy-draft",h.node("agent-model-name",TextField.class).getText());
                assertTrue(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isSelected());
                h.select("agent-protocol",Protocol.CLAUDE_MESSAGES_TEXT);
                assertEquals(address,h.node("agent-base-url",TextField.class).getText());
                assertEquals("343",h.node("agent-max-output-tokens",TextField.class).getText());
                assertEquals(KeyMode.PERSISTENT,h.node("agent-key-mode",ComboBox.class).getValue());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertFalse(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isSelected());
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                assertEquals("http://127.0.0.1:11555/local/",h.node("agent-base-url",TextField.class).getText());
                h.select("agent-protocol",Protocol.RESPONSES);
                assertEquals(address,h.node("agent-base-url",TextField.class).getText());
                assertEquals("legacy-draft",h.node("agent-model-name",TextField.class).getText());
                assertTrue(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isSelected());
                h.node("agent-close",Button.class).fire();
            });
            h.window.disposal().get(5,TimeUnit.SECONDS);
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(disk,Files.readAllBytes(h.file));
            assertStoredKey(h,KEY);
            h.open();
            h.fx(()->{
                assertEquals("97",h.node("agent-max-output-tokens",TextField.class).getText());
                h.select("agent-protocol",Protocol.RESPONSES);
                h.node("agent-base-url",TextField.class).setText(address);
                h.node("agent-model-name",TextField.class).setText("legacy-model");
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.KEEP);
            });h.save();
            h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("替换或清除")));
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(disk,Files.readAllBytes(h.file));
            String legacyKey="SYNTHETIC-LEGACY-REPLACEMENT";
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(legacyKey);
            });h.save();
            assertEquals(Protocol.RESPONSES,h.service.get().snapshot().settings().model().protocol());
            assertNull(h.service.get().snapshot().settings().model().maxOutputTokens());
            assertStoredKey(h,legacyKey);

            disk=Files.readAllBytes(h.file);revision=h.service.get().view().revision();
            h.fx(()->{
                h.select("agent-protocol",Protocol.CLAUDE_MESSAGES_TEXT);
                assertEquals("",h.node("agent-max-output-tokens",TextField.class).getText());
                h.node("agent-base-url",TextField.class).setText(address);
                h.node("agent-model-name",TextField.class).setText("claude-model");
                h.node("agent-max-output-tokens",TextField.class).setText("222");
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.KEEP);
            });h.save();
            h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("对应的新密钥")));
            assertEquals(revision,h.service.get().view().revision());assertArrayEquals(disk,Files.readAllBytes(h.file));
            assertStoredKey(h,legacyKey);
            h.fx(()->{
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText(KEY);
            });h.save();
            assertEquals(Protocol.CLAUDE_MESSAGES_TEXT,h.service.get().snapshot().settings().model().protocol());
            assertEquals(222,h.service.get().snapshot().settings().model().maxOutputTokens());
            assertEquals(original.profile().budget(),h.service.get().snapshot().settings().profile().budget());
            assertStoredKey(h,KEY);
        }
    }

    @Test void ollamaMigrationKeepsDraftsSeparateAndClearsPersistentKeyOnlyOnSave() throws Exception {
        var protector=new Protector();seed(protector,KeyMode.PERSISTENT);
        var old=settings(KeyMode.PERSISTENT);
        try (var h=new Harness(protector,true)) {
            h.open();byte[] original=Files.readAllBytes(h.file);
            long revision=h.service.get().view().revision();
            h.fx(()->{
                assertTrue(h.node("agent-protocol",ComboBox.class).getItems().contains(Protocol.OLLAMA_TEXT));
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE);
                h.node("agent-key",PasswordField.class).setText("synthetic unsaved key");
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                assertEquals("http://127.0.0.1:11434/",h.node("agent-base-url",TextField.class).getText());
                assertEquals("",h.node("agent-model-name",TextField.class).getText());
                assertEquals(Authentication.NONE,h.node("agent-auth",ComboBox.class).getValue());
                assertEquals(KeyMode.NONE,h.node("agent-key-mode",ComboBox.class).getValue());
                assertEquals(AgentModelConfigurationWindow.Intent.CLEAR,h.node("agent-key-intent",ComboBox.class).getValue());
                assertTrue(h.node("agent-auth",ComboBox.class).isDisabled());
                assertTrue(h.node("agent-key-mode",ComboBox.class).isDisabled());
                assertTrue(h.node("agent-key-intent",ComboBox.class).isDisabled());
                assertTrue(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isDisabled());
                assertFalse(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isSelected());
                h.node("agent-base-url",TextField.class).setText("http://127.0.0.1:12345/custom/");
                h.node("agent-model-name",TextField.class).setText("local:tag");
                h.select("agent-protocol",Protocol.CHAT_COMPLETIONS);
                assertEquals(old.model().baseUri().toString(),h.node("agent-base-url",TextField.class).getText());
                assertEquals(old.model().modelName(),h.node("agent-model-name",TextField.class).getText());
                assertEquals(Authentication.BEARER,h.node("agent-auth",ComboBox.class).getValue());
                assertEquals(KeyMode.PERSISTENT,h.node("agent-key-mode",ComboBox.class).getValue());
                assertEquals(AgentModelConfigurationWindow.Intent.REPLACE,h.node("agent-key-intent",ComboBox.class).getValue());
                assertEquals("",h.node("agent-key",PasswordField.class).getText());
                assertTrue(h.node("agent-profile-tool-SEARCH_CATALOG",CheckBox.class).isSelected());
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                assertEquals("http://127.0.0.1:12345/custom/",h.node("agent-base-url",TextField.class).getText());
                assertEquals("local:tag",h.node("agent-model-name",TextField.class).getText());
            });
            assertEquals(revision,h.service.get().view().revision());
            assertArrayEquals(original,Files.readAllBytes(h.file));
            char[] copy=h.service.get().snapshot().copyKey();
            try{assertArrayEquals(KEY.toCharArray(),copy);}finally{Arrays.fill(copy,'\0');}
            h.save();
            var nativeSettings=h.service.get().snapshot().settings();
            assertEquals(Protocol.OLLAMA_TEXT,nativeSettings.model().protocol());
            assertEquals("http://127.0.0.1:12345/custom/",nativeSettings.model().baseUri().toString());
            assertEquals("local:tag",nativeSettings.model().modelName());
            assertEquals(Authentication.NONE,nativeSettings.model().authentication());
            assertEquals(KeyMode.NONE,nativeSettings.keyMode());
            assertEquals(old.profile().budget(),nativeSettings.profile().budget());
            assertTrue(nativeSettings.profile().tools().isEmpty());
            assertFalse(nativeSettings.profile().sendMetadata());assertFalse(nativeSettings.profile().sendPreview());
            assertEquals(AgentConfigurationService.KeyStatus.NOT_REQUIRED,h.service.get().view().keyStatus());
            assertTrue(Files.readAllLines(h.file).contains("secret.payload="));
            assertEquals(1,protector.calls.get());
        }
    }

    @Test void ollamaAddressValidationPreservesSavedConfigAndReloadRestoresCustomValues() throws Exception {
        var protector=new Protector();var budget=settings(KeyMode.SESSION).profile().budget();
        var nativeSettings=new AgentSettings(new ModelConnection("ollama","Ollama local",Protocol.OLLAMA_TEXT,
                URI.create("http://127.0.0.1:21000/"),"initial:tag",Authentication.NONE,30000),
                new AgentProfile("text",Set.of(),false,false,budget),KeyMode.NONE);
        try (var h=new Harness(protector,false)) {
            try (var service=new AgentConfigurationService(h.file,protector);var change=SecretChange.keep()) {
                service.save(service.view().revision(),nativeSettings,change);
            }
            h.open();var original=Files.readAllBytes(h.file);long revision=h.service.get().view().revision();
            for(String invalid:java.util.List.of("http://localhost:11434/","http://127.0.0.2:11434/","https://remote.invalid/")) {
                h.fx(()->h.node("agent-base-url",TextField.class).setText(invalid));h.save();
                h.fx(()->assertTrue(h.node("agent-error",Label.class).getText().contains("配置无效")));
                assertArrayEquals(original,Files.readAllBytes(h.file));
                assertEquals(revision,h.service.get().view().revision());
            }
            h.fx(()->{
                h.select("agent-protocol",Protocol.RESPONSES);
                assertEquals("",h.node("agent-base-url",TextField.class).getText());
                assertEquals(Authentication.BEARER,h.node("agent-auth",ComboBox.class).getValue());
                assertEquals(AgentModelConfigurationWindow.Intent.REPLACE,h.node("agent-key-intent",ComboBox.class).getValue());
                assertFalse(h.node("agent-key",PasswordField.class).isDisabled());
                h.select("agent-protocol",Protocol.OLLAMA_TEXT);
                h.node("agent-base-url",TextField.class).setText("http://127.0.0.1:21001/custom/");
                h.node("agent-model-name",TextField.class).setText("edited:tag");
            });h.save();
            var edited=h.service.get().snapshot().settings();
            assertEquals("edited:tag",edited.model().modelName());assertEquals(budget,edited.profile().budget());
            h.fx(()->{
                h.node("agent-model-name",TextField.class).setText("unsaved draft");
                h.window.confirmReloadWith(()->true);h.node("agent-reload",Button.class).fire();
            });h.settle();
            h.fx(()->{
                assertEquals(Protocol.OLLAMA_TEXT,h.node("agent-protocol",ComboBox.class).getValue());
                assertEquals("http://127.0.0.1:21001/custom/",h.node("agent-base-url",TextField.class).getText());
                assertEquals("edited:tag",h.node("agent-model-name",TextField.class).getText());
                assertFalse(h.node("agent-save",Button.class).isDisabled());
            });
            assertEquals(edited,h.service.get().snapshot().settings());
            assertEquals(0,protector.calls.get());
        }
    }

    @Test void unconfiguredSaveReopenRetainsSessionWithoutKeyRefillAndDefaultsRevokePermissions() throws Exception {
        try (var h=new Harness(new Protector(),false)) {
            assertEquals(0,h.loads.get()); assertFalse(Files.exists(h.file)); h.open();
            h.fx(() -> { assertEquals("",h.node("agent-base-url",TextField.class).getText()); assertEquals(KeyMode.SESSION,h.node("agent-key-mode",ComboBox.class).getValue());
                assertEquals(1,h.node("agent-key-mode",ComboBox.class).getItems().size()); });
            h.fill(); h.save(); var configured=h.service.get().view().settings().orElseThrow();
            assertTrue(configured.profile().tools().isEmpty()); assertFalse(configured.profile().sendMetadata()); assertFalse(configured.profile().sendPreview());
            assertEquals(new Budget(20,8192,16384,16384,65536,8,4,10000,12288),configured.profile().budget());
            h.fx(()->{for(var tool:SyntheticTool.values())assertFalse(h.node("agent-profile-tool-"+tool.name(),CheckBox.class).isSelected());assertFalse(h.node("agent-profile-send-metadata",CheckBox.class).isSelected());assertFalse(h.node("agent-profile-send-preview",CheckBox.class).isSelected());assertTrue(h.node("agent-profile-budget",Label.class).getText().contains("累计估算 12288 tokens"));});
            assertFalse(Files.readString(h.file).contains(KEY));
            h.fx(() -> h.node("agent-close",Button.class).fire()); h.window.disposal().get(5,TimeUnit.SECONDS); h.open();
            assertEquals(1,h.loads.get()); char[] copy=h.service.get().snapshot().copyKey(); try { assertTrue(Arrays.equals(KEY.toCharArray(),copy)); } finally { Arrays.fill(copy,'\0'); }
            h.fx(() -> { assertEquals("",h.node("agent-key",PasswordField.class).getText()); assertTrue(h.node("agent-key-status",Label.class).getText().contains("会话密钥可用"));
                assertEquals("真实连接未验证",h.node("agent-connection-status",Label.class).getText()); });
        }
    }

    @Test void endpointKeepFailurePreservesDraftAndReplacementWorksWithoutChangingProfile() throws Exception {
        var protector=new Protector(); seed(protector,KeyMode.PERSISTENT);
        try (var h=new Harness(protector,true)) {
            h.open(); byte[] original=Files.readAllBytes(h.file);
            h.fx(() -> h.node("agent-base-url",TextField.class).setText("https://another-synthetic.invalid/new")); h.save();
            assertArrayEquals(original,Files.readAllBytes(h.file));
            h.fx(() -> { assertTrue(h.node("agent-error",Label.class).getText().contains("替换或清除"));
                assertEquals("https://another-synthetic.invalid/new",h.node("agent-base-url",TextField.class).getText());
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE); h.node("agent-key",PasswordField.class).setText(KEY); });
            h.save(); assertEquals(settings(KeyMode.PERSISTENT).profile(),h.service.get().view().settings().orElseThrow().profile());
            assertEquals("another-synthetic.invalid",h.service.get().view().settings().orElseThrow().model().baseUri().getHost());
        }
    }

    @Test void unavailablePersistentKeyCanBeExplicitlyClearedThenSessionReplaced() throws Exception {
        var protector=new Protector(); seed(protector,KeyMode.PERSISTENT); protector.failUnprotect=true;
        try (var h=new Harness(protector,true)) {
            h.open(); h.fx(() -> { assertTrue(h.node("agent-key-status",Label.class).getText().contains("不可用"));
                h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.CLEAR); }); h.save();
            assertEquals(KeyMode.NONE,h.service.get().view().settings().orElseThrow().keyMode());
            h.fx(() -> { h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE); h.select("agent-key-mode",KeyMode.SESSION); h.node("agent-key",PasswordField.class).setText(KEY); }); h.save();
            assertTrue(h.service.get().view().keyAvailable()); assertEquals(KeyMode.SESSION,h.service.get().view().settings().orElseThrow().keyMode());
        }
    }

    @Test void corruptConfigurationBlocksOverwriteAndReloadCanRecover() throws Exception {
        try (var h=new Harness(new Protector(),true)) {
            Files.writeString(h.file,"broken=true"); h.open();
            h.fx(() -> { assertTrue(h.node("agent-save",Button.class).isDisabled()); assertTrue(h.node("agent-error",Label.class).getText().contains("禁止覆盖")); });
            assertEquals("broken=true",Files.readString(h.file));
            Files.delete(h.file); h.fx(() -> { h.window.confirmReloadWith(() -> true); h.node("agent-reload",Button.class).fire(); }); h.settle(); h.fill(); h.save();
            assertTrue(h.service.get().view().keyAvailable());
        }
    }

    @Test void protectionFailurePreservesInputForCorrectableRetryAndNeverShowsBackendSecret() throws Exception {
        var protector=new Protector(); protector.failProtect=true;
        try (var h=new Harness(protector,true)) {
            h.open(); h.fill(); h.fx(() -> h.select("agent-key-mode",KeyMode.PERSISTENT)); h.save();
            assertFalse(Files.exists(h.file)); h.fx(() -> {
                assertTrue(KEY.equals(h.node("agent-key",PasswordField.class).getText()));
                assertEquals("Synthetic display",h.node("agent-display-name",TextField.class).getText());
                assertFalse(h.node("agent-error",Label.class).getText().contains(KEY)); assertFalse(h.node("agent-save",Button.class).isDisabled());
            }); protector.failProtect=false; h.save(); assertTrue(Files.exists(h.file));
            h.fx(() -> assertEquals("",h.node("agent-key",PasswordField.class).getText()));
        }
    }

    @Test void slowSaveDisablesDuplicatesAndOrdinaryCloseWaitsForPhysicalCommit() throws Exception {
        var protector=new Protector(); protector.entered=new CountDownLatch(1); protector.release=new CountDownLatch(1);
        try (var h=new Harness(protector,true)) {
            h.open(); h.fill(); h.fx(() -> { h.select("agent-key-mode",KeyMode.PERSISTENT); h.node("agent-save",Button.class).fire(); });
            assertTrue(protector.entered.await(5,TimeUnit.SECONDS));
            h.fx(() -> { assertTrue(h.node("agent-save",Button.class).isDisabled()); h.node("agent-save",Button.class).fire(); h.node("agent-close",Button.class).fire(); assertTrue(h.window.stage().isShowing()); });
            assertFalse(Files.exists(h.file)); assertFalse(h.window.disposal().isDone()); protector.release.countDown();
            h.window.disposal().get(5,TimeUnit.SECONDS); assertTrue(Files.exists(h.file)); assertEquals(1,protector.calls.get());
            assertTrue(h.configs.session().lastSaveResult().succeeded()); assertEquals(AgentModelSession.State.ACTIVE,h.configs.session().state());
        }
    }

    @Test void explicitReloadInvalidatesSnapshotAndDropsSessionKey() throws Exception {
        try (var h=new Harness(new Protector(),true)) {
            h.open(); h.fill(); h.save(); var snapshot=h.service.get().snapshot();
            h.fx(() -> { h.window.confirmReloadWith(() -> true); h.node("agent-reload",Button.class).fire(); }); h.settle();
            assertFalse(snapshot.isCurrent()); assertThrows(AgentConfigurationException.class,snapshot::copyKey);
            h.fx(() -> assertTrue(h.node("agent-key-status",Label.class).getText().contains("重新输入")));
        }
    }

    @Test void failedSlowSaveCancelsPendingCloseAndPreservesCorrectableDraft() throws Exception {
        var protector=new Protector(); protector.failProtect=true; protector.entered=new CountDownLatch(1); protector.release=new CountDownLatch(1);
        try (var h=new Harness(protector,true)) {
            h.open(); h.fill(); h.fx(() -> { h.select("agent-key-mode",KeyMode.PERSISTENT); h.node("agent-save",Button.class).fire(); });
            assertTrue(protector.entered.await(5,TimeUnit.SECONDS)); h.fx(() -> h.node("agent-close",Button.class).fire());
            protector.release.countDown(); h.settle();
            h.fx(() -> { assertTrue(h.window.stage().isShowing()); assertFalse(h.window.isDisposed());
                assertTrue(KEY.equals(h.node("agent-key",PasswordField.class).getText())); assertFalse(h.node("agent-error",Label.class).getText().isEmpty()); });
            protector.failProtect=false; h.save(); assertTrue(Files.exists(h.file));
            h.fx(() -> assertTrue(h.window.stage().isShowing()));
        }
    }

    @Test void inputLimitsRejectOversizedPasteBeforeSave() throws Exception {
        try (var h=new Harness(new Protector(),false)) {
            h.open(); h.fx(() -> {
                h.node("agent-key",PasswordField.class).setText("x".repeat(4097)); assertTrue(h.node("agent-key",PasswordField.class).getText().isEmpty());
                h.node("agent-display-name",TextField.class).setText("x".repeat(129)); assertTrue(h.node("agent-display-name",TextField.class).getText().isEmpty());
                h.node("agent-base-url",TextField.class).setText("x".repeat(2049)); assertTrue(h.node("agent-base-url",TextField.class).getText().isEmpty());
            }); assertFalse(Files.exists(h.file));
        }
    }

    @Test void cancelledApplicationQuitResumesControlsAndKeepsSessionKey() throws Exception {
        try (var h=new Harness(new Protector(),true)) {
            h.open(); h.fill(); h.save(); var snapshot=h.service.get().snapshot(); var tabClose=new CompletableFuture<TabCloseOutcome>();
            var coordinator=new AsyncShutdownCoordinator(() -> tabClose,Thread::startVirtualThread,h.configs::closeFromBackground,f -> fail("UNEXPECTED_SHUTDOWN_FAILURE"));
            h.fx(h.configs::suspend); h.eventually(() -> h.node("agent-save",Button.class).isDisabled());
            var outcome=coordinator.shutdown(); tabClose.complete(TabCloseOutcome.CANCELLED); assertEquals(ShutdownOutcome.CANCELLED,outcome.toCompletableFuture().get(5,TimeUnit.SECONDS));
            h.fx(h.configs::resume); h.eventually(() -> !h.node("agent-save",Button.class).isDisabled()); assertTrue(snapshot.isCurrent());
            h.fx(() -> h.node("agent-display-name",TextField.class).setText("After cancelled quit")); h.save(); assertTrue(h.service.get().view().keyAvailable());
        }
    }

    @Test void applicationQuitWaitsForSaveWithoutNeedingFxCallbackToSettleService() throws Exception {
        var protector=new Protector(); protector.entered=new CountDownLatch(1); protector.release=new CountDownLatch(1);
        try (var h=new Harness(protector,true)) {
            h.open(); h.fill(); h.fx(() -> { h.select("agent-key-mode",KeyMode.PERSISTENT); h.node("agent-save",Button.class).fire(); });
            assertTrue(protector.entered.await(5,TimeUnit.SECONDS));
            var fxBlocked=new CountDownLatch(1); var releaseFx=new CountDownLatch(1);
            Platform.runLater(() -> { fxBlocked.countDown(); try { releaseFx.await(5,TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
            assertTrue(fxBlocked.await(5,TimeUnit.SECONDS));
            var closing=CompletableFuture.runAsync(h.configs::closeFromBackground);
            try {
                assertThrows(TimeoutException.class,() -> closing.get(100,TimeUnit.MILLISECONDS)); protector.release.countDown();
                long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(h.configs.session().state()!=AgentModelSession.State.CLOSED && System.nanoTime()<end) Thread.sleep(5);
                assertEquals(AgentModelSession.State.CLOSED,h.configs.session().state());
                assertTrue(h.configs.session().lastSaveResult().succeeded()); assertTrue(Files.exists(h.file)); assertFalse(closing.isDone());
                assertThrows(AgentConfigurationException.class,() -> h.service.get().snapshot());
            } finally { releaseFx.countDown(); }
            closing.get(5,TimeUnit.SECONDS); assertTrue(h.window.isDisposed());
        }
    }

    @Test void narrowWindowBothThemesKeepFooterVisibleAndFieldsScrollable() throws Exception {
        try (var h=new Harness(new Protector(),true)) {
            h.open(); h.save();
            h.fx(() -> { h.window.stage().setWidth(340); h.window.stage().setHeight(450); });
            h.eventually(() -> h.window.stage().getScene().getWidth()<340 && h.window.stage().getScene().getHeight()<450);
            h.fx(() -> {
                assertFalse(h.node("agent-error",Label.class).getText().isEmpty());
                for(String skin:new String[]{"dark","light"}) {
                    h.window.stage().getScene().getStylesheets().set(1,getClass().getResource("theme-"+skin+".css").toExternalForm());
                    var scene=h.window.stage().getScene(); scene.getRoot().applyCss(); scene.getRoot().layout();
                    var scroll=(ScrollPane)scene.lookup(".scroll-pane");
                    assertTrue(scroll.isFitToWidth()); assertTrue(scroll.getContent().getLayoutBounds().getHeight()>scroll.getViewportBounds().getHeight());
                    for(String id:new String[]{"agent-save","agent-reload","agent-close","agent-error","agent-connection-status"}) {
                        var control=scene.lookup("#"+id); var bounds=control.localToScene(control.getBoundsInLocal());
                        assertTrue(bounds.getMinX()>=0); assertTrue(bounds.getMaxX()<=scene.getWidth()+1); assertTrue(bounds.getMaxY()<=scene.getHeight()+1);
                    }
                    var pixels=scene.snapshot(null);
                    var png=new java.awt.image.BufferedImage((int)pixels.getWidth(),(int)pixels.getHeight(),java.awt.image.BufferedImage.TYPE_INT_ARGB);
                    for(int y=0;y<png.getHeight();y++) for(int x=0;x<png.getWidth();x++) png.setRGB(x,y,pixels.getPixelReader().getArgb(x,y));
                    try { assertTrue(javax.imageio.ImageIO.write(png,"png",Path.of(System.getProperty("java.io.tmpdir"),"agent-config-narrow-"+skin+".png").toFile())); }
                    catch(java.io.IOException failure) { throw new AssertionError("SYNTHETIC_SNAPSHOT_WRITE_FAILED"); }
                }
            });
        }
    }

    @Test void actualAppShellMenuQuitCancellationAndIrreversibleCleanupUseInjectedSession() throws Exception {
        AppShellWorkspaceShutdownTest.preloadFxNatives();
        try (var f=new AppShellWorkspaceShutdownTest.Fixture(); var h=new Harness(new Protector(),false)) {
            assertFalse(Files.exists(f.root.resolve(".datacube/agent")));
            h.fx(() -> {
                AppShellWorkspaceShutdownTest.set(f.shell,"agentModels",new LazyValue<>(() -> h.configs));
                var tools=(MenuButton)f.shell.getRoot().lookup("#workspace-tools");
                tools.getItems().stream().filter(item -> "agent-model-config".equals(item.getId())).findFirst().orElseThrow().fire();
                h.window=h.configs.window();
            }); h.settle(); h.fill(); h.save(); var snapshot=h.service.get().snapshot();
            // Close the model modal to admit the guarded application tab workflow.
            h.fx(() -> h.node("agent-close",Button.class).fire());
            var tab=f.open("agent-quit.sql","select 1;"); f.checkpoint(tab); f.seed(f.capture());
            var pane=f.pane(tab); var original=AppShellWorkspaceShutdownTest.get(pane,"mandatoryCloseGuard");
            var guard=new CompletableFuture<CloseGuardOutcome>();
            h.fx(() -> AppShellWorkspaceShutdownTest.set(pane,"mandatoryCloseGuard",(AsyncTabCloseGuard)() -> guard));
            var outcome=FxUiTestSupport.call(f.shell::shutdownAsync).toCompletableFuture();
            assertEquals(AgentModelSession.State.SUSPENDED,h.configs.session().state());
            h.fx(() -> { var old=h.configs.window(); h.configs.open(f.stage,AgentModelConfigurationWindowTest::theme); assertSame(old,h.configs.window()); });
            guard.complete(CloseGuardOutcome.REJECTED); assertEquals(ShutdownOutcome.CANCELLED,outcome.get(5,TimeUnit.SECONDS));
            assertEquals(AgentModelSession.State.ACTIVE,h.configs.session().state()); assertTrue(snapshot.isCurrent());
            h.open(); h.fx(() -> h.node("agent-display-name",TextField.class).setText("After actual AppShell cancel")); h.save();
            h.fx(() -> { h.node("agent-close",Button.class).fire(); AppShellWorkspaceShutdownTest.set(pane,"mandatoryCloseGuard",original); });
            assertEquals(ShutdownOutcome.COMPLETED,f.shutdown().get(10,TimeUnit.SECONDS)); f.assertCompleted();
            assertEquals(AgentModelSession.State.CLOSED,h.configs.session().state()); assertThrows(AgentConfigurationException.class,snapshot::copyKey);
            assertFalse(Files.exists(f.root.resolve(".datacube/agent"))); assertEquals(0,f.providerRequests.get());
        }
    }

    @Test void actualAppShellExportBarrierFailureDoesNotReachOriginalConnectionCleanup() throws Exception {
        AppShellWorkspaceShutdownTest.preloadFxNatives();
        try (var f=new AppShellWorkspaceShutdownTest.Fixture(); var h=new Harness(new Protector(),false)) {
            var tab=f.open("agent-barrier.sql","select 1;"); f.checkpoint(tab); f.seed(f.capture());
            h.fx(() -> AppShellWorkspaceShutdownTest.set(f.shell,"agentModels",new LazyValue<>(() -> h.configs)));
            // Initialize the injected owner without opening a default model path.
            FxUiTestSupport.call(() -> ((LazyValue<?>)AppShellWorkspaceShutdownTest.get(f.shell,"agentModels")).get());
            h.open(); h.fill(); h.save();
            var calls=new AtomicInteger(); var manager=AppShellWorkspaceShutdownTest.get(f.shell,"connMgr");
            var live=(java.util.Map<String,java.sql.Connection>)AppShellWorkspaceShutdownTest.get(manager,"live");
            var connection=(java.sql.Connection)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{java.sql.Connection.class},(proxy,method,args) -> {
                if(method.getName().equals("close")) { calls.incrementAndGet(); return null; }
                if(method.getName().equals("isClosed")) return false;
                throw new AssertionError("UNEXPECTED_CONNECTION_CALL");
            }); live.put("synthetic-barrier",connection);
            var tasks=(TableExportTasks)AppShellWorkspaceShutdownTest.get(f.shell,"tableExports");
            var owned=(Set<ExportDialog.ExportTask>)AppShellWorkspaceShutdownTest.get(tasks,"tasks");
            var constructor=ExportDialog.ExportTask.class.getDeclaredConstructors()[0]; constructor.setAccessible(true);
            var runner=(com.datacube.fx.task.FxTaskRunner)AppShellWorkspaceShutdownTest.get(f.shell,"tasks");
            var export=(ExportDialog.ExportTask)constructor.newInstance(runner.scope(),new AppShellTableExportShutdownTest.Ui(),new com.datacube.export.ResultExportOperation(),(Runnable)() -> {});
            export.physicalCompletion.completeExceptionally(new IllegalStateException("SYNTHETIC_EXPORT_SETTLEMENT_FAILURE"));
            owned.add(export); // Explicit synthetic failed physical receipt; bypass successful completion auto-removal.
            try {
                var method=AppShell.class.getDeclaredMethod("shutdownRemaining"); method.setAccessible(true);
                var result=CompletableFuture.runAsync(() -> {
                    try { method.invoke(f.shell); throw new AssertionError("EXPECTED_TEARDOWN_FAILURE"); }
                    catch(java.lang.reflect.InvocationTargetException expected) { assertTrue(expected.getCause() instanceof PartialCloseException); }
                    catch(IllegalAccessException failure) { throw new AssertionError(failure); }
                }); result.get(5,TimeUnit.SECONDS);
                assertEquals(0,calls.get()); assertTrue(live.containsKey("synthetic-barrier")); assertEquals(0,f.dispatcher.closes.get());
                assertEquals(AgentModelSession.State.CLOSED,h.configs.session().state());
            } finally { owned.remove(export); live.remove("synthetic-barrier"); }
            // Restore only fixture admission for normal fixture cleanup after the deliberately failed barrier.
        }
    }
    @Test void existing512ProfileKeepsExactBudgetAndIdAcrossOpenPermissionSavesKeepReplaceAndRetry()throws Exception {
        var original=new AgentProfile("old-low-profile",Set.of(SyntheticTool.GET_METRIC_DEFINITION),false,false,new Budget(20,8192,16384,16384,65536,8,4,10000,512));
        String replacement="SYNTHETIC-LOW-BUDGET-REPLACEMENT";
        try(var h=new Harness(new Protector(),true)){
            try(var service=new AgentConfigurationService(h.file,h.protector);var key=SecretChange.replace(KEY.toCharArray())){
                service.save(service.view().revision(),new AgentSettings(new ModelConnection("old-low-model","Old low",Protocol.RESPONSES,URI.create("http://127.0.0.1:1/"),"synthetic",Authentication.BEARER,5000),original,KeyMode.PERSISTENT),key);
            }
            h.open();assertEquals(original,h.service.get().view().settings().orElseThrow().profile());
            h.fx(()->{assertTrue(h.node("agent-profile-budget",Label.class).getText().contains("累计估算 512 tokens"));assertEquals(AgentModelConfigurationWindow.Intent.KEEP,h.node("agent-key-intent",ComboBox.class).getValue());assertEquals("",h.node("agent-key",PasswordField.class).getText());});
            h.save();assertEquals(original,h.service.get().view().settings().orElseThrow().profile());
            h.fx(()->{h.node("agent-display-name",TextField.class).setText("Explicit permission change");h.node("agent-profile-send-metadata",CheckBox.class).setSelected(true);h.node("agent-profile-send-preview",CheckBox.class).setSelected(true);for(var tool:SyntheticTool.values())h.node("agent-profile-tool-"+tool.name(),CheckBox.class).setSelected(true);});
            h.save();var enabled=h.service.get().view().settings().orElseThrow().profile();assertEquals(original.id(),enabled.id());assertEquals(original.budget(),enabled.budget());assertEquals(Set.of(SyntheticTool.values()),enabled.tools());assertTrue(enabled.sendMetadata());assertTrue(enabled.sendPreview());
            char[] kept=h.service.get().snapshot().copyKey();try{assertArrayEquals(KEY.toCharArray(),kept);}finally{Arrays.fill(kept,'\0');}
            long revision=h.service.get().view().revision();h.fx(()->h.select("agent-key-intent",AgentModelConfigurationWindow.Intent.REPLACE));h.save();
            assertEquals(revision,h.service.get().view().revision());assertEquals(enabled,h.service.get().view().settings().orElseThrow().profile());h.fx(()->assertFalse(h.node("agent-error",Label.class).getText().isEmpty()));
            h.fx(()->h.node("agent-key",PasswordField.class).setText(replacement));h.save();assertEquals(enabled,h.service.get().view().settings().orElseThrow().profile());
            char[] changed=h.service.get().snapshot().copyKey();try{assertArrayEquals(replacement.toCharArray(),changed);}finally{Arrays.fill(changed,'\0');}
            h.fx(()->h.node("agent-close",Button.class).fire());h.window.disposal().get(5,TimeUnit.SECONDS);h.open();assertEquals(enabled,h.service.get().view().settings().orElseThrow().profile());
            h.fx(()->{assertEquals("",h.node("agent-key",PasswordField.class).getText());assertTrue(h.node("agent-profile-budget",Label.class).getText().contains("累计估算 512 tokens"));});
        }
    }

    @Test void profileControlsRoundTripEveryToolAndBudgetWithKeepAndNoImplicitEnabling()throws Exception {
        var original=new AgentProfile("preserved-profile",Set.of(SyntheticTool.SEARCH_CATALOG,SyntheticTool.GET_METRIC_DEFINITION),true,false,new Budget(7,4096,8192,8192,65536,8,4,5000,1337));
        try(var h=new Harness(new Protector(),true)){
            try(var service=new AgentConfigurationService(h.file,h.protector);var key=SecretChange.replace(KEY.toCharArray())){
                service.save(service.view().revision(),new AgentSettings(new ModelConnection("preserved-model","Original",Protocol.RESPONSES,URI.create("http://127.0.0.1:1/"),"synthetic",Authentication.BEARER,5000),original,KeyMode.PERSISTENT),key);
            }
            h.open();h.fx(()->{
                for(var tool:SyntheticTool.values())assertEquals(original.tools().contains(tool),h.node("agent-profile-tool-"+tool.name(),CheckBox.class).isSelected());
                assertTrue(h.node("agent-profile-send-metadata",CheckBox.class).isSelected());assertFalse(h.node("agent-profile-send-preview",CheckBox.class).isSelected());assertTrue(h.node("agent-profile-budget",Label.class).getText().contains("1337"));
                h.node("agent-display-name",TextField.class).setText("Renamed only");assertEquals(AgentModelConfigurationWindow.Intent.KEEP,h.node("agent-key-intent",ComboBox.class).getValue());
            });
            h.save();assertEquals(original,h.service.get().view().settings().orElseThrow().profile());long revision=h.service.get().view().revision();
            h.fx(()->{h.node("agent-profile-send-metadata",CheckBox.class).setSelected(false);h.node("agent-profile-send-preview",CheckBox.class).setSelected(true);
                assertFalse(h.node("agent-profile-send-metadata",CheckBox.class).isSelected());assertFalse(h.node("agent-profile-tool-PREVIEW_QUERY",CheckBox.class).isSelected());
                assertTrue(h.node("agent-profile-combination",Label.class).getText().contains("preview_query"));assertTrue(h.node("agent-profile-combination",Label.class).getText().contains("发送元数据"));});
            assertEquals(revision,h.service.get().view().revision(),"editing controls cannot change configuration before explicit Save");h.save();var profile=h.service.get().view().settings().orElseThrow().profile();assertEquals(original.id(),profile.id());assertEquals(original.tools(),profile.tools());assertEquals(original.budget(),profile.budget());assertFalse(profile.sendMetadata());assertTrue(profile.sendPreview());
            char[] key=h.service.get().snapshot().copyKey();try{assertEquals(KEY,new String(key));}finally{Arrays.fill(key,'\0');}h.fx(()->assertEquals("",h.node("agent-key",PasswordField.class).getText()));
        }
    }

}
