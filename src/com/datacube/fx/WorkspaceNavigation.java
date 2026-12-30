package com.datacube.fx;

import javafx.beans.value.ChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.HashMap;
import java.util.Map;

import static com.datacube.fx.OpsUi.*;

/** Keeps the resource pane in step with the selected document, without changing its bindings. */
final class WorkspaceNavigation {
    private static final PseudoClass CURRENT = PseudoClass.getPseudoClass("current");
    private final ToggleGroup group = new ToggleGroup();
    private final ToggleButton database = module("ops-data-tab","数据库",WorkspaceIcon.DATABASE);
    private final ToggleButton api = module("ops-api-tab","API 调试",WorkspaceIcon.API);
    private final ToggleButton tools = module("ops-tools-tab","工具箱",WorkspaceIcon.TOOLS);
    private final Map<String,Button> links = new HashMap<>();
    private final ChangeListener<Number> onTool = (o,old,index) -> markUtility(index.intValue());
    private TabPane utility;
    private Runnable reveal = () -> {};

    WorkspaceNavigation() {
        group.selectedToggleProperty().addListener((o,previous,next) -> {
            if (next == null && previous != null) previous.setSelected(true);
        });
        database.setSelected(true);
    }

    private ToggleButton module(String id, String text, WorkspaceIcon icon) {
        var control = icon.on(new ToggleButton(text));
        control.setId(id);
        control.setToggleGroup(group);
        control.setMinWidth(Region.USE_PREF_SIZE);
        control.setOnAction(e -> reveal.run());
        return control;
    }

    Node modules() {
        var bar = new HBox(3,database,api,tools);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.getStyleClass().add("ops-navigation");
        return bar;
    }

    void onReveal(Runnable action) { reveal = action; }
    void data() { database.setSelected(true); }
    void requests() { api.setSelected(true); }
    void tools() { tools.setSelected(true); }

    void forDatabase(Node... nodes) { for (Node node : nodes) follow(node,database); }
    void forRequests(Node... nodes) { for (Node node : nodes) follow(node,api); }

    private static void follow(Node node, ToggleButton module) {
        node.visibleProperty().bind(module.selectedProperty());
        node.managedProperty().bind(node.visibleProperty());
    }

    Button link(String id, String text, WorkspaceIcon icon, Runnable action) {
        var link = icon.on(button(id,text,action));
        link.getStyleClass().add("workspace-link");
        link.setAlignment(Pos.CENTER_LEFT);
        link.setMaxWidth(Double.MAX_VALUE);
        links.put(id,link);
        return link;
    }

    private void highlight(String id) {
        links.forEach((name,node) -> node.pseudoClassStateChanged(CURRENT,name.equals(id)));
    }

    private void markUtility(int index) {
        highlight(switch(index) {
            case 0 -> "ops-json";
            case 1 -> "ops-time";
            case 2 -> "ops-logs";
            default -> "";
        });
    }

    private void select(Tab selected) {
        if (utility != null) {
            utility.getSelectionModel().selectedIndexProperty().removeListener(onTool);
            utility = null;
        }
        highlight("");
        if (selected == null) return;
        Node content = selected.getContent();
        if (!(content instanceof OpsPage)) {
            data();
        } else if (content instanceof ApiImportPane) {
            requests();
            highlight("ops-import-requests");
        } else if (content instanceof ApiWsdlPane || content instanceof ApiCollectionPane || content instanceof ApiScenarioPane) {
            requests();
            highlight(content instanceof ApiWsdlPane?"ops-wsdl":"ops-scenarios");
        } else if (content instanceof ApiSocketPane || content instanceof ApiRequestPane || content instanceof ApiLibraryPane
                || content instanceof ApiBundlePane || content instanceof ApiExportPane || content instanceof ApiCurlPane || content instanceof OpsHistoryPane) {
            requests();
        } else {
            tools();
            if (content instanceof ApiOfflinePane) highlight("ops-sign");
            if (content instanceof OpsHandoffPane) highlight("ops-receive");
            if (content instanceof OpsReleasePane) highlight("ops-acceptance");
            if (content instanceof OpsUtilitiesPane page && page.getCenter() instanceof TabPane subTabs) {
                utility = subTabs;
                markUtility(subTabs.getSelectionModel().getSelectedIndex());
                subTabs.getSelectionModel().selectedIndexProperty().addListener(onTool);
            }
        }
    }

    Node sidebar(TabPane tabs, Node tree, Node requests, Node utilities, Runnable firstRequest) {
        forDatabase(tree);
        forRequests(requests);
        follow(utilities,tools);
        var pane = new StackPane(tree,requests,utilities);
        pane.setId("ops-sidebar");
        pane.setMinSize(194,0);
        pane.setPrefWidth(254);
        pane.setMaxWidth(480);
        api.setOnAction(e -> {
            reveal.run();
            firstRequest.run();
        });
        tabs.getSelectionModel().selectedItemProperty().addListener((o,previous,next) -> select(next));
        select(tabs.getSelectionModel().getSelectedItem());
        return pane;
    }
}
