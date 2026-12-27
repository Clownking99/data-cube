package com.datacube.httpdebug.workspace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.datacube.httpdebug.workspace.TemplateNavigation.*;
import static org.junit.jupiter.api.Assertions.*;

class TemplateNavigationTest {
    @TempDir Path root;

    @Test void navigationDoesNotTouchTheWorkspaceOrInvalidateTheApprovedVersion() throws Exception {
        Path catalog = root.resolve("ops.json");
        var book = new ApiWorkspace(catalog);
        var t = ApiTemplate.sample();
        var entry = book.register(new ServiceBinding("客户甲",ServiceBinding.Environment.PRODUCTION,
                "网关","https://service.example.invalid","","","","site-db","site-cache"),null);
        var approved = book.allowQuery(entry,t,true);
        var permit = book.permit(approved,t);
        var bytes = Files.readAllBytes(catalog);
        assertEquals(EMPTY,read(catalog));
        assertFalse(Files.exists(file(catalog)));
        var saved = update(catalog,n -> n.favorite(t.fingerprint(),true).move(family(t),"采购/订单").opened(t.fingerprint()));
        assertEquals(saved,read(catalog));
        assertArrayEquals(bytes,Files.readAllBytes(catalog));
        assertTrue(permit.valid());
        assertTrue(new ApiWorkspace(catalog).isCurrent(approved));
        assertEquals(EMPTY,read(root.resolve("other.json")));
        String local = Files.readString(file(catalog));
        assertTrue(local.contains(t.fingerprint()) && local.contains("采购/订单"));
        for (String field : List.of("客户甲","service.example.invalid","site-db","site-cache",approved.revision().toString(),
                t.name(),t.group(),t.path(),t.authName().isBlank() ? "Authorization" : t.authName(),"query","headers","bodyTypes")) {
            assertFalse(local.contains(field),field);
        }
    }

    @Test void recentIsBoundedDistinctAndLatestWindowSettingsWin() throws Exception {
        Path catalog = root.resolve("ops.json");
        String favorite = "c".repeat(64);
        var saved = update(catalog,n -> n.favorite(favorite,true).move(favorite,"出入库"));
        for (int i=0; i<RECENT_LIMIT+3; i++) {
            String id = "%064x".formatted(i);
            saved = update(catalog,n -> n.opened(id));
        }
        assertEquals(RECENT_LIMIT,saved.recent().size());
        assertEquals("%064x".formatted(3),saved.recent().getLast());
        String old = saved.recent().getLast();
        saved = update(catalog,n -> n.opened(old));
        assertEquals(old,saved.recent().getFirst());
        assertEquals(RECENT_LIMIT,saved.recent().size());
        var cleared = update(catalog,TemplateNavigation::clearRecent);
        assertTrue(cleared.recent().isEmpty() && cleared.recording());
        var disabled = update(catalog,n -> n.opened(old).recording(false));
        assertTrue(disabled.recent().isEmpty());
        assertEquals(disabled,update(catalog,n -> n.opened(old)));
        assertEquals(Set.of(favorite),disabled.favorites());
        assertEquals("出入库",disabled.modules().get(favorite));
        var reenabled = update(catalog,n -> n.recording(true).favorite(favorite,false).move(favorite,""));
        assertEquals(EMPTY,reenabled);
        assertFalse(Files.exists(catalog));
    }

    @Test void rejectsAmbiguousPathsIdsAndImpossibleHistory() {
        String id = "a".repeat(64);
        for (String path : List.of("A//B","../文件","D:/文件","A/B/C/D"," 资料","资料 ","/A","A/","A\\B","x".repeat(49))) {
            assertThrows(IllegalArgumentException.class,() -> EMPTY.move(id,path),path);
        }
        for (String bad : List.of("not-an-id","a".repeat(63),"A".repeat(64))) {
            assertThrows(IllegalArgumentException.class,() -> EMPTY.opened(bad));
        }
        assertThrows(IllegalArgumentException.class,() -> new TemplateNavigation(true,List.of(id,id),Set.of(),Map.of()));
        assertThrows(IllegalArgumentException.class,() -> new TemplateNavigation(false,List.of(id),Set.of(),Map.of()));
    }

    @Test void malformedOversizeAndContendedFilesAreNeverSilentlyReplaced() throws Exception {
        Path catalog = root.resolve("ops.json"), sidecar = file(catalog);
        var id = "b".repeat(64);
        update(catalog,n -> n.opened(id));
        String raw = Files.readString(sidecar);
        Path lock = sidecar.resolveSibling(sidecar.getFileName()+".lock");
        try (var channel=FileChannel.open(lock,StandardOpenOption.WRITE); var held=channel.lock()) {
            assertTrue(held.isValid());
            assertThrows(IOException.class,() -> update(catalog,n -> n.recording(false)));
            assertEquals(raw,Files.readString(sidecar));
        }
        for (String invalid : List.of("{}",raw+"{}",raw.replace("navigation/1","navigation/2"),
                raw.replace("\"format\"","\"extra\":null,\"format\""),raw.replace("true","\"true\""),
                raw.replace("true","false"),raw.replace(id,"bad"),"x".repeat(256*1024+1))) {
            Files.writeString(sidecar,invalid);
            assertThrows(IOException.class,() -> read(catalog));
            assertThrows(IOException.class,() -> update(catalog,n -> n.favorite(id,true)));
            assertEquals(invalid,Files.readString(sidecar));
            assertEquals(List.of(ApiTemplate.sample()),new ApiWorkspace(catalog).snapshot().templates());
        }
    }
}
