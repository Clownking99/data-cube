package com.datacube.fx;

import com.datacube.httpdebug.workspace.ApiTemplate;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.StackPane;

import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.datacube.fx.ApiTemplateDirectory.*;
import static com.datacube.fx.OpsUi.*;

/** System / local module / interface / version. Opening a branch never opens a request. */
final class ApiTemplateBrowser {
    private record Item(String label, Entry entry) {}
    private final TreeView<Item> tree = new TreeView<>();
    private final Set<String> collapsed = new HashSet<>();
    private final TextField filter = search("ops-template-filter");
    private final ComboBox<Mode> scope = scope("ops-template-scope");
    private final Label count = hint("");
    private final Label empty = hint("");
    private final Label problem = hint("");
    private final Consumer<ApiTemplate> open;
    private final MenuButton recentMenu = new MenuButton("最近模板");
    private final Button browse;
    private ApiTemplateDirectory directory = ApiTemplateDirectory.EMPTY;

    ApiTemplateBrowser(Consumer<ApiTemplate> open, Runnable showRecent) {
        this.open = open;
        browse = button("start-browse-recent","最近模板",showRecent);
        recentMenu.setId("start-recent-templates");
        show(recentMenu,false);
        filter.textProperty().addListener((o,a,b) -> render());
        scope.valueProperty().addListener((o,a,b) -> render());
        filter.setOnAction(event -> {
            var rows = directory.find(scope.getValue(),filter.getText());
            if (rows.size() == 1) open.accept(rows.getFirst().template());
            else tree.requestFocus();
        });
        tree.setId("ops-templates");
        tree.setShowRoot(false);
        tree.setMinSize(0,30);
        tree.setCellFactory(view -> new TreeCell<>() {
            {
                setOnMouseClicked(event -> {
                    if (!isEmpty() && event.getButton() == MouseButton.PRIMARY && event.getClickCount() == 2) {
                        activate(getItem());
                    }
                });
            }
            @Override protected void updateItem(Item item,boolean empty) {
                super.updateItem(item,empty);
                setText(empty || item == null ? null : item.label());
                Entry entry = empty || item == null ? null : item.entry();
                setGraphic(entry == null ? null : method(entry.template().method()));
                setAccessibleText(entry == null ? getText() : entry.details());
                setTooltip(empty || item == null ? null : new Tooltip(item.entry() == null ? item.label() : item.entry().details()));
            }
        });
        tree.setOnKeyPressed(event -> {
            var item = tree.getSelectionModel().getSelectedItem();
            if (event.getCode() == KeyCode.ENTER && item != null) {
                if (item.getValue().entry() == null) item.setExpanded(!item.isExpanded());
                else activate(item.getValue());
                event.consume();
            }
        });
        problem.getStyleClass().add("ops-warning");
        show(problem,false);
        count.setId("ops-template-count");
        empty.setMouseTransparent(true);
    }

    private void activate(Item item) {
        if (item != null && item.entry() != null) open.accept(item.entry().template());
    }

    static Label method(String method) {
        var verb = new Label(method);
        verb.getStyleClass().addAll("api-method-label","GET".equals(method) ? "method-get" : "method-post");
        verb.setMinWidth(Label.USE_PREF_SIZE);
        return verb;
    }

    static TextField search(String id) {
        var field = input(id,"查名称、模块、路径…");
        field.setTooltip(new Tooltip("空格分隔多个条件，可查方法、字段名、影响、版本和指纹。Esc 清空"));
        field.setTextFormatter(new TextFormatter<>(c -> c.getControlNewText().length() <= 192 ? c : null));
        field.setOnKeyPressed(event -> {
            if (event.getCode() == KeyCode.ESCAPE && !field.getText().isEmpty()) {
                field.clear();
                event.consume();
            }
        });
        return field;
    }

    static ComboBox<Mode> scope(String id) {
        var box = choice(id,Mode.ALL,Mode.values(),Object::toString);
        box.setMinWidth(75);
        box.setPrefWidth(88);
        return box;
    }

    Node start() {
        WorkspaceIcon.HISTORY.on(browse);
        WorkspaceIcon.HISTORY.on(recentMenu);
        browse.getStyleClass().add("workspace-link");
        recentMenu.getStyleClass().add("workspace-link");
        var actions = new StackPane(browse,recentMenu);
        actions.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        return actions;
    }

    Node node() {
        var table = new StackPane(tree,empty);
        table.setMinSize(0,30);
        return new javafx.scene.layout.VBox(6,filter,row(scope,fill(count)),problem,fill(table));
    }

    void refresh(ApiTemplateDirectory directory) {
        if (this.directory == directory) return;
        this.directory = directory;
        problem.setText(directory.warning);
        show(problem,!directory.warning.isEmpty());
        recentMenu.getItems().clear();
        for (var entry : directory.recent()) {
            var item = new MenuItem(entry.mark()+entry.template().label());
            item.setOnAction(e -> open.accept(entry.template()));
            recentMenu.getItems().add(item);
        }
        show(recentMenu,!directory.recent().isEmpty());
        show(browse,directory.recent().isEmpty());
        render();
    }

    private void render() {
        var was = tree.getSelectionModel().getSelectedItem();
        var selected = was == null || was.getValue() == null ? null : was.getValue().entry();
        TreeItem<Item> restore = null;
        var root = new TreeItem<Item>();
        var folders = new LinkedHashMap<String,TreeItem<Item>>();
        Mode mode = scope.getValue();
        var rows = directory.find(mode,filter.getText());
        var versions = rows.stream().collect(Collectors.groupingBy(Entry::family,Collectors.counting()));
        for (var row : rows) {
            var t = row.template();
            var parent = root;
            String text = row.mark()+t.name()+"  v"+t.version();
            if (mode == Mode.RECENT) {
                text += "  ·  "+t.group();
            } else {
                String key = t.group();
                parent = folder(folders,parent,key,t.group());
                if (!row.module().isEmpty()) for (String part : row.module().split("/")) {
                    key += "/"+part;
                    parent = folder(folders,parent,key,part);
                }
                if (versions.get(row.family()) > 1) {
                    parent = folder(folders,parent,key+"#"+t.name(),t.name());
                    text = row.mark()+"v"+t.version();
                }
            }
            var leaf = new TreeItem<>(new Item(text,row));
            parent.getChildren().add(leaf);
            if (selected != null && selected.id().equals(row.id())) restore = leaf;
        }
        tree.setRoot(root);
        if (restore != null && tree.getRow(restore) >= 0) tree.getSelectionModel().select(restore);
        count.setText(rows.size()+" / "+directory.size()+" 项");
        empty.setText(directory.empty(mode,filter.getText()));
        show(empty,rows.isEmpty());
    }

    private TreeItem<Item> folder(Map<String,TreeItem<Item>> folders, TreeItem<Item> parent,
                                  String key, String name) {
        return folders.computeIfAbsent(key,ignored -> {
            var branch = new TreeItem<>(new Item(name,null));
            branch.setExpanded(!filter.getText().isBlank() || !collapsed.contains(key));
            branch.expandedProperty().addListener((o,a,expanded) -> {
                if (!filter.getText().isBlank()) return;
                if (expanded) collapsed.remove(key); else collapsed.add(key);
            });
            parent.getChildren().add(branch);
            return branch;
        });
    }
}
