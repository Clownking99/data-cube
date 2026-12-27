package com.datacube.fx;

import com.datacube.httpdebug.tools.DataCheck;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.LookupTemplate;
import com.datacube.httpdebug.workspace.TemplateFile;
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
    private final Button contribute = button("ops-lookup-note","追加到原交接单…",() -> attempt(this::contribute));
    private OpsHistoryPane.Row source;
    private DataCheck.Observation observed;
    private ConnConfig observedTarget;
    private boolean stale;
    private Approved preview;

    private record Approved(ConnConfig connection, DataCheck.Lookup lookup, String value) {
        @Override public String toString() { return "只读预览"; }
    }

    OpsDataPane(OpsWorkbench owner, ApiWorkspace.Registration binding, String selected, OpsHistoryPane.Row source) {
        super("ops-data-check");
        this.owner = owner;
        this.binding = binding;
        this.source = source;
        value.setText(selected);
    }

    @Override void init() {
        var fields = column(wrap(button("ops-lookup-open","打开核对模板…",() -> attempt(this::openMapping)),
                        button("ops-lookup-save","另存核对模板…",() -> attempt(this::saveMapping))),
                row(fill(schema),fill(table)),row(fill(key),fill(statusColumn)),field("绑定参数",type),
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
        value.textProperty().addListener((o,a,b) -> source = null);
        setCenter(scroll(column(inputs,wrap(see,run,cancel,contribute),details,result)));
        if (binding.service().sqlConnection().isEmpty() && !binding.service().redisConnection().isEmpty()) kind.setValue("Redis");
        invalidate();
    }

    private void invalidate() {
        preview = null;
        observed = null;
        observedTarget = null;
        show(contribute,false);
        run.setDisable(true);
        details.clear();
        result.clear();
        status("先预览目标和具体读取内容，再手动执行。不会使用已有 SQL 事务。");
    }

    @Override void catalogChanged() {
        if (!owner.workspace().isCurrent(binding)) {
            stale = true;
            source = null;
            for (var field : java.util.List.of(value,schema,table,key,statusColumn)) field.clear();
            invalidate();
            cancelOperation();
            getCenter().setDisable(true);
            warning("原现场已变化，请从已绑定的新请求重新打开");
        }
    }

    private ConnConfig selected(boolean redis) {
        if (stale || !owner.workspace().isCurrent(binding)) throw new IllegalArgumentException("原现场已变化，请重新打开");
        String id = redis ? binding.service().redisConnection() : binding.service().sqlConnection();
        var target = owner.connectionSnapshot.get().stream().filter(c -> c.id().equals(id)).findFirst().orElse(null);
        DataCheck.validate(binding.service(),target,redis);
        return target;
    }

    private DataCheck.Lookup mapping() {
        return new DataCheck.Lookup(schema.getText(),table.getText(),key.getText(),statusColumn.getText(),type.getValue());
    }

    private void saveMapping() {
        var target = selected(false);
        String contents = LookupTemplate.write(binding,target,mapping());
        var view = view("ops-lookup-document","",10);
        view.setText(contents);
        if (!confirm(this,"另存本机核对模板",column(view,hint("仅供此现场版本及数据源使用。含表名和列名，不含单号和凭据，请在本机保管。")),"选择新文件")) return;
        var path = choose(this,"另存本机核对模板","datacube-lookup.json");
        if (path == null || closed()) return;
        if (!target.equals(selected(false))) throw new IllegalArgumentException("数据源已变化");
        background("正在保存字段映射…",() -> {
            if (!owner.workspace().validOnDisk(binding)) throw new IllegalArgumentException("现场已变化");
            TemplateFile.saveNew(path,contents);
            return true;
        },done -> status("已保存字段映射，未保存核对值或执行授权"));
    }

    private void openMapping() {
        var target = selected(false);
        var path = choose(this,"选择此现场的核对模板",null);
        if (path == null || closed()) return;
        invalidate();
        background("正在校验核对模板…",() -> {
            if (!owner.workspace().validOnDisk(binding)) throw new IllegalArgumentException("现场已变化");
            return LookupTemplate.read(TemplateFile.loadLocal(path,LookupTemplate.LIMIT),binding,target);
        }, plan -> {
            if (!target.equals(selected(false))) throw new IllegalArgumentException("数据源已变化");
            schema.setText(plan.schema());
            table.setText(plan.table());
            key.setText(plan.keyColumn());
            statusColumn.setText(plan.statusColumn());
            type.setValue(plan.kind());
            status("已填入映射，未访问数据库。请预览语句与核对值后再确认。");
        });
    }

    private void contribute() {
        var observation = observed;
        if (source == null || observation == null) throw new IllegalArgumentException("原始单号或核对结果已变化");
        if (source.offer(this,observation,() -> observed == observation && source != null
                && observedTarget.equals(selected("Redis".equals(kind.getValue()))))) {
            observed = null;
            show(contribute,false);
            status("已追加脱敏观察，原请求的处理状态和重发限制不变");
        }
    }

    private void preview() {
        invalidate();
        if (!owner.workspace().isCurrent(binding)) throw new IllegalArgumentException("原现场已变化");
        boolean redis = "Redis".equals(kind.getValue());
        var cfg = selected(redis);
        var lookup = redis ? null : mapping();
        String exact = value.getText();
        DataCheck.validateValue(lookup,exact);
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
            if (source != null && source.sent()) {
                observed = observation;
                observedTarget = plan.connection;
                show(contribute,true);
            }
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
        source = null;
        observed = null;
        observedTarget = null;
        for (var field : java.util.List.of(value,schema,table,key,statusColumn)) field.setText("");
        details.setText("");
        result.setText("");
    }
}
