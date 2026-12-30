package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.runtime.LiveFeed;
import com.datacube.httpdebug.runtime.LiveFeed.Item;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;

import static com.datacube.fx.OpsUi.*;

/** Only the FX timer reads snapshots. Pause and filtering never slow the transport or queue FX callbacks. */
final class ApiLiveView {
    private static final DateTimeFormatter TIME=DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());
    private final OpsPage page;
    private final LiveFeed feed;
    private final Runnable pulse;
    private final ListView<Item> list=new ListView<>();
    private final Label stats=label("");
    private final Label info=label("");
    private final TextField search=input("api-live-filter","筛选名称、ID 或内容");
    private final TextField pointer=input("api-live-pointer","JSON 指针，如 /choices/0/delta/content，留空拼接原文");
    private final TextArea body=view("api-live-detail","选一条消息查看详情",5);
    private final ToggleButton pause=new ToggleButton("暂停显示");
    private final ToggleButton join=new ToggleButton("拼接");
    private final CheckBox follow=new CheckBox("跟随");
    private final Button pretty=button("api-live-format","排版",this::format);
    private final Button copy=button("api-live-copy","复制",this::copy);
    private final VBox root;
    private final Timeline timer=new Timeline(new KeyFrame(Duration.millis(180),e -> poll()));
    private LiveFeed.Snapshot shown;
    private long seen=-1;
    private String original="";
    private boolean refreshing;
    private boolean formatted;

    ApiLiveView(OpsPage page,LiveFeed feed,Runnable pulse,Consumer<Item> reuse) {
        this.page=page;
        this.feed=feed;
        this.pulse=pulse;
        list.setId("api-live-list");
        list.setMinSize(0,0);
        list.setFixedCellSize(46);
        list.setPlaceholder(hint("暂无匹配的消息"));
        list.setCellFactory(v -> new MessageCell());
        stats.setId("api-live-stats");
        stats.setWrapText(false);
        stats.getStyleClass().add("ops-hint");
        info.setId("api-live-info");
        info.setWrapText(false);
        follow.setId("api-live-follow");
        follow.setSelected(true);
        follow.setOnAction(e -> refresh());
        pause.setId("api-live-pause");
        pause.setTooltip(new Tooltip("仅暂停画面，仍会接收消息。恢复时仅保留近期窗口。"));
        pause.selectedProperty().addListener((o,a,b) -> {
            pause.setText(b?"恢复显示":"暂停显示");
            if (!b) { shown=null; poll(); }
            else statistics(feed.snapshot());
        });
        search.textProperty().addListener((o,a,b) -> refresh());
        list.getSelectionModel().selectedItemProperty().addListener((o,a,b) -> {
            if (refreshing) return;
            if (b!=null && list.getSelectionModel().getSelectedIndex()!=list.getItems().size()-1) follow.setSelected(false);
            detail();
        });
        var clear=button("api-live-clear","清屏",() -> {
            feed.clear();
            search.clear();
            shown=null;
            poll();
        });
        clear.setTooltip(new Tooltip("清除本页消息，不重置连接限额"));
        var tools=row(fill(search),follow,pause,join,clear);
        tools.setSpacing(5);
        var merge=button("api-live-join-now","拼接当前列表",this::merge);
        var fields=row(fill(pointer),merge);
        show(fields,false);
        join.setId("api-live-join");
        join.selectedProperty().addListener((o,a,b) -> {
            show(fields,b);
            if (b) pointer.requestFocus();
        });
        pointer.setOnAction(e -> { e.consume(); merge(); });
        var actions=row(fill(info),pretty,copy);
        actions.setSpacing(4);
        if (reuse!=null) {
            var edit=button("api-live-reuse","填入",() -> {
                var item=list.getSelectionModel().getSelectedItem();
                if (item!=null) reuse.accept(item);
            });
            edit.disableProperty().bind(list.getSelectionModel().selectedItemProperty().isNull());
            edit.setTooltip(new Tooltip("将选中消息填入编辑器，需另行发送"));
            actions.getChildren().add(edit);
        }
        var right=column(actions,fill(body));
        right.setPadding(new Insets(0,0,0,5));
        right.setSpacing(4);
        var panes=split(Orientation.HORIZONTAL,.47,list,right);
        root=column(tools,fields,stats,fill(panes));
        root.setSpacing(4);
        root.setPadding(new Insets(5,1,1,1));
        root.setId("api-live");
        timer.setCycleCount(Timeline.INDEFINITE);
        detail();
    }

    Node node() { return root; }
    void find() { search.requestFocus(); search.selectAll(); }
    void start() { poll(); timer.play(); }
    void finish() { timer.stop(); poll(); }
    void dispose() {
        timer.stop();
        feed.dispose();
        shown=null;
        list.getItems().clear();
        search.clear();
        pointer.clear();
        info.setTooltip(null);
        detail();
    }

    private void poll() {
        if (page.closed()) { timer.stop(); return; }
        pulse.run();
        if (shown==null || seen!=feed.version()) {
            var latest=feed.snapshot();
            seen=latest.version();
            if (!pause.isSelected() || shown==null) {
                shown=latest;
                refresh();
            } else statistics(latest);
        }
    }

    private void statistics(LiveFeed.Snapshot now) {
        String text=now.status()+"  ·  收 "+now.received()+(now.sent()>0?"  发 "+now.sent():"")
                +"  ·  "+now.bytes()+" B  ·  显示 "+list.getItems().size()
                +(pause.isSelected()?"（已暂停）":"")+(now.evicted()>0?"  ·  已移出 "+now.evicted():"")
                +(now.heartbeats()>0?"  ·  心跳 "+now.heartbeats():"")
                +(now.retryMillis()>=0?"  ·  retry "+now.retryMillis()+" ms（不重连）":"");
        stats.setText(text);
        stats.setTooltip(new Tooltip(text+"\n仅保留近期 512 条，内存窗口约 2 MiB。清屏后仍计入本次限额。"));
    }

    private void refresh() {
        if (shown==null) return;
        String q=search.getText();
        var items=shown.items().stream().filter(x -> q.isEmpty() || x.label().contains(q)
                || x.direction().contains(q) || x.id().contains(q) || x.data().contains(q)).toList();
        var selection=list.getSelectionModel();
        var previous=selection.getSelectedItem();
        refreshing=true;
        try {
            if (!list.getItems().equals(items)) list.getItems().setAll(items);
            int index=follow.isSelected()?items.size()-1:previous==null?-1:items.indexOf(previous);
            if (index<0) selection.clearSelection();
            else {
                selection.select(index);
                if (follow.isSelected() && selection.getSelectedItem()!=previous) list.scrollTo(index);
            }
        } finally { refreshing=false; }
        if (previous!=selection.getSelectedItem() || items.isEmpty()) detail();
        statistics(feed.snapshot());
    }

    private void detail() {
        var value=list.getSelectionModel().getSelectedItem();
        String label=value==null?"消息详情":"#"+value.number()+" · "+value.bytes()+" B"+(value.hex()?" · HEX":"");
        info.setText(label);
        info.setTooltip(value==null?null:new Tooltip(label+"\n"+clip(value.label(),180)
                +(value.id().isEmpty()?"":"\nid  "+clip(value.id(),300))));
        display(value==null?"":value.data(),value==null || value.hex());
    }

    private void display(String text,boolean binary) {
        original=text;
        formatted=false;
        pretty.setText("排版");
        pretty.setDisable(binary || text.isEmpty());
        copy.setDisable(text.isEmpty());
        body.setWrapText(text.length()<8192);
        body.setText(text);
        body.positionCaret(0);
    }

    private void format() {
        try {
            String result=formatted?original:JsonMessage.format(original,true);
            JsonMessage.utf8(result,JsonMessage.DISPLAY_BYTES);
            body.setText(result);
            body.positionCaret(0);
            formatted=!formatted;
            pretty.setText(formatted?"原文":"排版");
        } catch (IllegalArgumentException invalid) {
            page.warning("内容不是有效 JSON 或排版后超过 256 KiB，已保留原文。");
        }
    }

    private void merge() {
        try {
            var result=LiveFeed.join(List.copyOf(list.getItems()),pointer.getText());
            pause.setSelected(true);
            list.getSelectionModel().clearSelection();
            info.setText("拼接 "+result.matched()+" · 跳过 "+result.skipped());
            info.setTooltip(new Tooltip("只拼接可见列表中的文本。二进制、路径缺失、非字符串和无效 JSON 会跳过。"));
            display(result.text(),false);
            statistics(feed.snapshot());
        } catch (IllegalArgumentException invalid) {
            page.warning("拼接失败。请核对 JSON 指针或缩小筛选范围，结果最多 256 KiB。");
        }
    }

    private void copy() {
        var content=new ClipboardContent();
        content.putString(formatted?body.getText():original);
        if (!Clipboard.getSystemClipboard().setContent(content)) page.warning("系统剪贴板不可用。");
    }

    private static String clip(String s,int limit) {
        return (s.length()<=limit?s:s.substring(0,limit)+"…").replaceAll("[\\p{Cc}\\p{Cf}]"," ");
    }

    private static final class MessageCell extends ListCell<Item> {
        private final Label time=new Label(), caption=new Label(), sample=new Label();
        private final VBox box=new VBox(2,row(time,fill(caption)),sample);
        MessageCell() {
            time.getStyleClass().add("ops-hint");
            sample.getStyleClass().add("live-sample");
            caption.setMinWidth(0);
            sample.setMinWidth(0);
            box.prefWidthProperty().bind(widthProperty().subtract(24));
            box.setMinWidth(0);
        }
        @Override protected void updateItem(Item item,boolean empty) {
            super.updateItem(item,empty);
            if (empty || item==null) {
                time.setText(""); caption.setText(""); sample.setText(""); setGraphic(null);
                return;
            }
            time.setText(TIME.format(item.time()));
            caption.getStyleClass().removeAll("live-arrival","live-dispatch");
            caption.getStyleClass().add(item.outbound()?"live-dispatch":"live-arrival");
            caption.setText((item.outbound()?"↑ ":"↓ ")+clip(item.label(),80)+(item.id().isEmpty()?"":"  ·  "+clip(item.id(),64)));
            sample.setText(clip(item.data(),120));
            setGraphic(box);
        }
    }
}
