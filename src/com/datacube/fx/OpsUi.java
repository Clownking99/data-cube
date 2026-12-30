package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestMethod;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.DragEvent;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.*;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.StringConverter;
import java.nio.file.Path;
import java.util.function.Consumer;
import java.util.function.Function;

/** Small JavaFX building blocks shared by request editors and local tools. */
final class OpsUi {
    private OpsUi() {}

    static Button button(String id, String text, Runnable run) {
        var b = new Button(text);
        b.getStyleClass().add("ops-action");
        b.setId(id);
        b.setOnAction(e -> run.run());
        b.setMinWidth(Region.USE_PREF_SIZE);
        return b;
    }

    static Button primary(String id, String text, Runnable run) {
        var b = button(id,text,run);
        b.getStyleClass().remove("ops-action");
        b.getStyleClass().add("ops-primary");
        return b;
    }

    static Label label(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        label.setMinWidth(0);
        label.setMaxWidth(Double.MAX_VALUE);
        return label;
    }

    static Label title(String text) {
        var label = label(text);
        label.getStyleClass().add("ops-title");
        return label;
    }

    static Label hint(String text) {
        var label = label(text);
        label.getStyleClass().add("ops-hint");
        return label;
    }

    static TextField input(String id, String prompt) {
        var field = new TextField();
        field.setId(id);
        field.setPromptText(prompt);
        field.setMinWidth(36);
        field.setPrefColumnCount(12);
        return field;
    }

    static PasswordField secret(String id, String prompt) {
        var input = new PasswordField();
        input.setId(id);
        input.setPromptText(prompt);
        input.setMinWidth(40);
        return input;
    }

    static TextArea text(String id, String hint, int rows) {
        var area = new TextArea();
        area.setId(id);
        area.setPromptText(hint);
        area.setPrefRowCount(rows);
        area.setPrefColumnCount(24);
        area.setMinSize(0, 48);
        area.getStyleClass().add("ops-code");
        return area;
    }

    /** Keep file drops on the same reviewed path as the file picker. Plain text paste remains available. */
    static void fileInput(OpsPage page,TextArea area,int maxBytes,Consumer<Path> load) {
        area.addEventFilter(DragEvent.DRAG_OVER,e -> {
            var board=e.getDragboard();
            if (!board.hasFiles()) return;
            if (!page.busy() && !page.closed() && !area.isDisabled() && board.getFiles().size()==1) {
                e.acceptTransferModes(TransferMode.COPY);
            }
            e.consume();
        });
        area.addEventFilter(DragEvent.DRAG_DROPPED,e -> {
            var board=e.getDragboard();
            if (!board.hasFiles()) return;
            var files=board.getFiles();
            boolean accepted=!page.busy() && !page.closed() && !area.isDisabled() && files.size()==1;
            e.setDropCompleted(accepted);
            e.consume();
            if (accepted) page.attempt(() -> load.accept(files.getFirst().toPath()));
        });
        // JavaFX can silently remove control characters from a TextArea. Reject the edit before that happens.
        // The parser enforces the byte limit. This fast bound prevents rendering obviously oversized pastes.
        area.setTextFormatter(new TextFormatter<>(change -> {
            if (!change.isAdded()) return change;
            var added=change.getText();
            long size=(long)area.getLength()-change.getRangeEnd()+change.getRangeStart()+added.length();
            if (size>maxBytes || !editable(added)) {
                page.warning("未载入内容，输入过长或包含控制字符。请检查原文。");
                return null;
            }
            return change;
        }));
    }

    private static boolean editable(String text) {
        for (int i=0;i<text.length();i++) {
            char c=text.charAt(i);
            if (c=='\r' && i+1<text.length() && text.charAt(i+1)=='\n') continue;
            if (c!='\t' && c!='\n' && Character.isISOControl(c)) return false;
        }
        return true;
    }

    static TextArea view(String id, String hint, int rows) {
        var area = text(id,hint,rows);
        area.setEditable(false);
        area.setWrapText(true);
        return area;
    }

    static <T> ComboBox<T> choice(String id, T initial, T[] options, Function<T,String> display) {
        var box = new ComboBox<T>();
        box.setId(id);
        box.getItems().setAll(java.util.Arrays.asList(options));
        box.setConverter(new StringConverter<>() {
            @Override public String toString(T item) { return item == null ? "" : display.apply(item); }
            @Override public T fromString(String value) { throw new UnsupportedOperationException(); }
        });
        box.setValue(initial);
        box.setMaxWidth(Double.MAX_VALUE);
        return box;
    }

