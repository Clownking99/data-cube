package com.datacube.fx;

import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Region;

/** Keep the HTTP outcome readable when a narrow split also needs reconciliation or download actions. */
final class ApiResponseBar extends Region {
    private final Label summary;
    private final FlowPane actions = new FlowPane(6,4);

    ApiResponseBar(Label summary, Button... tools) {
        this.summary = summary;
        setId("api-response-status");
        setMinWidth(0);
        actions.setAlignment(Pos.CENTER_RIGHT);
        actions.getChildren().addAll(tools);
        getChildren().addAll(summary,actions);
    }

    void add(Button tool) { actions.getChildren().add(tool); }

    @Override public Orientation getContentBias() { return Orientation.HORIZONTAL; }
    @Override protected double computePrefHeight(double width) { return arrange(width,false); }
    @Override protected double computeMinHeight(double width) { return computePrefHeight(width); }
    @Override protected void layoutChildren() { arrange(getWidth(),true); }

    private double arrange(double width, boolean layout) {
        double left = snappedLeftInset(), top = snappedTopInset();
        double natural = 0;
        for (var tool : actions.getChildren()) if (tool.isManaged()) {
            if (natural > 0) natural += actions.getHgap();
            natural += snapSizeX(tool.prefWidth(-1));
        }
        double area = width < 0 ? summary.prefWidth(-1)+natural+8 : Math.max(1,width-left-snappedRightInset());
        boolean stacked = area-natural-8 < Math.min(summary.prefWidth(-1),280);
        double textWidth = stacked ? area : area-natural-8;
        double textHeight = snapSizeY(summary.prefHeight(textWidth));
        double buttonWidth = stacked ? area : natural;
        double buttonHeight = snapSizeY(actions.prefHeight(buttonWidth));
        double height = stacked ? textHeight+4+buttonHeight : Math.max(textHeight,buttonHeight);
        if (layout) {
            summary.resizeRelocate(left,top+(stacked ? 0 : snapPositionY((height-textHeight)/2)),textWidth,textHeight);
            actions.resizeRelocate(left+area-buttonWidth,top+(stacked ? textHeight+4 : snapPositionY((height-buttonHeight)/2)),
                    buttonWidth,buttonHeight);
        }
        return top+height+snappedBottomInset();
    }
}
