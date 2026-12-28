package com.datacube.fx;

import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tooltip;

import static com.datacube.fx.OpsUi.*;

/** The same controls stay mounted across rotation and resize. Each axis keeps its own divider. */
final class ApiSplitLayout {
    private static final int MIN_COLUMNS_WIDTH = 880;
    private final SplitPane split;
    private final Button toggle = button("api-layout","",this::change);
    private boolean columnsRequested;
    private double rows = .55, columns = .5;

    ApiSplitLayout(Node request, Node response) {
        split = split(Orientation.VERTICAL,rows,request,response);
        split.setId("api-split");
        split.widthProperty().addListener((o,before,value) -> update());
        toggle.setTooltip(new Tooltip());
        toggle.setMinWidth(32);
        update();
    }

    private void change() {
        columnsRequested = !columnsRequested;
        update();
    }

    private void update() {
        boolean wide = split.getWidth() >= MIN_COLUMNS_WIDTH;
        boolean horizontal = columnsRequested && wide;
        boolean changed = horizontal != (split.getOrientation() == Orientation.HORIZONTAL);
        if (changed) {
            double fraction = split.getDividerPositions()[0];
            if (horizontal) rows = fraction;
            else columns = fraction;
            split.setOrientation(horizontal ? Orientation.HORIZONTAL : Orientation.VERTICAL);
            split.setDividerPositions(horizontal ? columns : rows);
        }
        if (changed || toggle.getGraphic() == null) {
            (horizontal ? WorkspaceIcon.ROWS : WorkspaceIcon.COLUMNS).on(toggle);
        }
        toggle.setDisable(!wide);
        var hint = !wide ? "加宽窗口或收起侧栏后可左右排列" : horizontal ? "上下排列请求和响应" : "左右排列请求和响应";
        toggle.setAccessibleText(hint);
        toggle.getTooltip().setText(hint);
    }

    Button toggle() { return toggle; }
    SplitPane pane() { return split; }
}
