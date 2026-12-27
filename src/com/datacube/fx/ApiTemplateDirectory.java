package com.datacube.fx;

import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.TemplateNavigation;
import java.util.*;

/** Prepared on the catalog worker. Filtering never rebuilds a signature or indexes site/request values. */
final class ApiTemplateDirectory {
    enum Mode {
        ALL("全部"), FAVORITES("收藏"), RECENT("最近");
        private final String caption;
        Mode(String caption) { this.caption = caption; }
        @Override public String toString() { return caption; }
    }

    record Entry(ApiTemplate template, String id, String family, String module, boolean favorite, String search) {
        String mark() { return favorite ? "★ " : ""; }
        String location() { return template.group()+(module.isEmpty() ? "" : " / "+module.replace("/"," / ")); }
        String details() {
            return location()+" / "+template.name()+"  v"+template.version()+"\n"
                    +template.method()+"  "+template.path()+"\n"+template.risk()+"   ·   "+id.substring(0,12);
        }
    }

    static final ApiTemplateDirectory EMPTY = new ApiTemplateDirectory(List.of(),TemplateNavigation.EMPTY,"",null);
    final TemplateNavigation navigation;
    final String warning;
    private final List<ApiTemplate> templates;
    private final Map<ApiTemplate,Entry> index = new LinkedHashMap<>();
    private final List<Entry> recent;

    ApiTemplateDirectory(List<ApiTemplate> templates, TemplateNavigation navigation,
                         String warning, ApiTemplateDirectory previous) {
        this.templates = List.copyOf(templates);
        this.navigation = navigation;
        this.warning = warning;
        var ids = new HashMap<String,Entry>();
        for (ApiTemplate t : templates) {
            var old = previous == null ? null : previous.entry(t);
            String id = old == null ? t.fingerprint() : old.id();
            String family = old == null ? TemplateNavigation.family(t) : old.family();
            String module = navigation.modules().getOrDefault(family,"");
            boolean favorite = navigation.favorites().contains(id);
            String fields = String.join(" ",t.label(),module,t.path(),t.method(),t.risk().toString(),
                    t.auth().name(),t.authName(),t.signing().algorithm().name(),String.join(" ",t.queryNames()),
                    String.join(" ",t.headerNames()),id).toLowerCase(Locale.ROOT);
            var entry = new Entry(t,id,family,module,favorite,fields);
            ids.put(id,entry);
            index.put(t,entry);
        }
        recent = navigation.recent().stream().map(ids::get).filter(Objects::nonNull).toList();
    }

    boolean matches(List<ApiTemplate> templates) { return this.templates.equals(templates); }
    Entry entry(ApiTemplate template) { return index.get(template); }
    List<Entry> recent() { return recent; }
    int size() { return index.size(); }

    List<Entry> find(Mode mode,String text) {
        String[] words = text.strip().toLowerCase(Locale.ROOT).split("(?U)\\s+");
        Collection<Entry> source = mode == Mode.RECENT ? recent : index.values();
        return source.stream().filter(row -> {
            if (mode == Mode.FAVORITES && !row.favorite()) return false;
            for (String word : words) if (!row.search().contains(word)) return false;
            return true;
        }).toList();
    }

    String empty(Mode mode,String search) {
        if (!search.isBlank()) return "没有匹配项，试试减少关键词";
        return switch (mode) {
            case ALL -> "暂无模板，可从文件导入";
            case FAVORITES -> "还没有收藏，在模板管理中选择一个版本加入收藏";
            case RECENT -> navigation.recording() ? "还没有最近打开的模板" : "已关闭最近记录";
        };
    }
}
