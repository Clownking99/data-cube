package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static com.datacube.httpdebug.workspace.TemplateBundle.*;
import static org.junit.jupiter.api.Assertions.*;

class TemplateBundleTest {
    @TempDir Path dir;
    private static final ApiTemplate CURRENT = ApiTemplate.sample();

    private static ApiTemplate version(String version) {
        return ApiTemplate.capture(CURRENT.group(),CURRENT.name(),version,CURRENT.risk(),CURRENT.synthetic());
    }

    private static String fixture(ApiTemplate template) {
        var object = (ObjectNode)JsonMessage.parse(PublicVector.blank(template));
        object.put("bodyUtf8",PublicSample.BODY).put("expectedInput",PublicSample.EXPECTED_INPUT)
                .put("expectedOutput",PublicSample.EXPECTED_SIGNATURE);
        object.putArray("headers").addObject().put("name","X-Tenant-Id").put("value","east-01");
        return object.toString();
    }

    @Test void shippedExerciseContainsTheThreeIndividualTemplatesAndOnlyTheirAuthorizedFixture() throws Exception {
        Path examples = Path.of("docs/product/intranet-toolbox/examples");
        String raw = TemplateFile.loadLocal(examples.resolve("practice-bundle.json"),LIMIT);
        var bundle = read(raw);
        assertEquals(3,bundle.items().size());
        int i=0;
        for (String file : List.of("01-outbound.json","02-stock.json","03-receipt.json")) {
            var t = TemplateFile.read(TemplateFile.loadLocal(examples.resolve(file),TemplateFile.LIMIT));
            assertEquals(t,bundle.items().get(i).template());
            if (i++ > 0) assertNull(bundle.items().get(i-1).vector());
        }
        String vector = TemplateFile.loadLocal(examples.resolve("04-outbound-vector.json"),PublicVector.LIMIT);
        var t = bundle.items().getFirst().template();
        assertEquals(readVector(t,vector),readVector(t,raw));
        assertThrows(IllegalArgumentException.class,() -> readVector(CURRENT,raw));
        assertThrows(IllegalArgumentException.class,() -> readVector(bundle.items().getLast().template(),raw));
    }

    @Test void exactPublicFixtureOnlyAndARealKeyIsNeverPackedOrInherited() throws Exception {
        var node = (ObjectNode)JsonMessage.parse(fixture(CURRENT));
        node.put("prefix","/site").put("expectedInput","line-one\r\nline-two\n  ")
                .put("bodyUtf8",PublicSample.BODY.replace("\n","\r\n")+" ");
        var item = new Item(CURRENT,node.toString());
        var bundle = new TemplateBundle(List.of(item,new Item(version("3"),null)));
        assertTrue(isBundle(bundle.content()));
        assertFalse(isBundle(item.publicJson()));
        assertFalse(isBundle(TemplateFile.write(CURRENT)));
        assertFalse(bundle.content().contains("DataCube-public-fixture"));
        var file = dir.resolve("bundle.json");
        bundle.saveNew(file);
        var restored = read(Files.readString(file));
        assertEquals(bundle.content(),restored.content());
        assertEquals(bundle.sha256(),SignatureRule.sha256(Files.readAllBytes(file)));
        assertThrows(FileAlreadyExistsException.class,() -> bundle.saveNew(file));
        assertEquals(bundle.content(),Files.readString(file));
        var vector = readVector(CURRENT,restored.content());
        assertEquals(item.vector(),vector);
        assertEquals("line-one\r\nline-two\n  ",vector.expectedInput());
        assertTrue(vector.request().body().endsWith(" "));
        assertEquals(RequestRecipe.Auth.NONE,vector.request().auth());
        assertTrue(vector.request().target().startsWith("/site/"));
        assertFalse(item.toString().contains("east-01"));
        assertThrows(IllegalArgumentException.class,() -> new Item(CURRENT,PublicVector.blank(CURRENT)));
        assertThrows(IllegalArgumentException.class,() -> new Item(version("3"),fixture(CURRENT)));
        assertThrows(IllegalArgumentException.class,() -> new Item(CURRENT,node.put("secret","forbidden").toString()));
    }

