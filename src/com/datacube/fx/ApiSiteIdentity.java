package com.datacube.fx;

import com.datacube.httpdebug.protocol.RequestRecipe.Header;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace.Registration;
import javafx.scene.Node;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

import static com.datacube.fx.OpsUi.*;

/** Non-secret labels scoped to one window and one exact HTTPS registration. No storage or credential access. */
record ApiSiteIdentity(String tenant,String application) {
    static final ApiSiteIdentity NONE = new ApiSiteIdentity("","");

    ApiSiteIdentity {
        for (String id : List.of(tenant,application)) {
            if (!id.isEmpty() && !id.matches("[a-zA-Z0-9][a-zA-Z0-9_.:-]{0,63}")) {
                throw new IllegalArgumentException("现场标识请使用 1 至 64 位字母、数字或 _ . : -，以字母或数字开头");
            }
        }
    }

    private String value(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "x-tenant-id" -> tenant;
            case "x-app-id" -> application;
            default -> "";
        };
    }

    static boolean supported(ApiTemplate template) {
        return template != null && template.headerNames().stream().anyMatch(name ->
                name.equalsIgnoreCase("X-Tenant-Id") || name.equalsIgnoreCase("X-App-Id"));
    }

    private List<String> names(ApiTemplate template) {
        return template.headerNames().stream().filter(name -> !value(name).isEmpty()).toList();
    }

    String sources(ApiTemplate template) {
        return String.join("、",names(template));
    }

    /** Only fill deliberately empty, declared business fields. Never replace a manual or generated header. */
    List<Header> resolve(ApiTemplate template,List<Header> draft) {
        if (!draft.stream().map(Header::name).toList().equals(template.headerNames())) {
            throw new IllegalArgumentException("请保留模板业务头的原名和顺序");
        }
        if (names(template).isEmpty()) throw new IllegalArgumentException("请先在「环境管理 → 现场标识」填写本版模板所需的标识");
        return draft.stream().map(header -> {
            String id = value(header.name());
            if (id.isEmpty()) return header;
            if (!header.value().isEmpty()) throw new IllegalArgumentException(header.name()+" 已有手填值。请清空该行的值，或改用手填");
            return new Header(header.name(),id);
        }).toList();
    }

    String preview(ApiTemplate template) {
        return names(template).stream().map(name -> name+"  "+value(name)).collect(Collectors.joining("\n"));
    }

    static ApiSiteIdentity edit(Node page,Registration site,ApiSiteIdentity before) {
        var tenant = input("api-identity-tenant","可留空");
        var app = input("api-identity-app","可留空");
        tenant.setText(before.tenant());
        app.setText(before.application());
        var panel = column(label(site.service().caption()+"\n"+site.service().baseUrl()),
                hint("仅用于模板声明的同名业务头。限非保密标识，不能填凭据、密钥或 Token。"),
                field("X-Tenant-Id",tenant),field("X-App-Id",app),
                hint("仅在本窗口记住，两项均留空可清除。每个请求需单独预览并启用。"),
                hint("修改会解绑已启用这些标识的请求页，同时清除这些页的 Token、取 Token 规则和签名密钥。"));
        try {
            if (!confirm(page,"现场标识 · 仅本窗口",panel,"确认更新")) return null;
            return new ApiSiteIdentity(tenant.getText(),app.getText());
        } finally {
            tenant.setText("");
            app.setText("");
        }
    }

    @Override public String toString() { return "本窗口现场标识"; }
}
