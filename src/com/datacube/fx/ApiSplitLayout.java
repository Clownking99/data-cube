package com.datacube.fx;

import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tooltip;

import static com.datacube.fx.OpsUi.*;

/** Retain both views and the divider position for each axis while focusing either pane. */
final class ApiSplitLayout {
    private static final int MIN_COLUMNS_WIDTH = 880;
    private final Node request, response;
    private Node hidden;
    private final SplitPane split;
    private final Button toggle = button("api-layout","",this::change);
    private final Button edit = button("api-request-expand","",() -> focus(true));
    private final Button read = button("api-response-expand","",() -> focus(false));
    private boolean columnsRequested;
    private double rows = .55, columns = .5;

    ApiSplitLayout(Node request, Node response) {
        this.request = request;
        this.response = response;
        split = split(Orientation.VERTICAL,rows,request,response);
        split.setId("api-split");
        split.widthProperty().addListener((o,before,value) -> update());
        toggle.setTooltip(new Tooltip());
        toggle.setMinWidth(32);
        for (var button : new Button[]{edit,read}) {
            button.getStyleClass().add("api-icon-button");
            button.setTooltip(new Tooltip());
        }
        describeFocus();
        update();
    }

    private void describeFocus() {
        describe(edit,hidden == response,"展开请求");
        describe(read,hidden == request,"展开响应");
        show(edit,hidden != request);
    }

    private static void describe(Button action, boolean restore, String label) {
        (restore ? WorkspaceIcon.RESTORE : WorkspaceIcon.EXPAND).on(action);
        String hint = restore ? "还原请求与响应" : label;
        action.getTooltip().setText(hint);
        action.setAccessibleText(hint);
    }

    private void focus(boolean editing) {
        if (hidden != null) { restore(); return; }
        rememberDivider();
        hidden = editing ? response : request;
        split.getItems().remove(hidden);
        describeFocus();
        update();
    }

    boolean requestOnly() { return hidden == response; }

    void showRequest() { if (hidden == request) restore(); }

    void showResponse() { if (requestOnly()) restore(); }

    void focusEvents() {
        showResponse();
        if (hidden==null && split.getOrientation()==Orientation.VERTICAL) focus(false);
    }

    void requireResponse(boolean required) {
        if (required) showResponse();
        edit.setDisable(required);
    }

    void restore() {
        if (hidden == null) return;
        if (hidden == request) split.getItems().addFirst(request);
        else split.getItems().addLast(response);
        hidden = null;
        split.setDividerPositions(split.getOrientation() == Orientation.HORIZONTAL ? columns : rows);
        describeFocus();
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
        boolean expanded = hidden != null;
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
        var hint = expanded ? "还原请求与响应后可切换布局" : !wide ? "加宽窗口或收起侧栏后可左右排列"
                : horizontal ? "上下排列请求和响应" : "左右排列请求和响应";
        toggle.setAccessibleText(hint);
        toggle.getTooltip().setText(hint);
    }

    Button toggle() { return toggle; }
    Button expandRequest() { return edit; }
    Button expandResponse() { return read; }
    SplitPane pane() { return split; }
}
