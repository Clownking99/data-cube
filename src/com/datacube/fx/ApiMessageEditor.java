package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.workspace.TemplateFile;
import javafx.animation.PauseTransition;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.util.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.Header;

/** JavaFX normalizes newlines. Keep a byte-exact source until the operator explicitly edits or converts it. */
final class ApiMessageEditor {
    private final TextArea area;
    private final Label facts = hint("");
    private final ComboBox<String> endings;
    private final PauseTransition debounce = new PauseTransition(Duration.millis(180));
    private Node node;
    private final List<Node> actions;
    private final String caption;
    private String original;
    private boolean loading;

    ApiMessageEditor(OpsPage page, String id, Runnable changed) {
        this(page,id,changed,"");
    }

    ApiMessageEditor(OpsPage page, String id, Runnable changed, String caption) {
        this(page,id,changed,caption,null);
    }

    ApiMessageEditor(OpsPage page,String id,Runnable changed,String caption,String plainPrompt) {
        this.changed = changed;
        this.caption = caption.isEmpty() ? "" : caption+" · ";
        area = text(id,plainPrompt == null ? "输入 JSON，或载入本地 UTF-8 文件" : plainPrompt,8);
        if (!caption.isEmpty()) area.setAccessibleText(caption);
        area.setWrapText(false);
        endings = choice(id+"-eol", "LF", new String[]{"LF","CRLF"}, s -> s);
        var preview = button(id+"-pretty", "排版预览", () -> page.attempt(() -> {
            String formatted = JsonMessage.format(raw(), true);
            var output = view(id+"-preview", "", 12);
            output.setWrapText(false);
            output.setText(JsonMessage.preview(formatted));
            if (confirm(page,"排版预览",column(hint("只预览不改原文。应用会改变签名材料，按所选换行保存。"),output),
                    "应用到正文")) load(convert(formatted));
        }));
        var open = button(id+"-load","载入",() -> page.attempt(() -> {
            var path = choose(page,"载入 UTF-8 报文",null);
            if (path != null) page.background("正在读取本地报文…",
                    () -> TemplateFile.loadLocal(path,JsonMessage.REQUEST_BYTES), loaded -> {
                        load(loaded);
                        page.status("已载入本机报文，原始换行保留至首次编辑");
                    });
        }));
        var paste = button(id+"-paste","粘贴原文",() -> page.attempt(() -> {
            String source = Clipboard.getSystemClipboard().getString();
            if (source == null) throw new IllegalArgumentException("剪贴板中没有文本");
            load(source);
        }));
        actions = plainPrompt == null ? List.of(endings,preview,open,paste) : List.of(endings,open,paste);
        debounce.setOnFinished(e -> update());
        area.textProperty().addListener((o,old,value) -> {
            if (!loading) {
                original = null;
                changed.run();
                if (value.length() <= 4096) { debounce.stop(); update(); }
                else { facts.setText(caption+"正在计算字节数…"); debounce.playFromStart(); }
            }
        });
        endings.valueProperty().addListener((o,old,value) -> {
            if (!loading) { original = null; changed.run(); update(); }
        });
        update();
    }

    private String convert(String text) {
        return "CRLF".equals(endings.getValue()) ? text.replace("\n","\r\n") : text;
    }

    String raw() {
        return original == null ? convert(area.getText()) : original;
    }

    void locate(JsonComparison.Span span) {
        locate(area,raw(),span);
    }

    static void locate(TextArea area, String source, JsonComparison.Span span) {
        if (span == null) { area.deselect(); return; }
        if (!area.getText().equals(source.replace("\r\n","\n").replace('\r','\n'))) {
            throw new IllegalArgumentException("显示文字已改变，无法定位原文");
        }
        int from = span.start(), to = span.end();
        // Only CRLF collapses two characters into one in the editor. A bare CR keeps its width.
        for (int i = source.indexOf("\r\n"); i >= 0 && i < span.end(); i = source.indexOf("\r\n",i+2)) {
            if (i < span.start()) from--;
            to--;
        }
        area.selectRange(to,from);
    }

    Node node() {
        if (node == null) node = column(wrap(actions.toArray(Node[]::new)),fill(area),facts);
        return node;
    }

    // The request editor hosts the same controls in a shared toolbar with the current body type.
    List<Node> actions() { return actions; }
    TextArea area() { return area; }
    Label facts() { return facts; }
    void editable(boolean editable) { node().setDisable(!editable); }

    void load(String text) {
        JsonMessage.utf8(text, JsonMessage.REQUEST_BYTES);
        String normalized = text.replace("\r\n","\n").replace('\r','\n');
        if (normalized.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t')) {
            throw new IllegalArgumentException("报文含无法显示的控制字符");
        }
        loading = true;
        try {
            area.setText(normalized);
            area.positionCaret(0);
            endings.setValue(text.contains("\r\n") ? "CRLF" : "LF");
            original = text;
        } finally { loading = false; }
        update();
        changed.run();
    }

    private final Runnable changed;

    private void update() {
        try { facts.setText(caption+JsonMessage.describe(raw(),JsonMessage.REQUEST_BYTES)); }
        catch (IllegalArgumentException e) { facts.setText(caption+"正文超出上限或编码无效"); }
    }

    void dispose() {
        debounce.stop();
        loading = true;
        original = null;
        area.setText("");
    }

    static List<Header> headers(String text) {
        if (text.length() > 32768) throw new IllegalArgumentException("业务头超出上限");
        var fields = new ArrayList<Header>();
        for (String line : text.split("\\n")) {
            if (line.isBlank()) continue;
            int i = line.indexOf(':');
            if (i <= 0) throw new IllegalArgumentException("请求头请按每行 名称: 值 填写");
            String value = line.substring(i+1);
            if (value.startsWith(" ")) value = value.substring(1);
            fields.add(new Header(line.substring(0,i), value));
        }
        return List.copyOf(fields);
    }
}
