package com.datacube.fx;

import javafx.scene.Node;
import javafx.scene.control.TextArea;
import org.fxmisc.flowless.VirtualizedScrollPane;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;
import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.util.Collection;
import java.util.List;

/** Paints already validated JSON. Never parses untrusted documents with a rendering engine. */
final class ApiJsonPreview {
    private final Node view;
    private final CodeArea rich;
    private final TextArea plain;

    ApiJsonPreview(String formatted) {
        if (formatted.length() <= 48 * 1024 && formatted.lines().limit(1001).count() <= 1000) {
            plain = null;
            rich = new CodeArea();
            rich.setId("api-json-code");
            rich.setAccessibleText("格式化 JSON，只读");
            rich.getStyleClass().add("api-json-code");
            rich.setEditable(false);
            rich.setParagraphGraphicFactory(LineNumberFactory.get(rich));
            rich.replaceText(formatted);
            rich.setStyleSpans(0,styles(formatted));
            rich.getUndoManager().forgetHistory();
            rich.moveTo(0);
            var scroller = new VirtualizedScrollPane<>(rich);
            scroller.setMinSize(0,0);
            view = scroller;
        } else {
            // Avoid allocating a styled paragraph for every entry in a large array.
            rich = null;
            plain = OpsUi.view("api-json-plain","",8);
            plain.setAccessibleText("格式化 JSON，纯文本只读");
            plain.setWrapText(false);
            plain.setText(formatted);
            plain.positionCaret(0);
            view = plain;
        }
    }

    Node node() { return view; }
    void focus() {
        if (rich != null) rich.requestFocus();
        else plain.requestFocus();
    }
    String text() { return rich != null ? rich.getText() : plain.getText(); }
    String selected() { return rich != null ? rich.getSelectedText() : plain.getSelectedText(); }
    void select(int from,int to) {
        if (rich != null) {
            rich.selectRange(to,from);
            rich.requestFollowCaret();
        } else plain.selectRange(to,from);
    }

    void dispose() {
        if (rich != null) {
            rich.clear();
            rich.getUndoManager().forgetHistory();
            rich.dispose();
        } else plain.clear();
    }

    /** One forward scan. Handles escaped quotes, keys, exponents and literal values. */
    static StyleSpans<Collection<String>> styles(String value) {
        var spans = new StyleSpansBuilder<Collection<String>>();
        int last = 0;
        for (int i = 0; i < value.length();) {
            int start = i;
            char c = value.charAt(i++);
            String style;
            if (c == '"') {
                while (i < value.length()) {
                    char next = value.charAt(i++);
                    if (next == '\\' && i < value.length()) i++;
                    else if (next == '"') break;
                }
                style = i < value.length() && value.charAt(i) == ':' ? "json-key" : "json-string";
            } else if (c == '-' || (c >= '0' && c <= '9')) {
                while (i < value.length() && "0123456789.eE+-".indexOf(value.charAt(i)) >= 0) i++;
                style = "json-number";
            } else if (c == 't' || c == 'f' || c == 'n') {
                while (i < value.length() && Character.isLetter(value.charAt(i))) i++;
                style = "json-literal";
            } else continue;
            if (start > last) spans.add(List.of(),start-last);
            spans.add(List.of(style),i-start);
            last = i;
        }
        if (last < value.length() || value.isEmpty()) spans.add(List.of(),value.length()-last);
        return spans.create();
    }
}
