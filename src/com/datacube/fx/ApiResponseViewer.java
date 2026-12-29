package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.runtime.ResponseContent;
import com.datacube.httpdebug.tools.JsonValueLocator;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.StackPane;

import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Local views of a single receipt. The unformatted body always owns comparison offsets. */
final class ApiResponseViewer {
    private final TextArea raw;
    private final TabPane results;
    private final StackPane body;
    private final OpsPage page;
    private final List<TextArea> fields;
    private final TextField query = input("api-response-filter","在当前响应页查找");
    private final Label count = hint("");
    private final Button previous = tool("api-response-previous",WorkspaceIcon.UP,"上一处  Shift+Enter",() -> move(-1));
    private final Button next = tool("api-response-next",WorkspaceIcon.DOWN,"下一处  Enter",() -> move(1));
    private final Button close = tool("api-response-close",WorkspaceIcon.CLEAR,"关闭查找  Esc",this::hideSearch);
    private final Button format = button("api-response-format","格式化 JSON",this::toggleFormat);
    private final Button hex = button("api-response-hex","HEX",this::toggleBytes);
    private final Button search = tool("api-response-find",WorkspaceIcon.SEARCH,"查找  Ctrl+F",this::find);
    private final CheckBox pointer = new CheckBox("JSON 指针");
    private final Button locate = button("api-response-locate","定位",this::locate);
    private java.util.function.Consumer<String> extract;
    private final Button extractField = button("api-response-extract","提取",() -> extract.accept(query.getText()));
    private final HBox searchBar = row(fill(query),pointer,count,previous,next,locate,extractField,close);
    private ApiJsonPreview pretty;
    private ApiHexPreview bytes;
    private volatile ResponseContent content;
    private int lastByte = -1;
    private int index, total, offset;
    private boolean located;

    ApiResponseViewer(OpsPage page, TabPane results, TextArea raw, TextArea headers,
                      TextArea snapshot, TextArea handoff) {
        this.raw = raw;
        this.results = results;
        this.page = page;
        this.body = new StackPane(raw);
        body.setMinSize(0,0);
        results.getTabs().getFirst().setContent(body);
        fields = List.of(raw,headers,snapshot,handoff);
        hex.setTooltip(new Tooltip());
        hex.setAccessibleText("切换字节与文本视图");
        searchBar.setId("api-response-search");
        count.setId("api-response-count");
        count.setMinWidth(Label.USE_PREF_SIZE);
        query.setAccessibleText("在当前响应页中查找");
        query.setTextFormatter(new TextFormatter<>(edit -> edit.getControlNewText().length() <= 512 ? edit : null));
        pointer.setId("api-response-pointer");
        pointer.setMinWidth(CheckBox.USE_PREF_SIZE);
        pointer.setTooltip(new Tooltip("按 JSON Pointer 定位字段，例如 /data/items/0/id"));
        pointer.selectedProperty().addListener((o,old,value) -> {
            located = false;
            refresh();
            if (searchBar.isVisible()) query.requestFocus();
        });
        query.textProperty().addListener((o,old,value) -> { located = false; refresh(); });
        searchBar.addEventFilter(KeyEvent.KEY_PRESSED,e -> {
            if (e.getCode() == KeyCode.ESCAPE) {
                hideSearch();
                if (inBytes()) bytes.focus();
                else if (formatted()) pretty.focus();
                else if (selected() >= 0) fields.get(selected()).requestFocus();
                e.consume();
            } else if (e.getCode() == KeyCode.ENTER && e.getTarget() == query) {
                if (byPointer()) locate();
                else move(e.isShiftDown() ? -1 : 1);
                e.consume();
            }
        });
        results.getSelectionModel().selectedIndexProperty().addListener((o,old,index) -> {
            if (index.intValue() < 0) return;
            if (bytes != null) hideSearch();
            tools();
            if (selected() < 0) { hideSearch(); return; }
            refresh();
        });
        for (TextArea current : fields) {
            current.textProperty().addListener((o,old,value) -> {
                if (!searchBar.isVisible() || selected() < 0 || inBytes() || current != fields.get(selected())) return;
                refresh();
                // TextInputControl.setText clears the selection after notifying text listeners.
                if (total > 0) javafx.application.Platform.runLater(() -> {
                    if (!page.closed() && searchBar.isVisible() && selected() >= 0 && !formatted()
                            && current == fields.get(selected()) && total > 0) select();
                });
            });
        }
        clear();
    }

    private static Button tool(String id, WorkspaceIcon icon, String description, Runnable action) {
        Button button = icon.on(button(id,"",action));
        button.setAccessibleText(description);
        button.setTooltip(new Tooltip(description));
        button.getStyleClass().add("api-icon-button");
        return button;
    }

