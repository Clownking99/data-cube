package com.datacube.fx;

import com.datacube.httpdebug.protocol.UploadBody;
import com.datacube.httpdebug.protocol.UploadFile;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Ordered multipart parts. Repeated names and enabled empty values are intentional. */
final class ApiMultipartEditor extends ApiUploadEditor {
    private enum Kind { TEXT, JSON, FILE }
    private final List<Entry> parts = new ArrayList<>();
    private final VBox rows = new VBox(5);
    private final Button field = WorkspaceIcon.PLUS.on(button("api-part-add","添加字段",() -> {
        var added = new Entry(null);
        append(added);
        edited();
        added.key.requestFocus();
    }));
    private final Button files = WorkspaceIcon.FOLDER.on(button("api-part-files","添加文件…",
            () -> chooseFiles(true,this::attach)));
    private String boundary = UploadBody.newBoundary();

    ApiMultipartEditor(OpsPage page, Runnable changed) {
        super(page,changed,"api-multipart-editor");
        rows.setMinWidth(0);
        rows.setPadding(new Insets(2,5,2,2));
        setContent(rows);
        append(new Entry(null));
        refresh();
    }

    @Override List<Node> actions() { return List.of(field,files); }

    /** Local hints only. Never invoke an OS MIME detector or load a file to determine its type. */
    private static String suggestedType(UploadFile file) {
        if (file==null) return UploadBody.OCTET_STREAM;
        String name = file.fileName();
        int dot = name.lastIndexOf('.');
        if (dot<=0) return UploadBody.OCTET_STREAM;
        return switch (name.substring(dot+1).toLowerCase(java.util.Locale.ROOT)) {
            case "txt","log" -> "text/plain";
            case "csv" -> "text/csv";
            case "json" -> "application/json";
            case "xml" -> "application/xml";
            case "png" -> "image/png";
            case "jpg","jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "pdf" -> "application/pdf";
            case "zip" -> "application/zip";
            case "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            default -> UploadBody.OCTET_STREAM;
        };
    }

    private int availableFiles() {
        return UploadBody.MAX_FILES-(int)parts.stream().filter(p -> p.selected!=null).count();
    }

    private void append(Entry entry) {
        parts.add(entry);
        rows.getChildren().add(entry.line);
        setVvalue(1);
    }

    @Override void attach(List<Path> paths) {
        int room = Math.min(availableFiles(),UploadBody.MAX_PARTS-parts.size());
        load(paths,room,batch -> batch.forEach(file -> append(new Entry(file))));
    }

    private void move(Entry item, int step) {
        int i = parts.indexOf(item);
        if (i<0 || i+step<0 || i+step>=parts.size()) return;
        Collections.swap(parts,i,i+step);
        rows.getChildren().remove(i);
        rows.getChildren().add(i+step,item.line);
        edited();
        item.key.requestFocus();
    }

    private void remove(Entry item) {
        parts.remove(item);
        rows.getChildren().remove(item.line);
        if (parts.isEmpty()) append(new Entry(null));
        edited();
    }

    @Override UploadBody upload() {
        var included = parts.stream().filter(Entry::included).map(Entry::part).toList();
        return UploadBody.multipart(included,boundary);
    }

    @Override void refresh() {
        int count = 0, attached = 0;
        long bytes = 0;
        for (int i=0;i<parts.size();i++) {
            Entry p = parts.get(i);
            p.up.setDisable(i==0);
            p.down.setDisable(i==parts.size()-1);
            if (!p.included()) continue;
            count++;
            if (p.kind.getValue()==Kind.FILE && p.selected!=null) {
                attached++;
                bytes += p.selected.length();
            }
        }
        field.setDisable(parts.size()>=UploadBody.MAX_PARTS);
        files.setDisable(field.isDisable() || availableFiles()==0);
        facts.setText("multipart/form-data  ·  "+count+" 个字段  ·  "+attached+" 个文件"
                +(attached>0 ? "（"+bytes+" 字节）" : "  ·  可拖入多个文件")+"  ·  正文上限 16 MiB");
    }

    @Override boolean reset() {
        boolean data = parts.stream().anyMatch(p -> p.selected!=null || !p.key.getText().isEmpty() || !p.value.getText().isEmpty());
        invalidate();
        boundary = UploadBody.newBoundary();
        parts.clear();
        rows.getChildren().clear();
        append(new Entry(null));
        refresh();
        return data;
    }

