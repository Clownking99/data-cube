package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;
import com.datacube.httpdebug.workspace.TemplateFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import static com.datacube.httpdebug.workspace.ServiceBinding.Environment.PRODUCTION;

/** Test-only module patch shared by two released/preview runtimes. No transport is constructed. */
public final class CatalogRoundTrip {
    private static final ServiceBinding SITE = new ServiceBinding("模拟现场", PRODUCTION, "服务甲",
            "https://example.invalid/fixture", "", "", "", "fixture-sql", "fixture-redis");

    public static void main(String[] args) throws Exception {
        var root = Path.of(args[1]);
        var catalog = new ApiWorkspace(root.resolve("catalog.json"));
        var original = TemplateFile.read(Files.readString(Path.of(args[2])));
        var status = TemplateFile.read(Files.readString(Path.of(args[3])));
        var update = new ApiTemplate(original.group(), original.name(), "2.0", original.risk(),
                original.method(), original.path(), original.queryNames(), original.headerNames(),
                original.bodySchema(), original.auth(), original.authName(), original.signing(), original.response());
        var revision = root.resolve("revision.txt");
        var portable = root.resolve("portable.json");
        switch (args[0]) {
            case "create" -> {
                require(catalog.snapshot().services().isEmpty());
                catalog.add(original);
                var entry = catalog.allowQuery(catalog.register(SITE, null), original, true);
                require(catalog.permit(entry, original).valid());
                Files.writeString(revision, entry.revision().toString());
                Files.writeString(portable, TemplateFile.write(original));
                exportReceipt(root,TemplateFile.read(Files.readString(Path.of(args[4]))));
            }
            case "upgrade", "rollback" -> {
                var entry = catalog.snapshot().find(SITE.key()).orElseThrow();
                require(catalog.snapshot().services().equals(List.of(entry)) && entry.service().equals(SITE));
                require(entry.revision().toString().equals(Files.readString(revision)));
                require(entry.queries().equals(Set.of(original.fingerprint())));
                require(catalog.permit(entry, original).valid());
                require(TemplateFile.read(Files.readString(portable)).equals(original));
                if (args[0].equals("upgrade")) {
                    catalog.add(update);
                    catalog.add(status);
                    Files.writeString(root.resolve("updated.json"), TemplateFile.write(update));
                    Files.writeString(root.resolve("status.json"), TemplateFile.write(status));
                }
                catalog.reload();
                require(catalog.permit(entry, original).valid());
                require(catalog.snapshot().templates().equals(List.of(ApiTemplate.sample(), original, update, status)));
                require(TemplateFile.read(Files.readString(root.resolve("updated.json"))).equals(update));
                require(TemplateFile.read(Files.readString(root.resolve("status.json"))).equals(status));
                denied(catalog, entry, update);
                denied(catalog, entry, status);
                if (args[0].equals("rollback")) {
                    var installed = new ApiWorkspace(root.resolve("from-bundle.json"));
                    require(installed.snapshot().templates().equals(catalog.snapshot().templates()));
                    require(installed.snapshot().services().isEmpty());
                    var oldSite = installed.register(SITE,null);
                    require(oldSite.queries().isEmpty());
                    denied(installed,oldSite,update);
                    catalog.allowQuery(entry, original, false);
                    require(!catalog.validOnDisk(entry));
                }
            }
            case "reopen" -> {
                var entry = catalog.snapshot().find(SITE.key()).orElseThrow();
                require(!entry.revision().toString().equals(Files.readString(revision)));
                require(entry.queries().isEmpty());
                denied(catalog, entry, original);
                var fresh = new ApiWorkspace(root.resolve("fresh.json"));
                for (String file : List.of("portable.json", "updated.json", "status.json")) {
                    fresh.add(TemplateFile.read(Files.readString(root.resolve(file))));
                }
                fresh.reload();
                require(fresh.snapshot().services().isEmpty());
                require(fresh.snapshot().templates().equals(catalog.snapshot().templates()));
                var bound = fresh.register(SITE, null);
                require(bound.queries().isEmpty());
                for (var query : List.of(original, update, status)) denied(fresh, bound, query);
            }
            default -> throw new IllegalArgumentException("Unknown compatibility step");
        }
        System.out.println("PASS catalog " + args[0]);
    }

    // Run the old application's actual formatter. No address or transport is needed.
    private static void exportReceipt(Path root, ApiTemplate receipt) throws Exception {
        var start = Instant.parse("2026-12-18T02:25:03.260Z");
        var request = receipt.synthetic().freeze("",start,"pilot-only",
                new RequestRecipe.Authorization("example","example",null));
        var exchange = new ExchangeResult(start,20_000,0,ExchangeResult.State.TIMEOUT,true,true,
                RequestRecipe.Business.UNKNOWN,ExchangeResult.Snapshot.from(request),"","",0);
        var text = exchange.handoff(ServiceBinding.Environment.TEST,receipt.risk(),receipt.shortId());
        require(!text.contains("example") && !text.contains("pilot-only") && !text.contains(receipt.path()));
        TemplateFile.saveNew(root.resolve("receipt.txt"),text.replace("\n","\r\n")+"\r\n");
    }

    private static void denied(ApiWorkspace catalog, ApiWorkspace.Registration entry, ApiTemplate template) {
        require(!entry.permits(template));
        try {
            catalog.permit(entry, template);
            throw new AssertionError("Unexpected production permit");
        } catch (IllegalArgumentException expected) {
            require(catalog.validOnDisk(entry) && catalog.snapshot().templates().contains(template));
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError("Catalog compatibility mismatch");
    }
}
