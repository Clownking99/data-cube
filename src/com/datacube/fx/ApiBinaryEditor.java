package com.datacube.fx;

import com.datacube.httpdebug.protocol.UploadBody;
import com.datacube.httpdebug.protocol.UploadFile;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.List;

import static com.datacube.fx.OpsUi.*;

final class ApiBinaryEditor extends ApiUploadEditor {
    private enum Source { FILE, HEX }
    private final javafx.scene.control.ComboBox<Source> source = choice("api-binary-source",Source.FILE,
            Source.values(),v -> v == Source.FILE ? "本地文件" : "十六进制");
    private final TextField media = input("api-binary-media",UploadBody.OCTET_STREAM);
    private final TextArea hex = text("api-binary-hex","00 FF 41 42   ·   每字节两位，可用空格或换行分隔",4);
    private final Button select = WorkspaceIcon.FOLDER.on(button("api-binary-select","选择文件…",
            () -> chooseFiles(false,this::attach)));
    private final Button remove = button("api-binary-remove","移除",this::remove);
    private final javafx.scene.control.Label name = label("");
    private final TextField digest = input("api-binary-digest","SHA-256");
    private final VBox file = column(name,row(hint("SHA-256"),fill(digest)));
    private UploadFile selected;

    ApiBinaryEditor(OpsPage page,Runnable changed) {
        super(page,changed,"api-binary-editor");
        source.setAccessibleText("二进制来源");
        source.setPrefWidth(116);
        media.setText(UploadBody.OCTET_STREAM);
        media.setAccessibleText("请求媒体类型");
        media.setTooltip(new Tooltip("Content-Type · 例如 image/png、application/pdf，不含参数"));
        hex.setAccessibleText("十六进制字节");
        digest.setEditable(false);
        digest.setAccessibleText("文件 SHA-256");
        digest.getStyleClass().add("ops-code");
        name.setId("api-binary-filename");
        name.setMaxWidth(Double.MAX_VALUE);
        file.setAlignment(Pos.CENTER_LEFT);
        file.getStyleClass().add("api-file-zone");
        file.setMinHeight(VBox.USE_PREF_SIZE);
        file.setOnMouseClicked(e -> {
            if (e.getClickCount() == 1 && e.getTarget() == file) select.fire();
        });
        var box = new VBox(8,row(hint("Content-Type"),fill(media)),fill(file),fill(hex));
        box.setMinWidth(0);
        box.setMinHeight(VBox.USE_COMPUTED_SIZE);
        setFitToHeight(true);
        setContent(box);
        source.valueProperty().addListener((o,a,b) -> edited());
        media.textProperty().addListener((o,a,b) -> edited());
        hex.textProperty().addListener((o,a,b) -> edited());
        refresh();
    }

    @Override List<Node> actions() { return List.of(source,select,remove); }

    @Override void attach(List<Path> paths) {
        load(paths,1,files -> {
            selected = files.getFirst();
            source.setValue(Source.FILE);
        });
    }

    private void remove() {
        selected = null;
        edited();
    }

    @Override UploadBody upload() {
        return source.getValue() == Source.HEX ? UploadBody.hex(hex.getText(),media.getText())
                : UploadBody.binary(selected,media.getText());
    }

    @Override void refresh() {
        boolean binary = source.getValue() == Source.FILE;
        show(file,binary);
        show(hex,!binary);
        boolean present = selected != null;
        show(select,binary);
        show(remove,binary && present);
        show(digest.getParent(),present);
        select.setText(present ? "更换文件…" : "选择文件…");
        name.setText(present ? selected.fileName()+"    ·    "+selected.length()+" 字节" : "拖入一个文件，或从本机选择");
        digest.setText(present ? selected.digest() : "");
        facts.setText(binary ? "原始字节  ·  不发送文件名  ·  最大 16 MiB" : hexHint());
    }

    private String hexHint() {
        var input = hex.getText();
        if (input.isEmpty()) return "只发送解码后的字节  ·  最大 1 MiB";
        if (input.length()>16_384) return "点「本地核对」查看解码后的字节数  ·  最大 1 MiB";
        try { return "已解码 "+UploadBody.hex(input,UploadBody.OCTET_STREAM).length()+" 字节  ·  最大 1 MiB"; }
        catch (IllegalArgumentException error) { return error.getMessage(); }
    }

    @Override boolean reset() {
        boolean data = selected != null || !hex.getText().isEmpty();
        invalidate();
        selected = null;
        source.setValue(Source.FILE);
        hex.setText("");
        media.setText(UploadBody.OCTET_STREAM);
        refresh();
        return data;
    }
}