    HBox searchBar() { return searchBar; }
    boolean inSearch(javafx.event.EventTarget target) {
        for (Node n = target instanceof Node node ? node : null; n != null; n = n.getParent()) {
            if (n == searchBar || n == bytes) return true;
        }
        return false;
    }
    Button search() { return search; }
    Button format() { return format; }
    Button hex() { return hex; }
    ResponseContent content() { return content; }

    private boolean inBytes() { return selected() == 0 && bytes != null; }

    private void tools() {
        show(format,selected()==0 && bytes == null);
        show(hex,selected()==0 && content != null && !content.binary());
        hex.setText(bytes == null ? "HEX" : "文本");
        hex.getTooltip().setText(bytes == null ? "查看十六进制与 ASCII 字节" : "查看响应文本");
        show(search,selected() >= 0 && (!inBytes() || content != null && content.length() > 0));
    }

    void display(ExchangeResult result, boolean stale) {
        clear();
        if (stale) {
            raw.setPromptText("目标或许可已变化，原响应不再显示");
            return;
        }
        raw.setPromptText(result.text().isEmpty() ? emptyBody(result) : "");
        raw.setWrapText(result.text().length() <= 16_384);
        raw.setText(result.text().replace("\r\n","\n").replace('\r','\n'));
        raw.positionCaret(0);
        content = result.content();
        boolean complete = result.state() == ExchangeResult.State.RESPONSE && result.bodyBytes() > 0
                && result.bodyBytes() <= JsonMessage.DISPLAY_BYTES && (content == null || !content.partial());
        format.setDisable(!complete);
        format.setTooltip(new Tooltip(complete ? "查看缩进排版，不改变响应原文" : "需完整的 JSON 响应，最多 256 KiB"));
        if (content != null && content.binary()) toggleBytes();
        else tools();
    }

    private static String emptyBody(ExchangeResult result) {
        if (!result.dispatched()) return "本次未发送";
        return switch (result.state()) {
            case METADATA, FORMAT -> "本次响应没有正文，可查看响应头";
            case HEADERS -> "响应头超出限额，未读取正文";
            case LIMIT -> "正文超出读取上限，未保留不完整内容";
            case ENCODING -> "无法显示此编码或压缩格式，请核对响应头";
            default -> result.httpStatus() == 0 ? "未收到响应正文" : "正文读取中断，未保留不完整内容";
        };
    }

    void clear() {
        hideSearch();
        content = null;
        original();
        raw.clear();
        raw.setPromptText("发送后在这里查看响应正文");
        format.setDisable(true);
        tools();
    }

    private void restoreText() {
        if (bytes == null) return;
        body.getChildren().remove(bytes);
        bytes.dispose();
        bytes = null;
        show(pretty == null ? raw : pretty.node(),true);
        tools();
    }

    void original() {
        restoreText();
        if (pretty == null) return;
        body.getChildren().remove(pretty.node());
        pretty.dispose();
        pretty = null;
        show(raw,true);
        format.setText("格式化 JSON");
        refresh();
    }

    private void toggleBytes() {
        if (content == null || page.closed()) return;
        hideSearch();
        if (bytes != null) { restoreText(); return; }
        bytes = new ApiHexPreview(page,content);
        show(pretty == null ? raw : pretty.node(),false);
        body.getChildren().add(bytes);
        tools();
    }

    private void toggleFormat() {
        if (format.isDisabled() || page.closed() || bytes != null) return;
        if (pretty != null) { original(); return; }
        try {
            var formatted = JsonMessage.format(raw.getText(),true);
            JsonMessage.utf8(formatted,JsonMessage.DISPLAY_BYTES);
            pretty = new ApiJsonPreview(formatted);
            show(raw,false);
            body.getChildren().add(pretty.node());
            format.setText("查看原文");
            refresh();
        } catch (IllegalArgumentException invalid) {
            page.warning("无法在 256 KiB 内排版完整 JSON，已保留原文。");
        }
    }

    boolean isBody(Node node) { return node == body; }

    String selectedBody() {
        if (bytes != null) return "";
        if (pretty != null) return pretty.selected();
        if (!raw.getSelectedText().isEmpty() && raw.getText().endsWith(JsonMessage.PREVIEW_SUFFIX)
                && raw.getSelection().getEnd() > raw.getLength()-JsonMessage.PREVIEW_SUFFIX.length()) {
            throw new IllegalArgumentException("请勿选择预览截断提示");
        }
        return raw.getSelectedText();
    }

