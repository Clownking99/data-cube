package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.runtime.HandoffBrief;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.layout.StackPane;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.datacube.fx.ApiReconciliationTest.dialogs;
import static com.datacube.fx.FxUiTestSupport.call;
import static org.junit.jupiter.api.Assertions.*;

class OpsLogTimelineTest {
    private static final Instant START = Instant.parse("2026-12-18T02:25:03.260Z");
    private static final Path EXAMPLES = Path.of("docs/product/intranet-toolbox/examples");
    private static final Path APP = EXAMPLES.resolve("sample-log.txt");
    private static final Path GATEWAY = EXAMPLES.resolve("sample-gateway.txt");
    private static final String TRACE = "trial-W2";
    @TempDir Path dir;

    @Test void receivedWindowAndMultipleSelectionsRequireAnExplicitReadAndCannotWriteBack() throws Exception {
        var page = call(() -> {
            var p = attach(OpsUtilitiesPane.received(START,20_000));
            input(p,"ops-trace").setText(TRACE);
            input(p,"ops-log-zone").setText("Asia/Shanghai");
            p.addLogs(List.of(APP));
            assertTrue(button(p,"ops-log-merge").isDisabled());
            assertFalse(button(p,"ops-log-open").isVisible());
            p.addLogs(List.of(GATEWAY));
            assertFalse(button(p,"ops-log-merge").isDisabled());
            assertEquals("Asia/Shanghai",input(p,"ops-log-zone-0").getText());
            input(p,"ops-log-zone-1").setText("UTC");
            assertTrue(evidence(p).isEmpty());
            assertFalse(p.busy());
            button(p,"ops-log-merge").fire();
            assertTrue(p.busy());
            return p;
        });
        try {
            await(page);
            call(() -> {
                String merged = evidence(page);
                assertTrue(merged.contains("F2 · UTC  窗内 2 行 · 窗外 1 行 · 时间待核实 1 行"),merged);
                assertTrue(merged.contains("F1 L4  2026-12-18T02:25:03.260Z"));
                assertTrue(merged.contains("F2 L2  2026-12-18T02:25:13.260Z  WARN  HTTP 504"));
                assertFalse(merged.contains("trial-W2"));
                assertFalse(merged.contains("sample-"));
                assertFalse(merged.contains("stage"));
                assertFalse(button(page,"ops-log-note").isVisible());
                assertFalse(selector(page).isVisible());
                input(page,"ops-log-margin").setText("0");
                assertTrue(evidence(page).isEmpty());
                button(page,"ops-log-merge").fire();
                return null;
            });
            await(page);
            call(() -> {
                assertTrue(evidence(page).contains("F2 · UTC  窗内 1 行 · 窗外 2 行 · 时间待核实 1 行"));
                input(page,"ops-log-zone-0").setText("private-invalid-zone");
                button(page,"ops-log-merge").fire();
                assertFalse(page.busy());
                assertTrue(evidence(page).isEmpty());
                assertTrue(page.notice.getText().contains("F1"));
                assertFalse(page.notice.getText().contains("private"));
                button(page,"ops-log-remove-0").fire();
                assertEquals("UTC",input(page,"ops-log-zone-0").getText());
                assertTrue(button(page,"ops-log-merge").isDisabled());
                assertThrows(IllegalArgumentException.class,() -> page.addLogs(List.of(APP,APP,APP,APP)));
                assertNull(page.lookup("#ops-log-zone-1"));
                button(page,"ops-log-clear").fire();
                assertNull(page.lookup("#ops-log-file-0"));
                assertTrue(button(page,"ops-log-open").isVisible());
                page.search(APP);
                return null;
            });
            await(page);
            assertTrue(call(() -> evidence(page).contains("窗内 2 行")));
        } finally { close(page); }
    }

    @Test void oneSourceIsSelectedExplicitlyAndOnlyItsConfirmedCountsEnterTheOriginalHandoff() throws Exception {
        var row = original();
        var page = begin(row);
        try {
            await(page);
            call(() -> {
                ComboBox<?> selection = selector(page);
                var note = button(page,"ops-log-note");
                assertTrue(selection.isVisible());
                assertTrue(note.isDisabled());
                assertNull(selection.getValue());
                assertEquals(2,selection.getItems().size());
                String initial = row.handoff();
                selection.getSelectionModel().select(0);
                dialogs(note::fire,dialog -> {
                    assertTrue(input(dialog,"ops-note-preview").getText().contains("按 Asia/Shanghai"));
                    selection.getSelectionModel().select(1);
                });
                assertEquals(initial,row.handoff(),"cannot append stale confirmation");
                dialogs(note::fire,dialog -> {
                    String preview = input(dialog,"ops-note-preview").getText();
                    assertTrue(preview.contains("按 UTC"));
                    assertTrue(preview.contains("窗内 2 行 · 窗外 1 行 · 时间待核实 1 行"));
                    for (var value : List.of("F2","HTTP 504","trial-W2","sample-","Asia/Shanghai","PRIVATE")) {
                        assertFalse(preview.contains(value),value);
                    }
                });
                var received = HandoffBrief.read(row.handoff());
                assertEquals(1,received.observations().size());
                assertTrue(received.next().contains("禁止直接重发"));
                assertFalse(note.isVisible());
                assertFalse(selection.isVisible());
                assertTrue(selection.getItems().isEmpty());
                return null;
            });
        } finally { close(page); }
    }

