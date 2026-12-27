package com.datacube.fx;

import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.TemplateFile;
import com.datacube.httpdebug.workspace.TemplateReview;
import javafx.scene.Node;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TabPane;

import static com.datacube.fx.OpsUi.*;

/** A read-only, local review. Only the separate portable tab can be exported. */
final class ApiTemplateReview {
    private final TabPane panel;

    ApiTemplateReview(ApiWorkspace.Snapshot state, ApiTemplate target, ApiTemplate derivedFrom) {
        var previous = new ComboBox<ApiTemplate>();
        previous.setId("api-review-base");
        previous.setMaxWidth(Double.MAX_VALUE);
        previous.setPromptText("没有其他版本");
        previous.getItems().setAll(state.templates().reversed().stream()
                .filter(t -> !t.equals(target) && TemplateReview.sameInterface(t,target)).toList());
        var diff = view("api-review-differences","",13);
        var document = view("api-share-preview","",13);
        document.setText(TemplateFile.write(target));
        Runnable update = () -> {
            diff.setText(TemplateReview.describe(state,previous.getValue(),target));
            diff.positionCaret(0);
        };
        if (previous.getItems().isEmpty()) previous.setDisable(true);
        else if (derivedFrom != null && previous.getItems().contains(derivedFrom)) previous.setValue(derivedFrom);
        else previous.setValue(previous.getItems().stream().filter(t -> t.key().equals(target.key())).findFirst()
                .orElse(previous.getItems().getFirst()));
        previous.valueProperty().addListener((o,before,after) -> update.run());
        update.run();
        panel = tabs("api-review-pages",tab("版本差异",column(field("对照版本",previous),fill(diff))),
                tab("可分享内容",column(fill(document))));
        if (previous.getItems().isEmpty()) panel.getSelectionModel().select(1);
        panel.setPrefHeight(350);
    }

    void attachPublicSample(String json) {
        var content = view("api-bundle-public","",13);
        content.setText(json);
        panel.getTabs().add(tab("公开对照",column(fill(content))));
    }

    Node node() { return panel; }
}
