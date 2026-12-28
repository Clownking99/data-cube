package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.runtime.ServiceTrust;
import com.datacube.httpdebug.workspace.*;
import com.datacube.spi.model.DbType;
import javafx.geometry.Orientation;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import java.nio.file.Path;
import java.util.List;
import java.util.function.UnaryOperator;

import static com.datacube.fx.ApiTemplateDirectory.Mode;
import static com.datacube.fx.OpsUi.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import static com.datacube.httpdebug.workspace.ApiWorkspace.Registration;

/** Local services, versioned templates and production query grants are deliberately distinct. */
final class ApiLibraryPane extends OpsPage {
    private record Link(String id, String name) {
        @Override public String toString() { return name; }
    }
    private static final Link NONE = new Link("", "未关联");
    private final OpsWorkbench owner;
    private final TabPane pages = tabs("api-library-tabs");
    private final ListView<ApiTemplate> list = new ListView<>();
    private final TextArea preview = view("api-template-preview","选择模板，查看规则和可分享内容",10);
    private final TextArea example = view("api-template-example","选择一个模板版本，查看合成示例",10);
    private final Label templateInfo = title("");
    private final TabPane details = tabs("api-template-details",tab("请求示例",example),tab("可分享内容",preview));
    private final TextField filter = ApiTemplateBrowser.search("api-filter");
    private final ComboBox<Mode> mode = ApiTemplateBrowser.scope("api-template-scope");
    private final Label count = hint("");
    private final Label navigationWarning = hint("");
    private final Button favorite = button("api-favorite","收藏",() -> withTemplate(this::favorite));
    private final MenuItem recording = new MenuItem();
    private final MenuItem clear = new MenuItem("清空最近模板…");
    private final ComboBox<Registration> services = new ComboBox<>();
    private final TextField site = input("api-site","如 北区");
    private final ComboBox<Environment> environment = choice("api-env",Environment.UNBOUND,Environment.values(),Object::toString);
    private final TextField name = input("api-service","如 供应网关");
    private final TextField address = input("api-url","https://host:port/base");
    private final TextField proxy = input("api-proxy","留空直连，或 http://host:port");
    private final Label ca = hint("系统默认信任库");
    private final ComboBox<Link> sql = new ComboBox<>(), redis = new ComboBox<>();
    private final ComboBox<ApiTemplate> allowed = new ComboBox<>();
    private final Label permission = hint("");
    private String caFile = "", caHash = "";
    private Registration selected;
    private boolean loading;
    private boolean ready;
    private boolean filtering;
    private ApiTemplate previewed;

    ApiLibraryPane(OpsWorkbench owner) { super("api-library"); this.owner = owner; }