    @Test void editsCancellationReadFailuresAndRemovalDiscardPriorEvidenceAndDisableAppending() throws Exception {
        var row = original();
        var missing = dir.resolve("PRIVATE-gone.log");
        var page = begin(row);
        try {
            await(page);
            call(() -> {
                selector(page).getSelectionModel().selectFirst();
                assertFalse(button(page,"ops-log-note").isDisabled());
                button(page,"ops-log-merge").fire();
                input(page,"ops-trace").setText("other-id");
                input(page,"ops-trace").setText(TRACE);
                return null;
            });
            await(page);
            call(() -> {
                assertCleared(page);
                button(page,"ops-log-merge").fire();
                button(page,"ops-log-cancel").fire();
                return null;
            });
            await(page);
            call(() -> {
                assertCleared(page);
                assertNull(page.getTop());
                page.addLogs(List.of(missing));
                button(page,"ops-log-merge").fire();
                return null;
            });
            await(page);
            call(() -> {
                assertCleared(page);
                assertFalse(page.notice.getText().contains("PRIVATE"));
                button(page,"ops-log-remove-2").fire();
                button(page,"ops-log-merge").fire();
                return null;
            });
            await(page);
            call(() -> {
                assertFalse(evidence(page).isEmpty());
                selector(page).getSelectionModel().selectFirst();
                button(page,"ops-log-remove-1").fire();
                assertCleared(page);
                assertTrue(HandoffBrief.read(row.handoff()).observations().isEmpty());
                return null;
            });
        } finally { close(page); }
    }

    @Test void standaloneSearchUsesNoWindowAndCloseReleasesSelectionEvenDuringAnotherRead() throws Exception {
        var file = Files.writeString(dir.resolve("PRIVATE.log"),"test-event "+TRACE+"\n");
        var page = call(() -> {
            var p = attach(new OpsUtilitiesPane(2,TRACE));
            p.addLogs(List.of(file,APP));
            input(p,"ops-log-zone-1").setText("+08:00");
            button(p,"ops-log-merge").fire();
            return p;
        });
        await(page);
        var fields = call(() -> {
            assertFalse(evidence(page).contains("窗内"));
            assertTrue(evidence(page).contains("F2 L4  2026-12-18T02:25:03.260Z"));
            assertTrue(evidence(page).contains("F1 L1  级别未知"));
            assertFalse(evidence(page).contains("PRIVATE"));
            assertFalse(button(page,"ops-log-note").isVisible());
            var references = List.of(input(page,"ops-evidence"),input(page,"ops-trace"));
            button(page,"ops-log-merge").fire();
            return references;
        });
        close(page);
        call(() -> {
            assertNull(page.getCenter());
            for (var field : fields) assertTrue(field.getText().isEmpty());
            return null;
        });
    }

    private static OpsHistoryPane.Row original() {
        var sent = new ExchangeResult.Snapshot("POST","/private","PRIVATE","PRIVATE",START,"","",
                "PRIVATE",7,12,"PRIVATE",ReleaseCheck.Peer.UNKNOWN,"PRIVATE");
        var result = new ExchangeResult(START,20_000,0,ExchangeResult.State.TIMEOUT,true,true,
                RequestRecipe.Business.UNKNOWN,sent,"PRIVATE","PRIVATE",7);
        return OpsHistoryPane.Row.from(result,ServiceBinding.Environment.TEST,ServiceBinding.Risk.WRITE,"a263773646f8");
    }

    private static OpsUtilitiesPane begin(OpsHistoryPane.Row row) throws Exception {
        return call(() -> {
            var p = attach(new OpsUtilitiesPane(2,TRACE,row));
            p.addLogs(List.of(APP,GATEWAY));
            input(p,"ops-log-zone-0").setText("Asia/Shanghai");
            input(p,"ops-log-zone-1").setText("UTC");
            button(p,"ops-log-merge").fire();
            return p;
        });
    }

    private static OpsUtilitiesPane attach(OpsUtilitiesPane page) {
        page.init();
        var scene = new Scene(new StackPane(page),680,520);
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        return page;
    }

    private static void assertCleared(OpsUtilitiesPane page) {
        assertTrue(evidence(page).isEmpty());
        assertFalse(button(page,"ops-log-note").isVisible());
        assertFalse(selector(page).isVisible());
        assertTrue(selector(page).getItems().isEmpty());
    }
    private static TextInputControl input(javafx.scene.Node page,String id) {
        return (TextInputControl)java.util.Objects.requireNonNull(page.lookup("#"+id),id);
    }
    private static String evidence(OpsUtilitiesPane page) { return input(page,"ops-evidence").getText(); }
    private static ComboBox<?> selector(OpsUtilitiesPane page) { return (ComboBox<?>)page.lookup("#ops-log-note-source"); }
    private static Button button(OpsUtilitiesPane page,String id) { return (Button)page.lookup("#"+id); }
    private static void await(OpsUtilitiesPane page) throws Exception {
        long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime()<deadline) {
            if (!call(page::busy)) return;
            Thread.sleep(20);
        }
        fail("Log page did not settle");
    }
    private static void close(OpsUtilitiesPane page) throws Exception {
        assertEquals(CloseGuardOutcome.APPROVED,page.requestClose(true).toCompletableFuture().get(5,TimeUnit.SECONDS));
        call(() -> { page.finalizeOnFx(); return null; });
    }
}