    @Test void importOnlyAddsNewTemplatesAndDoesNotInstallVectorsOrExtendAnApproval() throws Exception {
        Path file = dir.resolve("book.json");
        var book = new ApiWorkspace(file);
        var service = new ServiceBinding("甲",ServiceBinding.Environment.PRODUCTION,"服务",
                "https://private.example.invalid/base","","","","local-db","local-redis");
        var site = book.allowQuery(book.register(service,null),CURRENT,true);
        var next = version("2.2");
        var bundle = new TemplateBundle(List.of(new Item(CURRENT,fixture(CURRENT)),new Item(next,null)));
        assertEquals(Status.SAME,bundle.items().getFirst().status(book.snapshot()));
        assertEquals(Status.NEW,bundle.items().getLast().status(book.snapshot()));
        assertEquals(1,book.install(bundle,book.snapshot()));
        var persisted = Files.readAllBytes(file);
        assertEquals(0,book.install(bundle,book.snapshot()));
        assertArrayEquals(persisted,Files.readAllBytes(file));
        var reopened = new ApiWorkspace(file);
        assertEquals(List.of(CURRENT,next),reopened.snapshot().templates());
        assertEquals(List.of(site),reopened.snapshot().services());
        assertTrue(reopened.permit(site,CURRENT).valid());
        assertThrows(IllegalArgumentException.class,() -> reopened.permit(site,next));
        for (String privateValue : List.of("private.example.invalid","local-db","local-redis",site.revision().toString())) {
            assertFalse(bundle.content().contains(privateValue));
        }
        for (String value : List.of("east-01","OUT-0268",PublicSample.EXPECTED_SIGNATURE,"expectedInput")) {
            assertFalse(Files.readString(file).contains(value),value);
        }
    }

    @Test void conflictsAndStaleSnapshotsCannotInstallEvenTheFirstEntry() throws Exception {
        var file = dir.resolve("catalog.json");
        var book = new ApiWorkspace(file);
        var state = book.snapshot();
        var conflict = ApiTemplate.capture(CURRENT.group(),CURRENT.name(),CURRENT.version(),ServiceBinding.Risk.WRITE,CURRENT.synthetic());
        var newer = new Item(version("4"),null);
        var invalid = new TemplateBundle(List.of(newer,new Item(conflict,null)));
        assertEquals(Status.CONFLICT,invalid.items().getLast().status(state));
        assertThrows(IllegalArgumentException.class,() -> book.install(invalid,state));
        assertFalse(Files.exists(file));
        assertSame(state,book.snapshot());
        var valid = new TemplateBundle(List.of(newer));
        book.add(version("3.0"));
        assertThrows(IllegalArgumentException.class,() -> book.install(valid,state));
        var changed = new ApiWorkspace(file);
        changed.add(version("3.1"));
        var disk = Files.readAllBytes(file);
        assertThrows(IOException.class,() -> book.install(valid,book.snapshot()));
        assertArrayEquals(disk,Files.readAllBytes(file));
        assertFalse(book.snapshot().templates().contains(newer.template()));
        assertFalse(new ApiWorkspace(file).snapshot().templates().contains(newer.template()));
    }

    @Test void changedDigestUnknownFieldsCrossVersionAndExtraInstructionsFailEvenWithRecomputedChecksum() {
        var item = new Item(CURRENT,fixture(CURRENT));
        var valid = new TemplateBundle(List.of(item));
        assertThrows(IllegalArgumentException.class,() -> new TemplateBundle(List.of()));
        assertThrows(IllegalArgumentException.class,() -> new TemplateBundle(List.of(item,item)));
        assertThrows(IllegalArgumentException.class,() -> new TemplateBundle(Collections.nCopies(MAX_ITEMS+1,item)));
        assertThrows(IllegalArgumentException.class,() -> read(" ".repeat(LIMIT+1)));
        assertThrows(IllegalArgumentException.class,() -> read(valid.content()+"{}"));
        assertThrows(IllegalArgumentException.class,() -> read(valid.content().replace("east-01","east-02")));
        assertThrows(IllegalArgumentException.class,() -> read(valid.content().replace("api-bundle/1","api-bundle/2")));
        for (String change : List.of("url","file","credential","script","site","permission","other-template","bad-check")) {
            var tree = (ObjectNode)JsonMessage.parse(valid.content());
            var row = (ObjectNode)tree.get("items").get(0);
            switch (change) {
                case "url" -> tree.put(change,"https://example.invalid");
                case "credential" -> ((ObjectNode)row.get("vector")).put(change,"not-a-key");
                case "other-template" -> ((ObjectNode)row.get("vector")).put("template",version("2.9").fingerprint());
                case "bad-check" -> ((ObjectNode)row.get("template").get("publicExample")).put("result","other");
                default -> row.put(change,"extra-field");
            }
            tree.put("itemsSha256",SignatureRule.sha256(JsonMessage.utf8(tree.get("items").toString(),LIMIT)));
            assertThrows(IllegalArgumentException.class,() -> read(tree.toString()),change);
        }
    }
}