    private int selected() {
        int index = results.getSelectionModel().getSelectedIndex();
        return index < fields.size() ? index : -1;
    }
    private boolean formatted() { return selected() == 0 && bytes == null && pretty != null; }
    private String text() { return formatted() ? pretty.text() : fields.get(selected()).getText(); }

    void onExtract(java.util.function.Consumer<String> action) { extract = action; }

    void locate(String field) {
        results.getSelectionModel().selectFirst();
        if (bytes!=null) toggleBytes();
        find();
        pointer.setSelected(true);
        query.setText(field);
        locate();
    }

    void find() {
        if (selected() < 0 || inBytes() && content.length()==0) return;
        show(searchBar,true);
        query.requestFocus();
        query.selectAll();
        refresh();
    }

    void hideSearch() {
        show(searchBar,false);
        pointer.setSelected(false);
        located = false;
        query.clear();
        index = total = offset = 0;
        lastByte = -1;
        count.setText("");
    }

    private boolean byPointer() {
        return selected() == 0 && bytes == null && !format.isDisable() && pointer.isSelected();
    }

    private void locate() {
        if (!byPointer() || page.closed() || query.getText().isEmpty()) return;
        located = true;
        try {
            var match = JsonValueLocator.locate(text(),query.getText());
            if (match.isPresent()) {
                var span = match.get();
                if (formatted()) pretty.select(span.start(),span.end());
                else raw.selectRange(span.end(),span.start());
                count.setText("已定位");
            } else count.setText("未找到");
        } catch (IllegalArgumentException invalid) {
            count.setText("指针无效");
        }
    }

    private void refresh() {
        if (!searchBar.isVisible() || selected() < 0) return;
        total = index = offset = 0;
        show(pointer,selected() == 0 && bytes == null && !format.isDisable());
        boolean path = byPointer();
        show(locate,path);
        show(extractField,path && extract!=null);
        show(previous,!path);
        show(next,!path);
        query.setPromptText(path ? "/data/items/0/id" : inBytes() ? "十六进制字节，如 00 FF 41，回车查找" : "在当前响应页查找");
        if (inBytes()) {
            lastByte = -1;
            count.setText("");
            next.setDisable(query.getText().isBlank());
            previous.setDisable(query.getText().isBlank());
            return;
        }
        if (path) {
            locate.setDisable(query.getText().isEmpty());
            extractField.setDisable(query.getText().isEmpty());
            if (formatted()) pretty.select(0,0);
            else raw.deselect();
            count.setText("");
            if (located) locate();
            return;
        }
        String value = text(), needle = query.getText();
        if (!needle.isEmpty()) {
            for (int pos = value.indexOf(needle); pos >= 0; pos = value.indexOf(needle,pos+needle.length())) {
                if (total == 0) offset = pos;
                total++;
            }
        }
        previous.setDisable(total < 2);
        next.setDisable(total < 2);
        if (total > 0) select();
        else {
            if (formatted()) pretty.select(0,0);
            else fields.get(selected()).deselect();
            count.setText(needle.isEmpty() ? "" : "未找到");
        }
    }

    private void move(int delta) {
        if (inBytes()) { findBytes(delta < 0); return; }
        if (selected() < 0 || total == 0 || query.getText().isEmpty()) return;
        String value = text(), needle = query.getText();
        index = Math.floorMod(index + delta,total);
        // Reuse the same non-overlapping match set even for repeated prefixes, e.g. aa in aaaaa.
        if (delta > 0 && index != 0) offset = value.indexOf(needle,offset+needle.length());
        else {
            offset = value.indexOf(needle);
            for (int i = 0; i < index && offset >= 0; i++) offset = value.indexOf(needle,offset+needle.length());
        }
        if (offset < 0) { refresh(); return; }
        select();
    }

    private void findBytes(boolean backwards) {
        if (page.closed() || page.busy() || query.getText().isBlank()) return;
        var view = bytes;
        var buffer = content.preview();
        String pattern = query.getText();
        int start = lastByte;
        String message = page.notice.getText();
        boolean warning = page.notice.getStyleClass().contains("ops-warning");
        page.calculate("正在查找字节…",() -> ApiByteMatch.find(buffer,pattern,start,backwards),match -> {
            if (warning) page.warning(message);
            else page.status(message);
            if (!inBytes() || bytes != view || !searchBar.isVisible() || !pattern.equals(query.getText())) return;
            lastByte = match.offset();
            count.setText(lastByte < 0 ? "未找到" : match.ordinal()+" / "+match.total());
            if (lastByte >= 0) view.reveal(lastByte,match.length());
        });
    }

    private void select() {
        count.setText((index+1)+" / "+total);
        int end = offset+query.getLength();
        if (formatted()) pretty.select(offset,end);
        else fields.get(selected()).selectRange(end,offset);
    }
}
