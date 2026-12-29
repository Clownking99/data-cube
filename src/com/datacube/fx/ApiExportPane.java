package com.datacube.fx;

import com.datacube.httpdebug.workspace.RequestCollections.Entry;
import com.datacube.httpdebug.workspace.RequestExport;
import com.datacube.httpdebug.workspace.RequestExport.Format;
import javafx.scene.control.*;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.Region;

import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** A point-in-time copy of the definition, not a view of the last HTTP exchange. */
final class ApiExportPane extends OpsPage {
    private final String title;
    private List<Entry> entries;
    private final ComboBox<Format> format=choice("export-format",Format.POSTMAN,Format.values(),Object::toString);
    private final ComboBox<Entry> current=new ComboBox<>();
    private final CheckBox all=new CheckBox("整个集合");
    private final CheckBox values=new CheckBox("保留业务值");
    private final CheckBox address=new CheckBox("使用原地址");
    private final TextArea preview=view("export-content","请选择导出格式和范围",14);
    private final Label notes=hint("");
    private final Label caption=title("导出预览");
    private final Button copy=primary("export-copy","复制内容",() -> attempt(this::copy));
    private final Button file=button("export-file","另存为…",() -> attempt(this::save));
    private RequestExport.Output output;
    private long revision;
    private Tab tab;

    ApiExportPane(String name,List<Entry> entries,Entry selected,Format initial) {
        super("api-export");
        if (entries.isEmpty()) throw new IllegalArgumentException("请先选择要导出的请求");
        this.title=name;
        this.entries=List.copyOf(entries);
        current.getItems().setAll(entries);
        current.setValue(selected==null?entries.getFirst():selected);
        all.setSelected(entries.size()>1);
        format.setValue(initial);
    }

    @Override void attach(Tab tab) { this.tab=tab; }

    @Override void init() {
        current.setId("export-request");
        current.setMinWidth(76);
        current.setMaxWidth(Double.MAX_VALUE);
        format.setMinWidth(108);
        format.setPrefWidth(208);
        all.setId("export-all");
        values.setId("export-values");
        address.setId("export-address");
        notes.setId("export-notes");
        caption.setId("export-caption");
        preview.setWrapText(true);
        notes.setMinHeight(Region.USE_PREF_SIZE);
        values.setTooltip(new Tooltip("包含请求中填写的业务参数、请求头和正文，请先核对是否含有敏感信息"));
        address.setTooltip(new Tooltip("仅用于 cURL。勾选后会显示本次草稿的主机和路径前缀"));
        var spacer=new Region();
        var panel=column(row(title("导出请求"),format,fill(current)),
                wrap(all,values,address),
                hint("名称和路径始终保留。只导出打开本页时的定义，不含会话凭据、Cookie、响应、断言或场景。"),
                row(caption,fill(spacer),file,copy),fill(preview),notes);
        panel.disableProperty().bind(busyProperty());
        setCenter(panel);
        format.valueProperty().addListener((o,a,b) -> { address.setSelected(false);refresh(); });
        current.valueProperty().addListener((o,a,b) -> { address.setSelected(false);refresh(); });
        for (var box:List.of(all,values,address)) box.setOnAction(e -> refresh());
        refresh();
    }

    private void refresh() {
        if (closed()) return;
        long expected=++revision;
        output=null;
        preview.clear();
        notes.setText("");
        notes.setTooltip(null);
        copy.setDisable(true);
        file.setDisable(true);
        var mode=format.getValue();
        var item=current.getValue();
        if (mode==null || item==null) return;
        boolean group=mode==Format.POSTMAN && all.isSelected() && entries.size()>1;
        boolean host=mode!=Format.POSTMAN && !item.draft().destination().base().isBlank();
        show(all,mode==Format.POSTMAN && entries.size()>1);
        show(address,host);
        show(current,!group);
        current.setDisable(group);
        var selection=group?entries:List.of(item);
        if (tab!=null) {
            tab.setText(mode==Format.POSTMAN?"导出 · Postman":"导出 · cURL");
            tab.setTooltip(new Tooltip(mode+" · "+(group?title:item.name())));
        }
        var keep=values.isSelected();
        var useAddress=host && address.isSelected();
        caption.setText(mode==Format.POSTMAN?"集合 JSON   ·   "+selection.size()+" 个请求":"命令预览   ·   "+item.draft().method());
        if (mode==Format.POSTMAN) caption.setTooltip(new Tooltip(title));
        else caption.setTooltip(null);
        calculate("正在生成本机预览…",() -> mode==Format.POSTMAN?RequestExport.collection(title,selection,keep)
                :RequestExport.curl(mode,item.draft(),keep,useAddress),result -> {
            if (revision!=expected) return;
            output=result;
            preview.setWrapText(result.text().length()<=65536);
            preview.setText(result.text());
            preview.positionCaret(0);
            notes.setText(String.join(" ",result.notes()));
            notes.setTooltip(new Tooltip(String.join("\n",result.notes())));
            copy.setDisable(false);
            file.setDisable(false);
            if (keep || useAddress) warning("当前预览含原地址或业务明文。复制和保存前请检查每个字段。");
            else status("已替换服务地址和普通业务值。名称、路径、变量名仍需检查。");
        });
    }

    private RequestExport.Output reviewed() {
        if (output==null || !preview.getText().equals(output.text().replace("\r\n","\n").replace('\r','\n'))) {
            throw new IllegalArgumentException("预览已变化，请重新选择导出内容");
        }
        return output;
    }

    private void copy() {
        var content=new ClipboardContent();
        content.putString(reviewed().text());
        status(Clipboard.getSystemClipboard().setContent(content)?"已复制当前预览，请留意系统剪贴板历史。":"无法写入剪贴板");
    }

    private void save() {
        var value=reviewed();
        var path=choose(this,"将预览保存到新文件",value.fileName());
        if (path==null || closed() || value!=reviewed()) return;
        String suffix=format.getValue()==Format.POSTMAN?".json":".txt";
        if (!path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(suffix)) {
            throw new IllegalArgumentException("请使用 "+suffix+" 后缀保存预览");
        }
        background("正在另存预览…",() -> {value.write(path);return true;},ok -> status("已保存到新文件。"));
    }

    @Override void dispose() {
        tab=null;
        current.getItems().clear();
        entries=List.of();
        output=null;
        preview.clear();
    }
}
