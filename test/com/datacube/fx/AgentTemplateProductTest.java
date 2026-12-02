package com.datacube.fx;

import com.datacube.agent.catalog.PreviewPlans.Operator;
import com.datacube.agent.catalog.SyntheticRelationBinding;
import com.datacube.spi.model.DbType;
import javafx.scene.Scene;
import javafx.scene.control.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class AgentTemplateProductTest {
    @TempDir Path directory;

    private final AtomicReference<Path> selection=new AtomicReference<>();
    private AgentPreviewEditor editor;
    private Scene scene;
    private final AtomicReference<String> invalid=new AtomicReference<>();

    private void start(AgentModelPreviewTest.Fixture f) throws Exception {
        f.prepare();
        FxUiTestSupport.call(()->{
            editor=new AgentPreviewEditor(f.session,f.candidate,f.prepared,DbType.POSTGRESQL,200,
                    scope->{throw new AssertionError("unexpected preview approval");},invalid::set,
                    (owner,saving)->{var path=selection.getAndSet(null);return path==null?null:path.toFile();},()->{throw new AssertionError("unexpected stale export");});
            scene=new Scene(editor.node());
            return null;
        });
    }

    private <T> T control(String id,Class<T> type) { return type.cast(scene.lookup("#agent-"+id)); }
    private void fx(Runnable action) throws Exception { FxUiTestSupport.call(()->{action.run();return null;}); }
    private void click(String id) throws Exception {
        fx(()->{
            var button=control(id,Button.class);
            assertFalse(button.isDisabled(),id);
            button.fire();
        });
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        while (FxUiTestSupport.call(editor::operation)!=null) {
            assertTrue(System.nanoTime()<until,id);
            Thread.sleep(5);
        }
    }
    private void manualReview() throws Exception {
        fx(()->{
            control("preview-projection",ListView.class).getSelectionModel().selectIndices(0,1);
            control("preview-rows",TextField.class).setText("3");
            control("preview-add-condition",Button.class).fire();
            control("preview-condition-column-0",ComboBox.class).getSelectionModel().selectFirst();
            control("preview-condition-operator-0",ComboBox.class).setValue(Operator.EQ);
            control("preview-condition-value-0",TextArea.class).setText("6.78");
        });
        click("preview-review");
    }

    @Test void savedFileLoadsIntoTypedInputsAndExportsOnlyAfterNewApproval() throws Exception {
        var fixtures=new AgentModelPreviewTest();
        fixtures.directory=directory;
        try (var f=fixtures.new Fixture()) {
            new SyntheticRelationBinding(f.jdbc,"Exact.雪");
            start(f);
            manualReview();
            var template=directory.resolve("report.json");
            click("template-save"); // chooser cancelled
            assertFalse(Files.exists(template));
            selection.set(template);
            click("template-save");
            String document=Files.readString(template);
            assertTrue(document.contains("DATACUBE_RAW_ROWS_V1"));
            assertFalse(document.contains("6.78"));

            var rejected=directory.resolve("invalid.json");
            for (String text:new String[]{" ".repeat(65537),document.replace("RAW_ROWS_V1","RAW_ROWS_V2"),
                    document.replace("\"table\":\"object0\"","\"table\":\"other\"")}) {
                Files.writeString(rejected,text);
                selection.set(rejected);
                click("template-load");
                fx(()->{
                    assertFalse(control("template-fields",javafx.scene.layout.VBox.class).isVisible());
                    assertTrue(control("preview-approve",Button.class).isDisabled());
                    assertFalse(control("preview-error",Label.class).getText().isEmpty());
                });
            }
            selection.set(template);
            click("template-load");
            click("preview-review");
            fx(()->assertTrue(control("preview-error",Label.class).getText().contains("p1")));
            var target=directory.resolve("rows.jsonl");
            fx(()->{
                var parameter=control("template-p1",TextArea.class);
                assertTrue(parameter.getAccessibleText().contains("amount"));
                parameter.setText("2.345");
                control("export-mode",CheckBox.class).setSelected(true);
                control("export-target",TextField.class).setText(target.toString());
                control("export-rows",TextField.class).setText("10");
                control("export-bytes",TextField.class).setText("8192");
            });
            click("preview-review");
            fx(()->{
                assertTrue(control("export-approve",Button.class).isDisabled());
                assertTrue(control("preview-error",Label.class).getText().contains("精度"));
                control("template-p1",TextArea.class).setText("2.34");
            });
            click("preview-review");
            fx(()->{
                assertTrue(control("preview-review-text",TextArea.class).getText().contains("2.34"));
                control("template-p1",TextArea.class).setText("5.60");
                assertTrue(control("export-approve",Button.class).isDisabled());
            });
            click("preview-review");
            var fromExport=directory.resolve("from-export.json");
            selection.set(fromExport);
            click("template-save");
            assertFalse(Files.readString(fromExport).contains("5.60"));
            assertEquals(0,f.jdbc.business.get());
            assertFalse(Files.exists(target));
            click("export-approve");
            var sha=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(target)));
            fx(()->assertTrue(control("preview-review-text",TextArea.class).getText().contains(sha)));
            assertEquals("5.60",f.jdbc.bindings.getLast().getFirst().toString());
            click("template-load"); // cancelling retires the loaded template and credentials for that review
            fx(()->assertFalse(control("template-fields",javafx.scene.layout.VBox.class).isVisible()));
            assertEquals(1,f.jdbc.business.get());
            assertNull(invalid.get());
        }
    }

    @Test void emptyPostgresTextRequiresAnExplicitChoice() throws Exception {
        var fixtures=new AgentModelPreviewTest();
        fixtures.directory=directory;
        try (var f=fixtures.new Fixture()) {
            start(f);
            manualReview();
            click("preview-edit");
            fx(()->{
                control("preview-condition-column-0",ComboBox.class).getSelectionModel().select(1);
                control("preview-condition-value-0",TextArea.class).setText("example");
            });
            click("preview-review");
            var path=directory.resolve("text.json");
            selection.set(path);
            click("template-save");
            selection.set(path);
            click("template-load");
            click("preview-review");
            fx(()->{
                assertTrue(control("preview-approve",Button.class).isDisabled());
                control("template-empty-p1",CheckBox.class).setSelected(true);
            });
            click("preview-review");
            fx(()->{
                assertFalse(control("preview-approve",Button.class).isDisabled());
                assertTrue(control("preview-review-text",TextArea.class).getText().contains("\"value\":\"\""));
                control("template-empty-p1",CheckBox.class).setSelected(false);
                assertTrue(control("preview-approve",Button.class).isDisabled());
            });
            assertEquals(0,f.jdbc.business.get());
        }
    }

    @Test void revocationBeforeQueuedSavePreservesFile() throws Exception {
        var fixtures=new AgentModelPreviewTest();
        fixtures.directory=directory;
        try (var f=fixtures.new Fixture()) {
            start(f);
            manualReview();
            var target=Files.writeString(directory.resolve("existing.json"),"original");
            selection.set(target);
            var release=new CountDownLatch(1);
            f.worker.execute(()->AgentModelPreviewTest.block(release));
            try {
                fx(()->control("template-save",Button.class).fire());
                assertNotNull(FxUiTestSupport.call(editor::operation));
                fx(()->editor.dispose(true));
            } finally { release.countDown(); }
            f.worker.submit(()->{}).get(5,TimeUnit.SECONDS);
            assertEquals("original",Files.readString(target));
            assertEquals(0,f.jdbc.business.get());
        }
    }
}
