package com.datacube.fx;

import com.datacube.httpdebug.runtime.ResponseContent;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.VBox;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.util.Collection;
import java.util.HexFormat;
import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Renders only a page of bytes. No image, archive, browser, or platform content handler is involved. */
final class ApiHexPreview extends VBox {
    private static final int PAGE = 256;
    private static final HexFormat HEX = HexFormat.of().withUpperCase();
    private final ResponseContent source;
    private final OpsPage page;
    private final CodeArea dump = new CodeArea();
    private final VirtualizedScrollPane<CodeArea> scroll = new VirtualizedScrollPane<>(dump);
    private final TextArea details = view("api-bytes-details","",6);
    private final Button info = button("api-bytes-info","详情",() -> details(!details.isVisible()));
    private final TextField address = input("api-bytes-offset","偏移");
    private final Button previous = button("api-bytes-previous","上一页",() -> navigate(-1));
    private final Button next = button("api-bytes-next","下一页",() -> navigate(1));
    private final Label pages = hint("");
    private int position, highlight, columns = 16;
    private boolean disposed;

    ApiHexPreview(OpsPage page, ResponseContent content) {
        this.source = content;
        this.page = page;
        setId("api-byte-view");
        setMinSize(0,0);
        var name = label(content.suggestedName()+(content.mediaType().isEmpty() ? "" : "   ·   "+content.mediaType()));
        name.setId("api-bytes-name");
        name.setWrapText(false);
        name.setTooltip(new Tooltip(name.getText()));
        info.setTooltip(new Tooltip("查看媒体类型、字节数和 SHA-256"));
        address.setMinWidth(96);
        address.setPrefWidth(102);
        address.setMaxWidth(102);
        address.setAccessibleText("跳转到字节偏移，十进制或 0x 十六进制");
        address.setTooltip(new Tooltip("从 0 开始的字节偏移，例如 256 或 0x100，回车跳转"));
        address.setTextFormatter(new TextFormatter<>(edit -> edit.getControlNewText().length() <= 12 ? edit : null));
        address.setOnAction(e -> jump());
        address.setOnKeyPressed(e -> {
            if (e.getCode() == KeyCode.ESCAPE) { address.setText(offset()); dump.requestFocus(); e.consume(); }
        });
        pages.setMinWidth(USE_PREF_SIZE);
        var tools = row(fill(name),info,address,previous,pages,next);
        tools.setId("api-bytes-toolbar");
        dump.setId("api-response-bytes");
        dump.getStyleClass().add("api-byte-code");
        dump.setAccessibleText("字节偏移、十六进制和可打印 ASCII，只读");
        dump.setEditable(false);
        dump.setWrapText(false);
        scroll.setMinSize(0,0);
        details.setText("建议名称  "+content.suggestedName()
                +"\n媒体类型  "+(content.mediaType().isEmpty() ? "未明确声明" : content.mediaType())
                +"\n"+(content.partial() ? "本段长度" : "原始长度")+"  "+content.length()+" 字节"
                +"\nSHA-256  "+content.digest()
                +"\n\n"+(content.partial() ? "分段响应，仅供预览。摘要只对应收到的片段。" :
                        "另存为保留收到的原始字节，不应用排版或换行转换。")
                +(content.encoded() ? "\n响应带有内容编码，未解压。" : "")
                +"\n请先核实来源，谨慎打开下载的文件。");
        details.positionCaret(0);
        getChildren().addAll(tools,fill(scroll),fill(details));
        details(false);
        widthProperty().addListener((o,before,width) -> {
            boolean compact = width.doubleValue() < 460;
            previous.setText(compact ? "‹" : "上一页");
            next.setText(compact ? "›" : "下一页");
            int count = width.doubleValue() < 600 ? 8 : 16;
            if (columns != count && !disposed) { columns = count; render(); }
        });
        previous.setAccessibleText("上一页");
        next.setAccessibleText("下一页");
        render();
    }

    private void details(boolean open) {
        info.setText(open ? "查看字节" : "详情");
        show(details,open);
        show(scroll,!open);
        for (var item : List.of(address,previous,pages,next)) show(item,!open && source.length() > 0);
    }

    private String offset() { return "0x"+HEX.toHexDigits(position); }

    private void jump() {
        String raw = address.getText().strip();
        try {
            boolean hex = raw.matches("0[xX][0-9a-fA-F]+");
            if (!hex && !raw.matches("[0-9]+")) throw new NumberFormatException();
            int index = Integer.parseInt(hex ? raw.substring(2) : raw,hex ? 16 : 10);
            if (index >= source.length()) throw new NumberFormatException();
            reveal(index,1);
        } catch (NumberFormatException invalid) {
            page.warning("请输入 0 至 "+(source.length()-1)+" 的字节偏移，支持 0x 十六进制。");
            address.selectAll();
        }
    }

    private void navigate(int step) {
        int start = (position/PAGE+step)*PAGE;
        if (start >= 0 && start < source.length()) reveal(start,0);
    }

    void reveal(int offset, int length) {
        if (disposed) return;
        details(false);
        position = offset;
        highlight = length;
        render();
    }

    void focus() {
        if (details.isVisible()) details.requestFocus();
        else dump.requestFocus();
    }

    private void render() {
        int start = position/PAGE*PAGE;
        // Include the end of a highlighted match even when it crosses the page boundary.
        int end = Math.min(source.length(),Math.max(start+PAGE,position+highlight));
        var bytes = source.preview();
        var text = new StringBuilder();
        var spans = new StyleSpansBuilder<Collection<String>>();
        int caret = 0;
        for (int row=start;row<end;row+=columns) {
            if (row > start) { text.append('\n'); spans.add(List.of(),1); }
            text.append(HEX.toHexDigits(row)).append("   ");
            spans.add(List.of("byte-offset"),11);
            for (int i=row;i<row+columns;i++) {
                if (i == row+8) { text.append(' '); spans.add(List.of(),1); }
                if (i == position) caret = text.length();
                text.append(i < end ? HEX.toHexDigits(bytes.get(i)) : "  ").append(' ');
                spans.add(i >= position && i < position+highlight ? List.of("byte-hit") : List.of(),3);
            }
            text.append("  ");
            int count = Math.min(columns,end-row);
            for (int i=row;i<row+count;i++) {
                int c = Byte.toUnsignedInt(bytes.get(i));
                text.append(c >= 32 && c < 127 ? (char)c : '.');
            }
            spans.add(List.of("byte-ascii"),count+2);
        }
        dump.replaceText(text.isEmpty() ? "空文件 · 0 字节" : text.toString());
        if (!text.isEmpty()) dump.setStyleSpans(0,spans.create());
        dump.getUndoManager().forgetHistory();
        dump.moveTo(caret);
        dump.requestFollowCaret();
        address.setText(offset());
        previous.setDisable(start == 0);
        next.setDisable(start+PAGE >= source.length());
        pages.setText((start/PAGE+1)+" / "+Math.ceilDiv(source.length(),PAGE));
    }

    void dispose() {
        disposed = true;
        dump.clear();
        dump.getUndoManager().forgetHistory();
        dump.dispose();
        details.clear();
    }
}
