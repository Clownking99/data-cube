package com.datacube.fx;

import com.datacube.httpdebug.protocol.UploadBody;
import com.datacube.httpdebug.protocol.UploadFile;
import javafx.css.PseudoClass;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.stage.FileChooser;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;

import static com.datacube.fx.OpsUi.*;

/** The chooser, drag and drop and replacement share a single all-or-nothing local read. */
abstract class ApiUploadEditor extends ScrollPane {
    private static final PseudoClass OVER = PseudoClass.getPseudoClass("file-over");
    final OpsPage page;
    final Label facts = hint("");
    private final Runnable changed;
    private long epoch;

    ApiUploadEditor(OpsPage page, Runnable changed, String id) {
        this.page = page;
        this.changed = changed;
        setId(id);
        facts.setId(id+"-facts");
        getStyleClass().add("api-upload-editor");
        setFitToWidth(true);
        setMinSize(0,0);
        setPrefViewportHeight(200);
        setPrefViewportWidth(380);
        addEventFilter(DragEvent.DRAG_OVER,event -> {
            if (!event.getDragboard().hasFiles()) return;
            if (!page.closed() && !page.busy() && !isDisabled()) {
                event.acceptTransferModes(TransferMode.COPY);
                pseudoClassStateChanged(OVER,true);
            }
            event.consume();
        });
        setOnDragExited(event -> pseudoClassStateChanged(OVER,false));
        addEventFilter(DragEvent.DRAG_DROPPED,event -> {
            pseudoClassStateChanged(OVER,false);
            if (!event.getDragboard().hasFiles()) return;
            var files = event.getDragboard().getFiles();
            boolean accepted = !page.closed() && !page.busy() && !isDisabled() && !files.isEmpty();
            if (accepted) attach(files.stream().map(File::toPath).toList());
            event.setDropCompleted(accepted && page.calculating());
            event.consume();
        });
    }

    abstract List<Node> actions();
    abstract void attach(List<Path> paths);
    abstract UploadBody upload();
    abstract boolean reset();
    abstract void refresh();

    final void invalidate() { epoch++; }

    final void edited() {
        invalidate();
        refresh();
        changed.run();
    }

    final void chooseFiles(boolean multiple, Consumer<List<Path>> apply) {
        page.attempt(() -> {
            long before = epoch;
            var picker = new FileChooser();
            picker.setTitle(multiple ? "选择要添加的文件" : "选择文件");
            List<File> selected;
            if (multiple) selected = picker.showOpenMultipleDialog(owner(page));
            else {
                var file = picker.showOpenDialog(owner(page));
                selected = file == null ? null : List.of(file);
            }
            if (selected == null || selected.isEmpty() || page.closed() || page.busy() || isDisabled()) return;
            if (epoch != before) throw new IllegalArgumentException("草稿或目标已变化，请重新选择文件");
            apply.accept(selected.stream().map(File::toPath).toList());
        });
    }

    final void load(List<Path> paths, int available, Consumer<List<UploadFile>> apply) {
        if (page.closed() || page.busy() || isDisabled() || paths.isEmpty()) return;
        if (paths.size() > available) {
            page.warning(available == 1 ? "请一次选择一个文件" : "超出表单限额，每次最多 16 个文件、128 个字段");
            return;
        }
        long before = epoch;
        var inputs = List.copyOf(paths);
        read(page,"正在核对本地文件 · 未发送",() -> {
            var files = new ArrayList<UploadFile>();
            long total = 0;
            for (Path path : inputs) {
                var file = UploadFile.select(path);
                total += file.length();
                if (total > UploadBody.MAX_BYTES) throw new IllegalArgumentException("所选文件合计超过 16 MiB");
                files.add(file);
            }
            return files;
        },files -> {
            if (epoch != before || isDisabled()) throw new IllegalArgumentException("草稿或目标已变化，未添加文件");
            apply.accept(files);
            edited();
            page.status("已核对 "+files.size()+" 个文件 · 发送前将再次检查内容");
        });
    }

    static <T> void read(OpsPage page, String label, Callable<T> job, Consumer<T> accept) {
        page.calculate(label,() -> {
            try { return job.call(); }
            catch (UploadFile.Unavailable e) { throw new IllegalArgumentException(e.getMessage()); }
        },accept);
    }
}
