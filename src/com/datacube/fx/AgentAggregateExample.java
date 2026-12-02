package com.datacube.fx;

import javafx.geometry.Insets;
import javafx.scene.control.Label;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;

/** Local worked example. Its rows and expectations are independent of the active grant and conversation. */
final class AgentAggregateExample {
    private AgentAggregateExample() {}

    static TitledPane pane() {
        var rows = new GridPane();
        rows.setHgap(16);
        rows.setVgap(4);
        rows.addRow(0, new Label("源时间（UTC）"), new Label("组"), new Label("金额"));
        addRow(rows, 1, "01-01 23:59:59", "A", "88.00");
        addRow(rows, 2, "01-02 00:00:00", "A", "12.30");
        addRow(rows, 3, "01-02 00:00:00", "A", "12.30");
        addRow(rows, 4, "01-02 09:00:00", "NULL", "-0.10");
        addRow(rows, 5, "01-02 12:00:00", "B", "NULL");
        addRow(rows, 6, "01-02 23:59:59", "A", "-4.60");
        addRow(rows, 7, "01-03 00:00:00", "B", "99.00");
        var period = line("统计 2026 年 1 月 2 日的金额，包含当天零点，截止到次日零点之前。按组精确求和，保留重复记录。");
        var expected = line("预期 3 组：NULL 组 −0.10；A 组 12.30 + 12.30 − 4.60 = 20.00；B 组金额全空，结果为 NULL。");
        var limited = line("若最多保留 2 组，结果只显示 NULL 组和 A 组，总组数显示为未知。");
        var content = new VBox(8, period, rows, expected, limited);
        content.setPadding(new Insets(6));
        var pane = new TitledPane("合成对账示例 · 固定样本", content);
        pane.setExpanded(false);
        pane.setId("agent-aggregate-example");
        return pane;
    }

    private static Label line(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        return label;
    }

    private static void addRow(GridPane grid, int index, String time, String group, String amount) {
        grid.addRow(index, new Label(time), new Label(group), new Label(amount));
    }
}
