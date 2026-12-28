package com.datacube.fx;

import javafx.scene.Node;
import javafx.scene.control.Labeled;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;

/** Small, single-colour line icons. Text or the hosting control supplies the accessible name. */
enum WorkspaceIcon {
    DATABASE("M3 6 A9 3.5 0 1 0 21 6 A9 3.5 0 1 0 3 6 M3 6 V18 C3 23 21 23 21 18 V6 M3 12 C3 17 21 17 21 12"),
    API("M3 7 H20 L16 3 M20 7 L16 11 M21 17 H4 L8 13 M4 17 L8 21"),
    TOOLS("M21 7 A6 6 0 0 1 13 13 L6 20 A2 2 0 0 1 3 17 L10 10 A6 6 0 0 1 17 3 L13 7 L17 11 L21 7 Z"),
    SIDEBAR("M5 3 H19 Q22 3 22 6 V18 Q22 21 19 21 H5 Q2 21 2 18 V6 Q2 3 5 3 Z M9 3 V21"),
    SEARCH("M17 10.5 A7 7 0 1 0 3 10.5 A7 7 0 1 0 17 10.5 M15 16 L21 22"),
    SETTINGS("M3 6 H8 M13 6 H21 M8 4 V8 H13 V4 Z M3 17 H13 M18 17 H21 M13 15 V19 H18 V15 Z"),
    PLUS("M4 12 H20 M12 4 V20"),
    SQL("M4 6 L10 12 L4 18 M12 18 H21"),
    SIGN("M3 18 L7 17 L20 4 L17 1 L4 14 Z M13 5 L16 8 M11 20 H22"),
    TIME("M21 12 A9 9 0 1 0 3 12 A9 9 0 1 0 21 12 M12 7 V12 L16 14"),
    DIFF("M8 4 H4 V20 H8 M16 4 H20 V20 H16 M8 9 H16 M8 15 H16 M12 5 V13"),
    LOGS("M5 2 H15 L20 7 V21 H5 Z M14 2 V8 H20 M9 12 H16 M9 16 H14"),
    INBOX("M2 13 L6 4 H18 L22 13 V20 H2 Z M2 13 H8 L10 16 H14 L16 13 H22"),
    CHECK("M20 11 V20 H4 V4 H15 M9 11 L12 14 L21 4"),
    HISTORY("M3 11 A9 9 0 1 1 5 18 M2 5 V11 H8 M12 7 V12 L15 14"),
    FOLDER("M2 5 H9 L12 8 H22 V19 H2 Z M3 11 H21"),
    IMPORT("M12 2 V15 M7 10 L12 15 L17 10 M3 15 V21 H21 V15"),
    SEND("M2 3 L22 12 L2 21 L5 12 Z M5 12 H14"),
    ROWS("M3 3 H21 V21 H3 Z M3 12 H21"),
    COLUMNS("M3 3 H21 V21 H3 Z M12 3 V21"),
    EXPAND("M3 9 V3 H9 M15 3 H21 V9 M21 15 V21 H15 M9 21 H3 V15"),
    RESTORE("M3 9 H9 V3 M15 3 V9 H21 M21 15 H15 V21 M9 21 V15 H3"),
    GLOBE("M22 12 A10 10 0 1 0 2 12 A10 10 0 1 0 22 12 M2 12 H22 M12 2 C6 7 6 17 12 22 C18 17 18 7 12 2"),
    CLEAR("M5 5 L19 19 M19 5 L5 19"),
    UP("M5 15 L12 8 L19 15"),
    DOWN("M5 9 L12 16 L19 9");

    private final String path;

    WorkspaceIcon(String path) { this.path = path; }

    Node graphic() {
        var line = new SVGPath();
        line.setContent(path);
        line.getStyleClass().add("workspace-icon");
        line.setScaleX(.75);
        line.setScaleY(.75);
        var box = new StackPane(line);
        box.setMouseTransparent(true);
        box.setMinSize(18,18);
        box.setPrefSize(18,18);
        box.setMaxSize(18,18);
        return box;
    }

    <T extends Labeled> T on(T control) {
        control.setGraphic(graphic());
        control.setGraphicTextGap(6);
        return control;
    }
}
