package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.runtime.HandoffBrief;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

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
                checkReceipt(root,TemplateFile.read(Files.readString(Path.of(args[4]))));
                checkCapacity(root.resolve("capacity.json"),stock);
            }
            default -> throw new IllegalArgumentException("Unknown exercise step");
        }
        require(installed.snapshot().templates().equals(templates));
        System.out.println("PASS catalog bundle "+args[0]);
    }

    private static void checkReceipt(Path root,ApiTemplate receipt) throws Exception {
        var note = HandoffBrief.read(TemplateFile.loadLocal(root.resolve("receipt.txt"),HandoffBrief.LIMIT));
        require(note.templateCode().equals(receipt.shortId()) && note.risk()==receipt.risk());
        require(note.method().equals(receipt.method()) && note.millis()==20_000 && note.dispatched());
        require(note.next().contains("禁止直接重发") && note.observations().isEmpty());
        System.out.println("PASS legacy CRLF handoff, matching receipt and unknown outcome");
    }

    private static TemplateBundle batch(ApiTemplate t,int first,int count) {
        return new TemplateBundle(IntStream.range(first,first+count)
                .mapToObj(i -> new ApiTemplate(t.group(),t.name(),"9."+i,t.risk(),t.method(),t.path(),t.queryNames(),
                        t.headerNames(),t.bodySchema(),t.auth(),t.authName(),t.signing(),t.response()))
                .map(template -> new TemplateBundle.Item(template,null)).toList());
    }

    private static void checkCapacity(Path path,ApiTemplate stock) throws Exception {
        var catalog = new ApiWorkspace(path);
        // The built-in example already occupies one slot. Leave fifteen out of 256 free.
        for (int start=1;start<=240;start+=16) {
            require(catalog.install(batch(stock,start,16),catalog.snapshot())==16);
        }
        var state = catalog.snapshot();
        require(state.templates().size()==241);
        byte[] before = Files.readAllBytes(path);
        var oversized = batch(stock,241,16);
        try {
            catalog.install(oversized,state);
            throw new AssertionError("Accepted 257 template versions");
        } catch (IllegalArgumentException expected) {
            require(catalog.snapshot()==state && Arrays.equals(before,Files.readAllBytes(path)));
        }
        var last = batch(stock,241,15);
        require(catalog.install(last,state)==15);
        catalog.reload();
        require(catalog.snapshot().templates().size()==256 && catalog.install(last,catalog.snapshot())==0);
        System.out.println("PASS 256 template versions, no partial install on overflow, re-import at capacity");
    }

    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("Installed template bundle, navigation or grant mismatch");
    }
}
