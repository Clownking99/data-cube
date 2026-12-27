package com.datacube.httpdebug.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Test-only. The legacy runtime sees only the installed catalog. It cannot read or run this driver. */
public final class CatalogBundleCheck {
    private CatalogBundleCheck() {}

    public static void main(String[] args) throws Exception {
        var root = Path.of(args[1]);
        var source = new ApiWorkspace(root.resolve("catalog.json"));
        var templates = source.snapshot().templates();
        var stock = templates.get(1);
        var selected = templates.get(2);
        var path = root.resolve("from-bundle.json");
        var installed = new ApiWorkspace(path);
        var bundleFile = root.resolve("package.json");
        switch (args[0]) {
            case "pack" -> {
                var bundle = new TemplateBundle(templates.stream().map(t -> new TemplateBundle.Item(t,null)).toList());
                bundle.saveNew(bundleFile);
                require(3 == installed.install(TemplateBundle.read(Files.readString(bundleFile)),installed.snapshot()));
                require(installed.snapshot().services().isEmpty());
                TemplateNavigation.update(path,n -> n.favorite(selected.fingerprint(),true)
                        .move(TemplateNavigation.family(stock),"演练/库存").opened(stock.fingerprint()));
            }
            case "verify" -> {
                var state = installed.snapshot();
                require(state.services().size()==1 && state.services().getFirst().queries().isEmpty());
                require(0 == installed.install(TemplateBundle.read(Files.readString(bundleFile)),state));
                require(installed.snapshot()==state);
                var nav = TemplateNavigation.read(path);
                require(nav.recent().equals(List.of(stock.fingerprint())));
                require(nav.favorites().equals(Set.of(selected.fingerprint())));
                require(nav.modules().get(TemplateNavigation.family(selected)).equals("演练/库存"));
                require(!state.services().getFirst().permits(selected));
            }
            default -> throw new IllegalArgumentException("Unknown exercise step");
        }
        require(installed.snapshot().templates().equals(templates));
        System.out.println("PASS catalog bundle "+args[0]);
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Installed template bundle, navigation or grant mismatch");
    }
}