    @Override void init() {
        templateInfo.setId("api-template-description");
        templateInfo.setWrapText(false);
        show(templateInfo,false);
        list.setId("api-templates");
        list.setMinSize(0,0);
        list.setCellFactory(view -> new ListCell<>() {
            {
                setOnMouseClicked(event -> {
                    if (!isEmpty() && event.getClickCount() == 2 && event.getButton() == javafx.scene.input.MouseButton.PRIMARY) {
                        attempt(() -> owner.request(getItem()));
                    }
                });
            }
            @Override protected void updateItem(ApiTemplate item,boolean empty) {
                super.updateItem(item,empty);
                var entry = empty || item == null ? null : owner.directory().entry(item);
                setGraphic(entry == null ? null : ApiTemplateBrowser.method(item.method()));
                setText(entry == null ? null : entry.mark()+item.name()+"  v"+item.version()+"\n"+entry.location());
                setAccessibleText(entry == null ? null : entry.details());
                setTooltip(entry == null ? null : new Tooltip(entry.details()));
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((o,old,value) -> {
            if (!filtering) selection(value);
        });
        list.setOnKeyPressed(e -> {
            if (e.getCode() == javafx.scene.input.KeyCode.ENTER) withTemplate(owner::request);
        });
        filter.textProperty().addListener((o,old,value) -> filter());
        filter.setOnAction(e -> {
            if (list.getItems().size() == 1) withTemplate(owner::request);
            else list.requestFocus();
        });
        mode.valueProperty().addListener((o,old,value) -> filter());
        recording.setId("api-record-recent");
        recording.setOnAction(e -> attempt(this::toggleRecording));
        clear.setId("api-clear-recent");
        clear.setOnAction(e -> attempt(this::clearRecent));
        var settings = new MenuButton("最近记录",null,recording,clear);
        settings.setId("api-recent-settings");
        navigationWarning.getStyleClass().add("ops-warning");
        show(navigationWarning,false);
        var directory = column(row(mode,fill(filter)),wrap(favorite,
                button("api-move-template","整理模块…",() -> withTemplate(this::move)),settings),
                navigationWarning,fill(list),count);
        var collection = column(wrap(primary("api-open-template","从模板新建",() -> withTemplate(owner::request)),
                        button("api-check-template","核对样例",() -> withTemplate(owner::offline)),
                        SqlActionMenus.menu("版本","api-versions",
                                button("api-compare-versions","对比版本…",() -> withTemplate(this::compareVersions)),
                                button("api-derive","派生新版",() -> withTemplate(owner::derive))),
                        button("api-import","导入模板或包…",() -> attempt(this::importTemplate)),
                        button("api-import-curl","导入 cURL",owner::importCurl),
                        SqlActionMenus.menu("导出","api-export-menu",
                                button("api-export","导出模板…",() -> withTemplate(this::exportTemplate)),
                                button("api-vector-blank","导出对照格式…",() -> withTemplate(this::exportVector))),
                        button("api-bundle","制作联调包…",() -> withTemplate(owner::pack))),
                fill(split(Orientation.HORIZONTAL,.41,directory,column(templateInfo,fill(details)))),
                hint("模板只包含类型、规则和公开合成样例。每个版本独立保留，双击左栏可重新打开旧版。"));
        services.setId("api-saved-sites");
        services.setPromptText("选择已有环境，或新建");
        services.setMaxWidth(Double.MAX_VALUE);
        services.valueProperty().addListener((o,old,value) -> { if (!loading) selectService(value); });
        sql.setId("api-sql-link");
        redis.setId("api-redis-link");
        sql.setMaxWidth(Double.MAX_VALUE);
        redis.setMaxWidth(Double.MAX_VALUE);
        allowed.setId("api-allowed-template");
        allowed.setMaxWidth(Double.MAX_VALUE);
        allowed.setPromptText("选择查询模板和版本");
        allowed.valueProperty().addListener((o,old,value) -> describePermission());
        pages.getTabs().addAll(tab("请求模板",collection),tab("服务环境",environmentForm()));
        pages.disableProperty().bind(busyProperty());
        var reload = button("api-reload","重载本机目录",() -> reload(true));
        reload.disableProperty().bind(busyProperty());
        var heading = title("模板与环境");
        heading.getStyleClass().add("workspace-page-title");
        var top = column(row(fill(heading),reload));
        top.getStyleClass().add("api-top");
        setTop(top);
        setCenter(pages);
        reload(false);
    }

    private Node environmentForm() {
        var identity = button("api-site-identity","现场标识…",() -> attempt(this::editIdentity));
        var open = button("api-site-open","新建请求",() -> attempt(() -> owner.request(null,requireSelected())));
        var remove = button("api-site-remove","移除环境",() -> attempt(this::remove));
        for (var command : List.of(identity,open,remove)) {
            command.disableProperty().bind(services.valueProperty().isNull());
        }
        var actions = wrap(primary("api-site-save","保存环境",() -> attempt(this::save)),identity,open,remove);
        var basic = column(title("连接设置"),field("站点",site),field("环境级别",environment),
                field("服务别名",name),field("服务根地址",address),field("HTTP 代理",proxy),
                hint("仅登记已获授权的服务。API 代理独立配置。生产环境或带凭据的请求需要 HTTPS。"),
                title("HTTPS 信任"),
                wrap(button("api-site-ca","选择本机 CA…",() -> attempt(this::pickCa)),
                        button("api-site-system","恢复默认信任",() -> trust("",""))),ca);
        var grant = button("api-site-allow","核准此版本",() -> attempt(() -> grant(true)));
        var revoke = button("api-site-revoke","撤销许可",() -> attempt(() -> grant(false)));
        allowed.disableProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(() ->
                services.getValue() == null || services.getValue().service().environment() != Environment.PRODUCTION,
                services.valueProperty()));
        grant.disableProperty().bind(allowed.disableProperty().or(allowed.valueProperty().isNull()));
        revoke.disableProperty().bind(grant.disableProperty());
        var options = column(title("关联数据源"),field("数据库连接",sql),field("Redis 连接",redis),
                hint("可选。仅保存连接引用，读取数据前仍需核对环境、预览查询并手动执行。"),
                title("生产查询许可"),field("模板版本",allowed),permission,
                wrap(grant,revoke));
        var grid = new javafx.scene.layout.GridPane();
        grid.setId("api-service-form");
        grid.setHgap(12);
        grid.setVgap(6);
        grid.add(basic,0,0);
        grid.add(options,0,1);
        for (var part : List.of(basic,options)) {
            part.setPrefWidth(360);
            part.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
            javafx.scene.layout.GridPane.setHgrow(part,javafx.scene.layout.Priority.ALWAYS);
            javafx.scene.layout.GridPane.setValignment(part,javafx.geometry.VPos.TOP);
        }
        grid.widthProperty().addListener((o,old,width) -> {
            boolean isWide = width.doubleValue() >= 790;
            if (isWide == (old.doubleValue() >= 790)) return;
            javafx.scene.layout.GridPane.setColumnIndex(options,isWide ? 1 : 0);
            javafx.scene.layout.GridPane.setRowIndex(options,isWide ? 0 : 1);
        });
        var picker = row(fill(services),button("api-site-add","新建环境",() -> selectService(null)));
        return column(picker,actions,fill(scroll(grid)));
    }

    void select(boolean showSites) { pages.getSelectionModel().select(showSites ? 1 : 0); }

    void recent() {
        filter.clear();
        mode.setValue(Mode.RECENT);
    }

    private void reload(boolean reload) {
        background("正在读取本机目录…",reload ? owner::reload : owner::load, workspace -> {
            ready = true;
            owner.refresh();
            selectService(null);
            status("本机目录已加载 · 选择模板或登记环境。导入不会发起连接。");
        });
    }

    @Override void catalogChanged() {
        if (!ready) return;
        loading = true;
        try {
            var state = owner.workspace().snapshot();
            services.getItems().setAll(state.services());
            services.setValue(selected != null && state.services().contains(selected) ? selected : null);
            allowed.getItems().setAll(state.templates().stream().filter(t -> t.risk() == ServiceBinding.Risk.QUERY).toList());
            navigationChanged();
        } finally { loading = false; }
        describePermission();
    }

    void navigationChanged() {
        if (!ready) return;
        var directory = owner.directory();
        navigationWarning.setText(directory.warning);
        show(navigationWarning,!directory.warning.isEmpty());
        recording.setText(directory.navigation.recording() ? "关闭并清空最近记录…" : "开启最近记录");
        clear.setDisable(directory.navigation.recent().isEmpty());
        filter();
    }

    private void filter() {
        if (!ready) return;
        var directory = owner.directory();
        var results = directory.find(mode.getValue(),filter.getText());
        var was = list.getSelectionModel().getSelectedItem();
        list.setPlaceholder(label(directory.empty(mode.getValue(),filter.getText())));
        filtering = true;
        try {
            list.getItems().setAll(results.stream().map(ApiTemplateDirectory.Entry::template).toList());
            if (was != null && list.getItems().contains(was)) list.getSelectionModel().select(was);
            else list.getSelectionModel().selectFirst();
        } finally { filtering = false; }
        list.refresh();
        selection(list.getSelectionModel().getSelectedItem());
        count.setText(results.size()+" / "+directory.size()+" 个版本   ·   双击打开，空格分隔关键词");
    }

    private void selection(ApiTemplate t) {
        var entry = t == null ? null : owner.directory().entry(t);
        favorite.setDisable(entry == null);
        favorite.setText(entry != null && entry.favorite() ? "取消收藏" : "收藏");
        if (!java.util.Objects.equals(previewed,t)) showTemplate(t);
    }

    private void showTemplate(ApiTemplate t) {
        previewed = t;
        preview.setText(t == null ? "" : TemplateFile.write(t));
        preview.positionCaret(0);
        show(templateInfo,t != null);
        if (t == null) {
            example.clear();
            templateInfo.setText("");
            return;
        }
        var sample = t.synthetic();
        String auth = switch (t.auth()) {
            case NONE -> "无鉴权";
            case BEARER -> "Bearer Token";
            case CUSTOM -> "自定义鉴权头  "+t.authName();
            default -> throw new IllegalStateException("模板鉴权类型无效");
        };
        String signing = switch (t.signing().algorithm()) {
            case NONE -> "未签名";
            default -> t.signing().algorithm().toString();
        };
        String path = t.method()+"  "+sample.target();
        templateInfo.setText(path);
        templateInfo.setTooltip(new Tooltip(path));
        templateInfo.getStyleClass().removeAll("method-get","method-post");
        templateInfo.getStyleClass().add("GET".equals(t.method()) ? "method-get" : "method-post");
        String message = t.risk()+"  ·  "+auth+"  ·  "+signing
                +"\n业务请求头  "+(t.headerNames().isEmpty() ? "无" : String.join(", ",t.headerNames()))
                +"\n成功条件  "+(t.response().pointer().isEmpty() ? "未配置" :
                        t.response().pointer()+" = "+t.response().expectedJson())
                +"\n\n"+(sample.body().isEmpty() ? "无请求正文" : JsonMessage.preview(JsonMessage.format(sample.body(),true)));
        example.setText(message);
        example.positionCaret(0);
    }

    private void saveNavigation(UnaryOperator<TemplateNavigation> change,String message) {
        background("正在保存本机导航…",() -> { owner.editNavigation(change); return true; },done -> {
            owner.navigationChanged();
            status(message);
        });
    }

    private void favorite(ApiTemplate template) {
        var entry = owner.directory().entry(template);
        if (entry == null) throw new IllegalArgumentException("模板目录已变化，请重载后重新选择版本");
        boolean add = !entry.favorite();
        saveNavigation(state -> state.favorite(entry.id(),add),(add ? "已收藏 " : "已取消收藏 ")+template.label());
    }

    private void move(ApiTemplate template) {
        var entry = owner.directory().entry(template);
        if (entry == null) throw new IllegalArgumentException("模板目录已变化，请重载后重新选择版本");
        var module = new ComboBox<String>();
        module.setEditable(true);
        module.setId("api-module");
        module.setMaxWidth(Double.MAX_VALUE);
        module.getItems().setAll(owner.directory().navigation.modules().values().stream().distinct().sorted().toList());
        module.setValue(entry.module());
        module.setPromptText("如 供应链/出库，留空移回分组");
        var content = column(label(template.group()+" / "+template.name()+" 的所有版本"),module,
                hint("输入或选择本机模块，最多三级，用 / 分隔。留空移回分组。模块名会保存在本机，请勿填写现场资料。"));
        if (!confirm(this,"整理业务模块",content,"保存位置")) return;
        String path = module.getEditor().getText().strip();
        saveNavigation(state -> state.move(entry.family(),path),"已整理 "+template.name()+" 的所有版本，模板内容与许可未变。");
    }

    private void toggleRecording() {
        boolean enable = !owner.directory().navigation.recording();
        if (!enable && !confirm(this,"关闭并清空最近记录","清空本机最近模板并停止记录。收藏和目录保留。","关闭并清空")) return;
        saveNavigation(state -> state.recording(enable),enable ? "已开启最近记录，只保存最近 "+TemplateNavigation.RECENT_LIMIT
                +" 个模板版本的指纹。" : "已清空并关闭最近记录。");
    }

    private void clearRecent() {
        if (!confirm(this,"清空最近模板","清空本机最近打开的模板列表。以后仍会记录，收藏和目录保留。","清空")) return;
        saveNavigation(TemplateNavigation::clearRecent,"已清空最近模板。");
    }

    private void withTemplate(java.util.function.Consumer<ApiTemplate> action) {
        attempt(() -> {
            var t = list.getSelectionModel().getSelectedItem();
            if (t == null) throw new IllegalArgumentException("请先选择一个模板版本");
            action.accept(t);
        });
    }

    private void importTemplate() {
        Path file = choose(this,"选择 DataCube API 模板或联调包",null);
        if (file != null) openFile(file);
    }

    void openFile(Path file) {
        record Loaded(ApiTemplate template,TemplateBundle bundle,String digest) {}
        background("正在核对文件结构和公开样例…",() -> {
            String text = TemplateFile.loadLocal(file,TemplateBundle.LIMIT);
            if (!TemplateBundle.isBundle(text)) return new Loaded(TemplateFile.read(text),null,"");
            String hash = com.datacube.httpdebug.protocol.SignatureRule.sha256(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return new Loaded(null,TemplateBundle.read(text),hash);
        }, loaded -> {
            if (loaded.bundle() == null) storeTemplate(this,owner,loaded.template(),null);
            else {
                status("已在独立标签打开联调包，请核对后再保存。");
                owner.reviewBundle(loaded.bundle(),loaded.digest());
            }
        });
    }

    private void compareVersions(ApiTemplate template) {
        var panel = new ApiTemplateReview(owner.workspace().snapshot(),template,null);
        confirm(this,"对比版本 · "+template.label(),panel.node(),"看完了",null,720);
    }

    static void storeTemplate(OpsPage page, OpsWorkbench owner, ApiTemplate template, ApiTemplate derivedFrom) {
        var state = owner.workspace().snapshot();
        for (var saved : state.templates()) {
            if (!saved.key().equals(template.key())) continue;
            if (!saved.equals(template)) throw new IllegalArgumentException("同名版本已存在且内容不同，请使用独立版本号");
            page.status("相同模板已在本机，无需重复保存 · "+saved.label());
            return;
        }
        var review = new ApiTemplateReview(state,template,derivedFrom);
        if (!confirm(page,"保存模板 · " + template.label(),column(review.node(),
                hint("请核对「可分享内容」中的名称、路径、字段与成功条件。保存不会更新旧标签或迁移许可。")),
                "保存为独立版本",null,720)) {
            page.status("已取消保存");
            return;
        }
        page.background("正在保存本机模板…", () -> { owner.workspace().addReviewed(template,state); owner.load(); return template; }, saved -> {
            owner.refresh();
            page.status("已保存 " + saved.label() + " · 原标签不变");
        });
    }

    private void exportTemplate(ApiTemplate t) {
        String text = TemplateFile.write(t);
        details.getSelectionModel().select(1);
        if (!confirm(this,"导出可分享模板", "已在右侧展示全部导出内容。请确认不含实际地址、单号或凭据。", "选择新文件")) return;
        Path to = choose(this,"导出到新文件","datacube-api-"+t.shortId()+".json");
        if (to == null) return;
        background("正在写入模板…", () -> { TemplateFile.saveNew(to,text); return true; }, done -> status("模板已导出，未带出现场绑定"));
    }

    private void exportVector(ApiTemplate template) {
        String text = PublicVector.blank(template);
        var preview = view("api-vector-preview","",12);
        preview.setText(text);
        if (!confirm(this,"导出公开对照格式",column(preview,
                hint("请让合作方只填写公开样例、签名原文和预期输出。文件中没有密钥字段。不会导出当前调试数据。")),
                "选择新文件")) return;
        var to = choose(this,"保存为新的对照文件","datacube-vector-"+template.shortId()+".json");
        if (to == null) return;
        background("正在写入对照格式…",() -> { TemplateFile.saveNew(to,text); return true; },
                ok -> status("已导出 "+template.label()+" 的对照格式。收到公开材料后请从「核对样例」载入。"));
    }

    private void selectService(Registration registration) {
        loading = true;
        try {
            selected = registration;
            services.setValue(registration);
            var s = registration == null ? null : registration.service();
            site.setText(s == null ? "" : s.site());
            name.setText(s == null ? "" : s.service());
            address.setText(s == null ? "" : s.baseUrl());
            proxy.setText(s == null ? "" : s.proxy());
            environment.setValue(s == null ? Environment.UNBOUND : s.environment());
            trust(s == null ? "" : s.caFile(),s == null ? "" : s.caSha256());
            links(sql,false,s == null ? "" : s.sqlConnection());
            links(redis,true,s == null ? "" : s.redisConnection());
            describePermission();
        } finally { loading = false; }
    }

    private void links(ComboBox<Link> box, boolean cache, String id) {
        box.getItems().setAll(NONE);
        for (var c : owner.connectionSnapshot.get()) {
            if (cache == (c.type() == DbType.REDIS)) box.getItems().add(new Link(c.id(), c.name()+" · "+c.type()));
        }
        var link = box.getItems().stream().filter(i -> i.id().equals(id)).findFirst().orElse(null);
        box.setValue(link == null ? new Link(id,"连接已不可用，请重新选择") : link);
    }

    private void trust(String path, String digest) {
        caFile = path;
        caHash = digest;
        ca.setText(path.isEmpty() ? "使用 JDK 默认信任库" : "仅信任所选 CA · SHA-256 " + digest);
    }

    private void pickCa() {
        Path path = choose(this,"选择本机 X.509 CA 证书",null);
        if (path == null) return;
        background("正在检查证书…",() -> ServiceTrust.inspect(path),info -> {
            if (confirm(this,"核对受信 CA",info.subject()+"\n到期 "+info.expiresAt()+"\nSHA-256 "+info.fingerprint(),"用于此服务")) {
                trust(path.toString(),info.fingerprint());
                status("CA 已选择，保存环境后生效");
            } else status("未更改信任");
        });
    }

    private ServiceBinding read() {
        return new ServiceBinding(site.getText(),environment.getValue(),name.getText(),address.getText(),proxy.getText(),
                caFile,caHash,sql.getValue().id(),redis.getValue().id());
    }

    private Registration requireSelected() {
        if (selected == null || !read().equals(selected.service()) || !owner.workspace().isCurrent(selected)) {
            throw new IllegalArgumentException("请先选择并保存环境，或重载目录");
        }
        return selected;
    }

    private void editIdentity() {
        var entry = requireSelected();
        var before = owner.identity(entry);
        var next = ApiSiteIdentity.edit(this,entry,before);
        if (next == null || closed()) return;
        if (entry != requireSelected()) throw new IllegalArgumentException("现场已变化，请重新设置");
        owner.updateIdentity(entry,before,next);
        status(next.equals(ApiSiteIdentity.NONE) ? "已清除本窗口的现场标识" :
                "仅在本窗口记住。请打开同一现场的模板，在「请求头」选择「使用现场标识」。");
    }

    private void save() {
        var value = read();
        var old = selected;
        if (old != null && !old.service().key().equals(value.key())) {
            throw new IllegalArgumentException("切换现场、服务别名或环境请先点新建，避免覆盖已有配置");
        }
        if (old != null && !confirm(this,"更新环境绑定",value.caption()+"\n"+value.baseUrl()
                +"\n保存后原签发许可会失效，旧标签须重新绑定。","更新并撤销旧许可")) return;
        background("正在保存环境…",() -> owner.workspace().register(value,old),saved -> {
            owner.refresh();
            selectService(saved);
            status("已保存 " + saved.service().caption() + " · 凭据仍须在请求标签填写");
        });
    }

    private void remove() {
        var entry = requireSelected();
        if (!confirm(this,"移除环境",entry.service().caption()+"\n仅移除本机绑定和许可，不删除接口模板或数据库连接。","移除")) return;
        background("正在移除…",() -> { owner.workspace().remove(entry); return true; },done -> {
            owner.refresh(); selectService(null); status("已移除本机绑定");
        });
    }

    private void describePermission() {
        var t = allowed.getValue();
        permission.setText(selected == null || selected.service().environment() != Environment.PRODUCTION
                ? "仅已保存的生产服务可核准查询。"
                : t == null ? "选择已由现场确认只读的查询模板。" :
                t.method()+" "+t.path()+" · "+(selected.permits(t) ? "已核准" : "未核准"));
    }

    private void grant(boolean enable) {
        var entry = requireSelected();
        var t = allowed.getValue();
        if (t == null) throw new IllegalArgumentException("请先选择明确的查询版本");
        if (entry.service().environment() != Environment.PRODUCTION) throw new IllegalArgumentException("仅用于生产查询许可");
        var detail = view("api-query-review","",10);
        detail.setText(TemplateFile.write(t));
        if (!confirm(this,enable ? "确认生产查询许可" : "撤销生产查询许可",
                column(title(entry.service().caption()),label(entry.service().baseUrl()),detail,
                        hint("仅在业务方已确认此方法和路径无写入影响时核准。更改许可会使旧标签失效。")),
                enable ? "确认只读并核准" : "撤销")) return;
        background("正在更新…",() -> owner.workspace().allowQuery(entry,t,enable),saved -> {
            owner.refresh(); selectService(saved); allowed.setValue(t); describePermission(); status("已更新查询许可");
        });
    }
}
