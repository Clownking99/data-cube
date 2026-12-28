package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.tools.JsonComparison;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TextArea;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static com.datacube.fx.OpsUi.*;

/** Owned by the request tab. The picker gets labels only, and a selected exchange is checked by identity. */
final class ApiResponseComparison {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
            .withZone(ZoneId.systemDefault());

    private record Source(String site, String service, ApiTemplate template, Instant time, int status) {
        boolean accepts(Source other) {
            return other != null && this != other && site.equals(other.site) && template.equals(other.template);
        }
        @Override public String toString() { return service + " · " + TIME.format(time) + " · HTTP " + status; }
    }

    private final Source source;
    private final ApiWorkspace.Registration registration;
    private final String json;

    private ApiResponseComparison(Source source, ApiWorkspace.Registration registration, String json) {
        this.source = source;
        this.registration = registration;
        this.json = json;
    }

    static ApiResponseComparison capture(ApiTemplate template, ApiWorkspace.Registration registration, ExchangeResult result) {
        if (template == null || template.risk() != ServiceBinding.Risk.QUERY || !result.released()
                || result.state() != ExchangeResult.State.RESPONSE || !result.dispatched() || result.sent() == null
                || result.content() != null && result.content().partial()
                || result.bodyBytes() <= 0 || result.bodyBytes() > JsonMessage.DISPLAY_BYTES) return null;
        var service = registration.service();
        return new ApiResponseComparison(new Source(service.site(),service.caption(),template,result.started(),
                result.httpStatus()),registration,result.text());
    }

    private List<Source> candidates(OpsWorkbench owner) {
        return owner.availableResponses().stream().map(reply -> reply.source)
                .filter(source::accepts)
                .sorted(java.util.Comparator.comparing(Source::time).reversed()).toList();
    }

    private ApiResponseComparison requirePair(OpsWorkbench owner, Source left) {
        var available = owner.availableResponses();
        if (available.contains(this) && source.accepts(left)) {
            for (var other : available) if (other.source == left) return other;
        }
        throw new IllegalArgumentException("来源已关闭、更新或许可已变化，请重新选择响应");
    }

    // validOnDisk checks the digest of the entire workspace, including both registrations.
    private void checkCatalog(ApiWorkspace workspace, ApiResponseComparison other) {
        if (!workspace.validOnDisk(registration) || !workspace.isCurrent(other.registration)) {
            throw new IllegalArgumentException("本机目录已变化或无法读取，请重载目录后重新核对");
        }
    }

    void open(ApiRequestPane page, OpsWorkbench owner) {
        var choices = candidates(owner);
        if (choices.isEmpty()) {
            throw new IllegalArgumentException("请保留另一个已取得完整 JSON 响应的查询标签，须为同一现场的同版模板。不会自动发送。");
        }
        var baseline = new ComboBox<Source>();
        baseline.setId("api-response-baseline");
        baseline.getItems().setAll(choices);
        baseline.setMaxWidth(Double.MAX_VALUE);
        baseline.setPromptText("选择另一个已收响应");
        var detail = label("");
        var options = new OpsJsonArrayOptions(true);
        baseline.valueProperty().addListener((o,a,b) -> detail.setText(b == null ? "" : b.toString()));
        if (!confirm(page,"比对已收响应",column(title(source.template.label()),
                field("左侧基准",baseline),detail,field("右侧本页",label(source.toString())),options,
                hint("仅比较已收到的 JSON。请先核对两次查询的参数和账号范围，模板相同不能证明查询条件相同。"),
                hint("字段路径可能含业务信息。结果仅在本机查看，不复制字段值，不改交接单，不重新发送。")),
                "按字段比对",baseline.valueProperty().isNull().or(options.incomplete()),660)) return;
        var key = options.selection();
        var left = baseline.getValue();
        var other = requirePair(owner,left);
        var workspace = owner.workspace();
        page.background("正在比对两份已收响应…",() -> {
            // Another process may have revoked a registration without a local catalog refresh.
            checkCatalog(workspace,other);
            var report = JsonComparison.compare(other.json,json,key);
            checkCatalog(workspace,other);
            return report;
        },report -> {
            requirePair(owner,left);
            review(page,owner,left,report);
        });
    }

    private void review(ApiRequestPane page, OpsWorkbench owner, Source left, JsonComparison report) {
        var selected = new javafx.beans.property.SimpleObjectProperty<JsonComparison.Span>();
        var view = new OpsJsonDiffView(change -> selected.set(change == null ? null : change.right()),null);
        view.render(report);
        String mode = report.alignment() == null ? "数组按下标比较。" : "已按唯一字段配对，箭头指向右侧原文路径。";
        var body = column(field("左侧基准",label(left.toString())),field("右侧本页",label(source.toString())),
                fill(view),hint(mode+"只在左侧存在的字段无法定位到本页。结果不判断业务是否成功。"));
        body.getStyleClass().add("ops-page");
        try {
            page.status("已比对两份已收响应，未发送请求。");
            if (confirm(page,"已收响应差异 · " + source.template.label(),body,"定位到本页响应",selected.isNull(),760)) {
                requirePair(owner,left);
                page.locateResponse(selected.get());
            }
        } finally { view.clear(); }
    }

    void locate(TextArea response, JsonComparison.Span span) {
        ApiMessageEditor.locate(response,json,span);
    }
}
