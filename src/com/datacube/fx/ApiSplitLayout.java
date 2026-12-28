package com.datacube.fx;

import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tooltip;

import static com.datacube.fx.OpsUi.*;

/** Retain the same views and a divider position for each axis, including while reading a response alone. */
final class ApiSplitLayout {
    private static final int MIN_COLUMNS_WIDTH = 880;
    private final Node request;
    private final SplitPane split;
    private final Button toggle = button("api-layout","",this::change);
    private final Button expand = button("api-response-expand","",this::expandOrRestore);
    private boolean columnsRequested, expanded;
    private double rows = .55, columns = .5;

    ApiSplitLayout(Node request, Node response) {
        this.request = request;
        split = split(Orientation.VERTICAL,rows,request,response);
        split.setId("api-split");
        split.widthProperty().addListener((o,before,value) -> update());
        toggle.setTooltip(new Tooltip());
        toggle.setMinWidth(32);
        expand.setTooltip(new Tooltip());
        expand.getStyleClass().add("api-icon-button");
        describeExpand();
        update();
    }

    private void describeExpand() {
        (expanded ? WorkspaceIcon.RESTORE : WorkspaceIcon.EXPAND).on(expand);
        String hint = expanded ? "还原请求与响应" : "展开响应";
        expand.getTooltip().setText(hint);
        expand.setAccessibleText(hint);
    }

    private void expandOrRestore() {
        if (expanded) { restore(); return; }
        rememberDivider();
        expanded = true;
        split.getItems().remove(request);
        describeExpand();
        update();
    }

    void restore() {
        if (!expanded) return;
        expanded = false;
        split.getItems().addFirst(request);
        split.setDividerPositions(split.getOrientation() == Orientation.HORIZONTAL ? columns : rows);
        describeExpand();
        update();
    }

    private void rememberDivider() {
        double fraction = split.getDividerPositions()[0];
        if (split.getOrientation() == Orientation.HORIZONTAL) columns = fraction;
        else rows = fraction;
    }

    private void change() {
        columnsRequested = !columnsRequested;
        update();
    }

    private void update() {
        boolean wide = split.getWidth() >= MIN_COLUMNS_WIDTH;
        boolean horizontal = columnsRequested && wide;
        boolean changed = horizontal != (split.getOrientation() == Orientation.HORIZONTAL);
        if (changed && !expanded) {
            rememberDivider();
            split.setOrientation(horizontal ? Orientation.HORIZONTAL : Orientation.VERTICAL);
            split.setDividerPositions(horizontal ? columns : rows);
        }
        if ((changed && !expanded) || toggle.getGraphic() == null) {
            (horizontal ? WorkspaceIcon.ROWS : WorkspaceIcon.COLUMNS).on(toggle);
        }
        toggle.setDisable(expanded || !wide);
        var hint = expanded ? "还原响应后可切换布局" : !wide ? "加宽窗口或收起侧栏后可左右排列"
                : horizontal ? "上下排列请求和响应" : "左右排列请求和响应";
        toggle.setAccessibleText(hint);
        toggle.getTooltip().setText(hint);
    }

    Button toggle() { return toggle; }
    Button expand() { return expand; }
    SplitPane pane() { return split; }
}