    static void styleMethod(ComboBox<String> method) {
        method.getStyleClass().add("api-verb");
        method.setPrefWidth(128);
        method.setMinWidth(122);
        method.setMaxWidth(132);
        var get = javafx.css.PseudoClass.getPseudoClass("get");
        var write = javafx.css.PseudoClass.getPseudoClass("write");
        java.util.function.Consumer<String> style = value -> {
            var action = RequestMethod.parse(value);
            method.pseudoClassStateChanged(get,action.metadata() || action == RequestMethod.GET);
            method.pseudoClassStateChanged(write,action.requiresWrite());
        };
        style.accept(method.getValue());
        method.valueProperty().addListener((o,before,value) -> style.accept(value));
    }

    static HBox row(Node... nodes) {
        var box = new HBox(8,nodes);
        box.setAlignment(Pos.CENTER_LEFT);
        box.setMinWidth(0);
        return box;
    }

    static FlowPane wrap(Node... nodes) {
        var pane = new FlowPane(8,6,nodes);
        pane.setAlignment(Pos.CENTER_LEFT);
        pane.setMinWidth(0);
        pane.setPrefWrapLength(460);
        return pane;
    }

    static VBox column(Node... nodes) {
        var box = new VBox(8,nodes);
        box.setMinSize(0,0);
        box.setPadding(new Insets(10));
        return box;
    }

    /** Keep unused form controls out of the scene graph until needed. Hidden controls still get skins and CSS. */
    static VBox deferHiddenFields(VBox group) {
        if (group.isVisible()) return group;
        var fields = java.util.List.copyOf(group.getChildren());
        group.getChildren().clear();
        group.visibleProperty().addListener(new javafx.beans.value.ChangeListener<Boolean>() {
            @Override public void changed(javafx.beans.value.ObservableValue<? extends Boolean> visible,
                                          Boolean previous, Boolean current) {
                if (current) {
                    visible.removeListener(this);
                    group.getChildren().setAll(fields);
                }
            }
        });
        return group;
    }

    static <T extends Node> T fill(T node) {
        HBox.setHgrow(node, Priority.ALWAYS);
        VBox.setVgrow(node, Priority.ALWAYS);
        return node;
    }

    static HBox field(String caption, Node value) {
        var label = label(caption);
        label.setLabelFor(value);
        label.setMinWidth(90);
        label.setPrefWidth(90);
        label.setMaxWidth(90);
        return row(label,fill(value));
    }

    static ScrollPane scroll(Node node) {
        var pane = new ScrollPane(node);
        pane.setFitToWidth(true);
        pane.setMinSize(0,0);
        pane.setPrefViewportWidth(380);
        pane.setPrefViewportHeight(260);
        return pane;
    }

    static Tab tab(String label, Node content) {
        var tab = new Tab(label, content);
        tab.setClosable(false);
        return tab;
    }

    static TabPane tabs(String id, Tab... tabs) {
        var pane = new TabPane(tabs);
        pane.setId(id);
        pane.setMinSize(0,0);
        return pane;
    }

    static SplitPane split(Orientation orientation, double position, Node... nodes) {
        var pane = new SplitPane(nodes);
        pane.setOrientation(orientation);
        pane.setDividerPositions(position);
        pane.setMinSize(0,0);
        return pane;
    }

    static Window owner(Node node) {
        return node.getScene() == null ? null : node.getScene().getWindow();
    }

    static boolean confirm(Node page, String heading, Node content, String action) {
        return confirm(page, heading, content, action, null, 540);
    }

    static boolean confirm(Node page, String heading, Node content, String action,
                           javafx.beans.value.ObservableBooleanValue disabled, double width) {
        var dialog = new Dialog<ButtonType>();
        if (owner(page) != null) dialog.initOwner(owner(page));
        dialog.setTitle("DataCube · " + heading);
        dialog.setHeaderText(heading);
        dialog.setResizable(true);
        var yes = new ButtonType(action, ButtonBar.ButtonData.OK_DONE);
        var panel = dialog.getDialogPane();
        panel.setContent(content);
        panel.setPrefWidth(Math.min(width,javafx.stage.Screen.getPrimary().getVisualBounds().getWidth() - 60));
        panel.getButtonTypes().setAll(ButtonType.CANCEL,yes);
        Button ok = (Button) panel.lookupButton(yes);
        if (disabled != null) ok.disableProperty().bind(disabled);
        ok.setDefaultButton(false);
        ok.setId("ops-confirm");
        ((Button)panel.lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
        return dialog.showAndWait().filter(yes::equals).isPresent();
    }

    static boolean confirm(Node page, String heading, String info, String action) {
        var content = column(label(info));
        return confirm(page,heading,info.length() > 400 ? scroll(content) : content,action);
    }

    static Path choose(Node page, String caption, String defaultName) {
        var picker = new FileChooser();
        picker.setTitle(caption);
        if (defaultName != null) picker.setInitialFileName(defaultName);
        var file = defaultName == null ? picker.showOpenDialog(owner(page)) : picker.showSaveDialog(owner(page));
        return file == null ? null : file.toPath();
    }

    static void show(Node target, boolean visible) {
        target.setManaged(visible);
        target.setVisible(visible);
    }
}