    private final class Entry {
        private UploadFile selected;
        private final CheckBox enabled = new CheckBox();
        private final TextField key = input(null,"字段名");
        private final ComboBox<Kind> kind = choice(null,Kind.TEXT,Kind.values(),k -> switch (k) {
            case TEXT -> "文本";
            case JSON -> "JSON";
            case FILE -> "文件";
        });
        private final TextArea value = text(null,"值",1);
        private final TextField filename = input(null,"发送文件名");
        private final TextField media = input(null,UploadBody.OCTET_STREAM);
        private final Button select = WorkspaceIcon.FOLDER.on(button(null,"选择文件…",() ->
                chooseFiles(false,paths -> load(paths,selected!=null ? 1 : Math.min(1,availableFiles()),
                        batch -> replace(batch.getFirst())))));
        private final Button up = action(WorkspaceIcon.UP,"上移","up",() -> move(this,-1));
        private final Button down = action(WorkspaceIcon.DOWN,"下移","down",() -> move(this,1));
        private final Button delete = action(WorkspaceIcon.CLEAR,"移除","remove",() -> remove(this));
        private final HBox details = row(hint("发送名"),fill(filename),hint("类型"),fill(media));
        private final VBox line;

        Entry(UploadFile initial) {
            enabled.setSelected(true);
            media.setText(UploadBody.OCTET_STREAM);
            key.setPrefColumnCount(8);
            key.setMaxWidth(220);
            kind.setMinWidth(90);
            kind.setPrefWidth(90);
            kind.setMaxWidth(96);
            value.setMinHeight(31);
            value.setPrefColumnCount(16);
            select.setMinWidth(76);
            select.setMaxWidth(Double.MAX_VALUE);
            select.setPrefWidth(210);
            select.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
            details.setPadding(new Insets(0,0,0,28));
            var controls = row(up,down,delete);
            controls.setSpacing(2);
            line = new VBox(4,row(enabled,fill(key),kind,fill(value),fill(select),controls),details);
            line.getStyleClass().add("api-part-row");
            decorate(enabled,"enabled","启用字段");
            decorate(key,"key","表单字段名");
            decorate(kind,"kind","字段类型");
            decorate(value,"value","字段值");
            decorate(filename,"filename","发送文件名");
            decorate(media,"media","文件媒体类型");
            decorate(select,"choose","选择或更换文件");
            if (initial!=null) {
                key.setText("file");
                kind.setValue(Kind.FILE);
                replace(initial);
            }
            for (var node : List.of(key,kind,value,select,details)) {
                node.disableProperty().bind(enabled.selectedProperty().not());
            }
            showType();
            enabled.selectedProperty().addListener((o,a,b) -> edited());
            kind.valueProperty().addListener((o,a,b) -> { showType(); edited(); });
            for (var control : List.of(key,filename,media)) control.textProperty().addListener((o,a,b) -> edited());
            value.textProperty().addListener((o,a,b) -> { sizeValue(); edited(); });
        }

        private void decorate(Node node,String type,String text) {
            node.setAccessibleText(text);
            node.getStyleClass().add("api-part-"+type);
        }

        private Button action(WorkspaceIcon icon,String text,String type,Runnable run) {
            var button = icon.on(button(null,"",run));
            decorate(button,type,text+"此字段");
            button.setTooltip(new Tooltip(text));
            button.getStyleClass().add("api-part-action");
            return button;
        }

        private void replace(UploadFile file) {
            if (media.getText().equals(suggestedType(selected))) media.setText(suggestedType(file));
            selected = file;
            filename.setText(file.fileName());
            select.setText(file.fileName()+"  ·  "+file.length()+" 字节");
            select.setTooltip(new Tooltip(select.getText()+"\nSHA-256  "+file.digest()+"\n点击更换"));
        }

        private void sizeValue() {
            int lines = kind.getValue()==Kind.JSON ? 2 : 1;
            if (value.getText().contains("\n")) lines = 3;
            value.setPrefRowCount(lines);
            value.setPrefHeight(32+20*(lines-1));
        }

        private void showType() {
            boolean file = kind.getValue()==Kind.FILE;
            show(details,file);
            show(select,file);
            show(value,!file);
            value.setPromptText(kind.getValue()==Kind.JSON ? "JSON 原文" : "值");
            sizeValue();
        }

        private boolean included() {
            return enabled.isSelected() && (kind.getValue()!=Kind.TEXT || !key.getText().isEmpty() || !value.getText().isEmpty());
        }

        private UploadBody.Part part() {
            return switch (kind.getValue()) {
                case TEXT -> UploadBody.Part.text(key.getText(),value.getText());
                case JSON -> UploadBody.Part.json(key.getText(),value.getText());
                case FILE -> UploadBody.Part.file(key.getText(),selected,filename.getText(),media.getText());
            };
        }
    }
}
