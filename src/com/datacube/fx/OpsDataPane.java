package com.datacube.fx;

import com.datacube.httpdebug.tools.DataCheck;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.spi.model.ConnConfig;
import javafx.scene.control.*;
import java.util.concurrent.CompletableFuture;

import static com.datacube.fx.OpsUi.*;

/** Explicit, environment-bound follow-up. The request tab never executes a database operation. */
final class OpsDataPane extends OpsPage {
    private final OpsWorkbench owner;
    private final ApiWorkspace.Registration binding;
    private final TextField value = input("ops-lookup-value","业务单号或完整 Redis 键");
    private final TextField schema = input("ops-schema","如 public");
    private final TextField table = input("ops-table","如 orders");
    private final TextField key = input("ops-column","如 order_no");
    private final TextField statusColumn = input("ops-status-column","如 status");
    private final ComboBox<DataCheck.Kind> type = choice("ops-param", DataCheck.Kind.TEXT,
            DataCheck.Kind.values(),v -> v == DataCheck.Kind.TEXT ? "文本" : "数值");
    private final ComboBox<String> kind = choice("ops-kind","数据库",new String[]{"数据库","Redis"},s -> s);
    private final TextArea details = view("ops-lookup-preview","预览后在这里确认目标、语句与参数",5);
    private final TextArea result = view("ops-lookup-result","只读核对结果，最多 20 行，每行上限 512 个字符",6);
    private final Button run = primary("ops-run-lookup","执行核对…",() -> attempt(this::execute));
    private Approved preview;

    private record Approved(ConnConfig connection, DataCheck.Lookup lookup, String value) {
        @Override public String toString() { return "只读预览"; }
    }

    OpsDataPane(OpsWorkbench owner, ApiWorkspace.Registration binding, String selected) {
        super("ops-data-check");
        this.owner = owner;
        this.binding = binding;
        value.setText(selected);
    }

    @Override void init() {
        var fields = column(row(fill(schema),fill(table)),row(fill(key),fill(statusColumn)),field("绑定参数",type),
                hint("按实际大小写填写 Schema、表名、匹配列和返回列。使用独立只读事务，结束时回滚。"));
        var see = button("ops-see-lookup","预览",() -> attempt(this::preview));
        var inputs = column(row(fill(title(binding.service().caption())),kind),field("核对值",value),fields);
        var cancel = button("ops-cancel-lookup","取消",this::cancelOperation);
        inputs.disableProperty().bind(busyProperty());
        see.disableProperty().bind(busyProperty());
        cancel.disableProperty().bind(busyProperty().not());
        kind.valueProperty().addListener((o,a,b) -> { show(fields,"数据库".equals(b)); invalidate(); });
        type.valueProperty().addListener((o,a,b) -> invalidate());
        for (var field : java.util.List.of(value,schema,table,key,statusColumn)) {
            field.textProperty().addListener((o,a,b) -> invalidate());
        }
        setCenter(scroll(column(inputs,wrap(see,run,cancel),details,result)));
        if (binding.service().sqlConnection().isEmpty() && !binding.service().redisConnection().isEmpty()) kind.setValue("Redis");
        invalidate();
    }

    private void invalidate() {
        preview = null;
        run.setDisable(true);
        details.clear();
        result.clear();
        status("先预览目标和具体读取内容，再手动执行。不会使用已有 SQL 事务。");
    }

    @Override void catalogChanged() {
        if (!owner.workspace().isCurrent(binding)) {
            invalidate();
            cancelOperation();
            warning("原现场已变化，请从已绑定的新请求重新打开");
        }
    }

    private ConnConfig selected(boolean redis) {
        String id = redis ? binding.service().redisConnection() : binding.service().sqlConnection();
        var target = owner.connectionSnapshot.get().stream().filter(c -> c.id().equals(id)).findFirst().orElse(null);
        DataCheck.validate(binding.service(),target,redis);
        return target;
    }

    private void preview() {
        invalidate();
        if (!owner.workspace().isCurrent(binding)) throw new IllegalArgumentException("原现场已变化");
        boolean redis = "Redis".equals(kind.getValue());
        var cfg = selected(redis);
        var lookup = redis ? null : new DataCheck.Lookup(schema.getText(),table.getText(),key.getText(),
                statusColumn.getText(),type.getValue());
        String exact = value.getText();
        if (exact.isBlank() || exact.length() > 512) throw new IllegalArgumentException("请填写 1 至 512 个字符的业务值");
        details.setText(binding.service().caption()+"\n"+cfg.type()+" · "+cfg.name()+" · "+cfg.host()+":"+cfg.port()
                +" / "+cfg.database()+" · "+cfg.props().get("environment")+"\n"
                +(redis ? "TYPE 与 TTL（只查精确键，不读取内容）" : lookup.sql(cfg.type()))+"\n参数  "+exact);
        preview = new Approved(cfg,lookup,exact);
        run.setDisable(false);
        status("预览完成，未访问数据源");
    }

    private void execute() {
        var plan = preview;
        if (plan == null || !confirm(this,"只读核对一次",details.getText(),"执行读取")) return;
        if (closed() || plan != preview || !owner.workspace().isCurrent(binding)
                || !plan.connection.equals(selected(plan.lookup == null))) throw new IllegalArgumentException("预览已失效");
        run.setDisable(true);
        preview = null;
        var operation = new DataCheck();
        var future = new CompletableFuture<DataCheck.Observation>();
        track("正在使用独立连接核对…",future,operation::cancel,observation -> {
            if (!owner.workspace().isCurrent(binding) || !plan.connection.equals(selected(plan.lookup == null))) {
                warning("目标已变化，未展示旧结果");
                return;
            }
            result.setText(observation.time()+"\n"+observation.result());
            status("本次读取结束，已释放独立会话。再次执行前请预览。");
        });
        Thread.startVirtualThread(() -> {
            try {
                future.complete(operation.run(owner.connections,binding.service(),plan.connection,plan.lookup,plan.value,
                        () -> !closed() && owner.workspace().validOnDisk(binding)));
            } catch (Throwable failed) {
                future.completeExceptionally(new IllegalStateException("只读核对未完成"));
            }
        });
    }

    @Override void dispose() {
        preview = null;
        value.setText("");
        details.setText("");
        result.setText("");
    }
}
