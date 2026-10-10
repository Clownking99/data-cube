package com.datacube.agent.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.datacube.agent.config.AgentConfigurationException.Code.*;
import static com.datacube.agent.config.AgentSettings.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentConfigurationServiceTest {
    private static final String KEY="SYNTHETIC-ONLY-key-雪-4132";
    @TempDir Path directory;

    static class FakeProtector implements SecretProtector {
        boolean failProtect,failUnprotect,oversized;
        int protectedCalls;
        byte[] observedPlain;
        @Override public String scheme() { return "synthetic-test-only"; }
        @Override public byte[] protect(byte[] bytes) {
            protectedCalls++; observedPlain=bytes;
            if (failProtect) throw new IllegalStateException(KEY,new IOException(KEY));
            if (oversized) return new byte[SecretEnvelope.MAX_PROTECTED_BYTES+1];
            return xor(bytes);
        }
        @Override public byte[] unprotect(byte[] bytes) {
            if (failUnprotect) throw new IllegalStateException(KEY,new IOException(KEY));
            return xor(bytes);
        }
        private static byte[] xor(byte[] bytes) {
            byte[] copy=bytes.clone(); for (int i=0;i<copy.length;i++) copy[i]^=0x5A; return copy;
        }
        @Override public String toString() { return "FakeProtector[redacted]"; }
    }

    private Path file() { return directory.resolve("explicit-synthetic-agent.properties"); }
    private AgentConfigurationService open(FakeProtector protector) { return new AgentConfigurationService(file(),protector); }
    private AgentConfigurationService.View replace(AgentConfigurationService service,AgentSettings settings) {
        try (var change=SecretChange.replace(KEY.toCharArray())) { return service.save(service.view().revision(),settings,change); }
    }
    private static void safeError(AgentConfigurationException failure) {
        var writer=new StringWriter(); failure.printStackTrace(new PrintWriter(writer));
        assertFalse(writer.toString().contains(KEY)); assertNull(failure.getCause()); assertEquals(0,failure.getSuppressed().length);
    }

    @Test void missingFileIsUnconfiguredButDamagedAndUnreadableAreErrors() throws Exception {
        var protector=new FakeProtector();
        try (var service=open(protector)) { assertTrue(service.view().settings().isEmpty()); assertFalse(service.view().keyAvailable()); }
        Files.writeString(file(),"broken=not-a-configuration");
        assertEquals(CORRUPT_CONFIGURATION,assertThrows(AgentConfigurationException.class,() -> open(protector)).code());
        var io=new AtomicConfigurationStore.NioFileOps() {
            @Override public byte[] read(Path p) throws IOException { throw new IOException(KEY); }
        };
        var error=assertThrows(AgentConfigurationException.class,() -> new AgentConfigurationService(new AtomicConfigurationStore(file(),io),new ConfigurationCodec(),protector));
        assertEquals(CONFIG_IO,error.code()); safeError(error); assertEquals(0,protector.protectedCalls);
    }

    @Test void sessionNeverPersistsKeyAndReloadRequiresInput() throws Exception {
        var protector=new FakeProtector();
        try (var service=open(protector)) {
            replace(service,AgentSettingsTest.settings(KeyMode.SESSION));
            var snapshot=service.snapshot(); assertArrayEquals(KEY.toCharArray(),snapshot.copyKey());
            assertFalse(Files.readString(file()).contains(KEY));
            var stored=new ConfigurationCodec().decode(Files.readAllBytes(file()));
            assertEquals(0,stored.payload.length); assertEquals("",stored.scheme);
            service.reload(); assertFalse(snapshot.isCurrent()); assertFalse(service.view().keyAvailable());
            assertEquals(SECRET_UNAVAILABLE,assertThrows(AgentConfigurationException.class,() -> service.snapshot().copyKey()).code());
        }
        try (var reloaded=open(protector)) { assertFalse(reloaded.view().keyAvailable()); }
        assertEquals(0,protector.protectedCalls);
    }

    @Test void persistentRoundTripBindsConfigAndEndpointAndWipesBoundaryArray() throws Exception {
        var protector=new FakeProtector();
        try (var service=open(protector)) {
            replace(service,AgentSettingsTest.settings(KeyMode.PERSISTENT));
            assertFalse(Files.readString(file()).contains(KEY));
            assertTrue(allZero(protector.observedPlain));
        }
        try (var service=open(protector)) { assertArrayEquals(KEY.toCharArray(),service.snapshot().copyKey()); }
        var codec=new ConfigurationCodec(); var stored=codec.decode(Files.readAllBytes(file()));
        for (String endpoint:List.of("https://another.invalid/api","https://example.invalid/different-base")) {
            var changed=withModel(stored.settings,AgentSettingsTest.model("model-one",endpoint,Protocol.RESPONSES,"synthetic-model"));
            Files.write(file(),codec.encode(new ConfigurationCodec.Stored(changed,stored.scheme,stored.payload)));
            try (var unavailable=open(protector)) {
                assertEquals(AgentConfigurationService.KeyStatus.BINDING_MISMATCH,unavailable.view().keyStatus());
                assertEquals(SECRET_BINDING_MISMATCH,assertThrows(AgentConfigurationException.class,() -> unavailable.snapshot().copyKey()).code());
            }
        }
        var changedId=withModel(stored.settings,AgentSettingsTest.model("other-config","https://example.invalid/api",Protocol.RESPONSES,"synthetic-model"));
        Files.write(file(),codec.encode(new ConfigurationCodec.Stored(changedId,stored.scheme,stored.payload)));
        try (var unavailable=open(protector)) { assertEquals(AgentConfigurationService.KeyStatus.BINDING_MISMATCH,unavailable.view().keyStatus()); }
    }

    @Test void endpointChangeCannotKeepSessionOrPersistentKeyAndFailureDoesNotPublish() throws Exception {
        for (KeyMode mode:List.of(KeyMode.SESSION,KeyMode.PERSISTENT)) {
            Files.deleteIfExists(file());
            try (var service=open(new FakeProtector())) {
                var original=replace(service,AgentSettingsTest.settings(mode)); byte[] before=Files.readAllBytes(file());
                var snapshot=service.snapshot();
                var changed=withModel(original.settings().orElseThrow(),AgentSettingsTest.model("model-one","https://other.invalid/api",Protocol.RESPONSES,"m"));
                try (var keep=SecretChange.keep()) {
                    assertEquals(KEY_REPLACEMENT_REQUIRED,assertThrows(AgentConfigurationException.class,() -> service.save(original.revision(),changed,keep)).code());
                }
                assertEquals(original,service.view()); assertTrue(snapshot.isCurrent()); assertArrayEquals(before,Files.readAllBytes(file()));
                replace(service,changed); assertFalse(snapshot.isCurrent()); assertArrayEquals(KEY.toCharArray(),service.snapshot().copyKey());
            }
        }
    }

    @Test void persistentSessionNoneConversionsRemoveOldDiskPayload() throws Exception {
        var protector=new FakeProtector();
        try (var service=open(protector)) {
            replace(service,AgentSettingsTest.settings(KeyMode.SESSION));
            try (var keep=SecretChange.keep()) { service.save(service.view().revision(),AgentSettingsTest.settings(KeyMode.PERSISTENT),keep); }
            assertTrue(new ConfigurationCodec().decode(Files.readAllBytes(file())).payload.length>0);
            try (var keep=SecretChange.keep()) { service.save(service.view().revision(),AgentSettingsTest.settings(KeyMode.SESSION),keep); }
            assertEquals(0,new ConfigurationCodec().decode(Files.readAllBytes(file())).payload.length);
            assertTrue(service.view().keyAvailable());
            try (var clear=SecretChange.clear()) { service.save(service.view().revision(),AgentSettingsTest.settings(KeyMode.NONE),clear); }
            assertEquals(0,new ConfigurationCodec().decode(Files.readAllBytes(file())).payload.length);
            assertFalse(service.view().keyAvailable());
        }
    }

    @Test void protectorAndSerializationFailurePreserveBytesStateAndSafeErrors() throws Exception {
        var protector=new FakeProtector();
        try (var service=open(protector)) {
            var beforeView=replace(service,AgentSettingsTest.settings(KeyMode.SESSION)); byte[] before=Files.readAllBytes(file());
            protector.failProtect=true;
            var failed=assertThrows(AgentConfigurationException.class,() -> replace(service,AgentSettingsTest.settings(KeyMode.PERSISTENT)));
            assertEquals(PROTECTION_FAILED,failed.code()); safeError(failed);
            assertArrayEquals(before,Files.readAllBytes(file())); assertEquals(beforeView,service.view());
            protector.failProtect=false; protector.oversized=true;
            safeError(assertThrows(AgentConfigurationException.class,() -> replace(service,AgentSettingsTest.settings(KeyMode.PERSISTENT))));
            assertArrayEquals(before,Files.readAllBytes(file())); assertEquals(beforeView,service.view());
            try (var files=Files.list(directory)) { assertEquals(1,files.count()); }
        }
    }

    @Test void unavailableKeyReloadPublishesRecoveryStatusButMalformedReloadKeepsState() throws Exception {
        var protector=new FakeProtector();
        try (var service=open(protector)) {
            var view=replace(service,AgentSettingsTest.settings(KeyMode.PERSISTENT)); var run=service.snapshot();
            protector.failUnprotect=true;
            var unavailable=service.reload();
            assertEquals(AgentConfigurationService.KeyStatus.UNAVAILABLE,unavailable.keyStatus());
            assertEquals(view.settings(),unavailable.settings()); assertFalse(run.isCurrent());
            safeError(assertThrows(AgentConfigurationException.class,() -> service.snapshot().copyKey()));
            Files.writeString(file(),"broken");
            assertThrows(AgentConfigurationException.class,service::reload); assertEquals(unavailable,service.view());
        }
    }

    @Test void unavailablePersistentKeyCanOnlyBeExplicitlyReplacedOrCleared() throws Exception {
        var protector=new FakeProtector();
        try (var seed=open(protector)) { replace(seed,AgentSettingsTest.settings(KeyMode.PERSISTENT)); }
        byte[] original=Files.readAllBytes(file()); protector.failUnprotect=true;
        try (var recovery=open(protector)) {
            assertEquals(AgentConfigurationService.KeyStatus.UNAVAILABLE,recovery.view().keyStatus());
            assertEquals(java.util.Optional.of(PROTECTION_FAILED),recovery.view().keyError());
            for (KeyMode mode:List.of(KeyMode.PERSISTENT,KeyMode.SESSION)) {
                try (var keep=SecretChange.keep()) { assertEquals(SECRET_UNAVAILABLE,assertThrows(AgentConfigurationException.class,
                        () -> recovery.save(recovery.view().revision(),AgentSettingsTest.settings(mode),keep)).code()); }
                assertArrayEquals(original,Files.readAllBytes(file()));
            }
            replace(recovery,AgentSettingsTest.settings(KeyMode.SESSION));
            assertTrue(recovery.view().keyAvailable()); assertEquals(0,new ConfigurationCodec().decode(Files.readAllBytes(file())).payload.length);
        }
        protector.failUnprotect=false;
        try (var seed=open(protector)) { replace(seed,AgentSettingsTest.settings(KeyMode.PERSISTENT)); }
        protector.failUnprotect=true;
        try (var recovery=open(protector); var clear=SecretChange.clear()) {
            recovery.save(recovery.view().revision(),AgentSettingsTest.settings(KeyMode.NONE),clear);
            assertFalse(recovery.view().keyAvailable()); assertEquals(0,new ConfigurationCodec().decode(Files.readAllBytes(file())).payload.length);
        }
    }

    @Test void cleanupFailureIsVisibleWithoutMaskingPrimaryOrLeakingCause() throws Exception {
        var protector=new FakeProtector();
        try (var seed=open(protector)) { replace(seed,AgentSettingsTest.settings(KeyMode.SESSION)); }
        byte[] before=Files.readAllBytes(file());
        var io=new AtomicConfigurationStore.NioFileOps() {
            @Override public void write(Path path,byte[] bytes) throws IOException { throw new IOException(KEY); }
            @Override public void delete(Path path) throws IOException { throw new IOException(KEY); }
        };
        try (var service=new AgentConfigurationService(new AtomicConfigurationStore(file(),io),new ConfigurationCodec(),protector)) {
            var error=assertThrows(AgentConfigurationException.class,() -> replace(service,AgentSettingsTest.settings(KeyMode.SESSION)));
            assertEquals(CONFIG_IO,error.code()); safeError(error);
            assertEquals(AgentConfigurationService.CleanupStatus.FAILED,service.lastCleanupStatus()); assertArrayEquals(before,Files.readAllBytes(file()));
        }
    }

    @Test void atomicWriteFaultsPreserveOldBytesAndOnlyDeleteOwnedTemporary() throws Exception {
        var protector=new FakeProtector();
        try (var seed=open(protector)) { replace(seed,AgentSettingsTest.settings(KeyMode.SESSION)); }
        byte[] before=Files.readAllBytes(file()); Path unrelated=directory.resolve("unrelated.tmp"); Files.writeString(unrelated,"keep");
        for (String fault:List.of("create","write","replace","atomic")) {
            var io=new AtomicConfigurationStore.NioFileOps() {
                @Override public Path createTemp(Path parent) throws IOException {
                    if (fault.equals("create")) throw new IOException(KEY); return super.createTemp(parent);
                }
                @Override public void write(Path p,byte[] bytes) throws IOException {
                    if (fault.equals("write")) { Files.write(p,new byte[]{1}); throw new IOException(KEY); }
                    super.write(p,bytes);
                }
                @Override public void replace(Path source,Path target) throws IOException {
                    if (fault.equals("atomic")) throw new AtomicMoveNotSupportedException(source.toString(),target.toString(),KEY);
                    throw new IOException(KEY);
                }
            };
            try (var service=new AgentConfigurationService(new AtomicConfigurationStore(file(),io),new ConfigurationCodec(),protector)) {
                var current=service.view();
                var error=assertThrows(AgentConfigurationException.class,() -> replace(service,AgentSettingsTest.settings(KeyMode.PERSISTENT)),fault);
                safeError(error); assertEquals(current,service.view()); assertArrayEquals(before,Files.readAllBytes(file()));
                assertEquals("keep",Files.readString(unrelated));
                try (var files=Files.list(directory)) { assertEquals(2,files.count()); }
            }
        }
    }

    @Test void staleRevisionExternalChangeAndTwoStoresRejectLostUpdates() throws Exception {
        var protector=new FakeProtector();
        try (var first=open(protector); var second=open(protector)) {
            long old=first.view().revision(); replace(first,AgentSettingsTest.settings(KeyMode.SESSION));
            try (var keep=SecretChange.keep()) {
                assertEquals(CONFLICT,assertThrows(AgentConfigurationException.class,() -> first.save(old,AgentSettingsTest.settings(KeyMode.SESSION),keep)).code());
                assertEquals(CONFLICT,assertThrows(AgentConfigurationException.class,() -> second.save(second.view().revision(),AgentSettingsTest.settings(KeyMode.SESSION),keep)).code());
            }
            byte[] external="external-synthetic-change".getBytes(java.nio.charset.StandardCharsets.UTF_8); Files.write(file(),external);
            assertEquals(CONFLICT,assertThrows(AgentConfigurationException.class,() -> replace(first,AgentSettingsTest.settings(KeyMode.SESSION))).code());
            assertArrayEquals(external,Files.readAllBytes(file()));
        }
    }

    @Test void simultaneousSavesAcrossServicesHaveExactlyOneWinner() throws Exception {
        var ready=new CountDownLatch(2); var go=new CountDownLatch(1); var winners=new AtomicInteger(); var conflicts=new AtomicInteger();
        try (var first=open(new FakeProtector()); var second=open(new FakeProtector()); var pool=Executors.newFixedThreadPool(2)) {
            var futures=List.of(first,second).stream().map(s -> pool.submit(() -> {
                ready.countDown(); assertTrue(go.await(3,TimeUnit.SECONDS));
                try { replace(s,AgentSettingsTest.settings(KeyMode.SESSION)); winners.incrementAndGet(); }
                catch (AgentConfigurationException error) { assertEquals(CONFLICT,error.code()); conflicts.incrementAndGet(); }
                return null;
            })).toList();
            assertTrue(ready.await(3,TimeUnit.SECONDS)); go.countDown();
            for (var future:futures) future.get(3,TimeUnit.SECONDS);
            assertEquals(1,winners.get()); assertEquals(1,conflicts.get());
        }
    }

    @Test void changesInvalidateRunsAndEmptyToolsCanRevokeAllPermissions() throws Exception {
        try (var service=open(new FakeProtector())) {
            var settings=AgentSettingsTest.settings(KeyMode.SESSION); replace(service,settings);
            var originalModel=settings.model(); var originalProfile=settings.profile();
            var empty=new AgentProfile(originalProfile.id(),Set.of(),false,false,originalProfile.budget());
            var smaller=new Budget(2,1024,2048,2048,8192,2,2,2000,64);
            var variants=List.of(
                    withModel(settings,new ModelConnection(originalModel.id(),"changed-name",originalModel.protocol(),originalModel.baseUri(),originalModel.modelName(),originalModel.authentication(),originalModel.timeoutMs())),
                    withModel(settings,AgentSettingsTest.model(originalModel.id(),originalModel.baseUri().toString(),Protocol.CHAT_COMPLETIONS,"changed-model")),
                    new AgentSettings(originalModel,empty,KeyMode.SESSION),
                    new AgentSettings(originalModel,new AgentProfile(originalProfile.id(),originalProfile.tools(),true,true,smaller),KeyMode.SESSION));
            for (var desired:variants) {
                var run=service.snapshot(); try (var keep=SecretChange.keep()) { service.save(service.view().revision(),desired,keep); }
                assertFalse(run.isCurrent()); assertEquals(STALE_RUN,assertThrows(AgentConfigurationException.class,run::copyKey).code());
            }
        }
    }

    @Test void listenerFailureCannotUndoCommitAndKeyCopiesRemainCallerOwned() throws Exception {
        try (var service=open(new FakeProtector())) {
            replace(service,AgentSettingsTest.settings(KeyMode.SESSION)); var run=service.snapshot(); char[] copy=run.copyKey();
            var notices=new AtomicInteger();
            try (var registration=service.onInvalidated(event -> { notices.incrementAndGet(); throw new IllegalStateException(KEY); }); var clear=SecretChange.clear()) {
                assertDoesNotThrow(() -> service.save(service.view().revision(),AgentSettingsTest.settings(KeyMode.NONE),clear));
                assertEquals(1,notices.get()); assertFalse(run.isCurrent()); assertArrayEquals(KEY.toCharArray(),copy);
                Arrays.fill(copy,'\0');
                assertFalse(service.toString().contains(KEY)); assertFalse(service.view().toString().contains(KEY)); assertFalse(run.toString().contains(KEY));
            }
        }
    }

    @Test void closeWaitsForEnteredSaveAndThenRejectsAllControlledOperations() throws Exception {
        var entered=new CountDownLatch(1); var release=new CountDownLatch(1); var closeStarted=new CountDownLatch(1);
        var protector=new FakeProtector() {
            @Override public byte[] protect(byte[] bytes) {
                entered.countDown();
                try { if (!release.await(3,TimeUnit.SECONDS)) throw new IllegalStateException("test gate timeout"); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IllegalStateException("interrupted"); }
                return super.protect(bytes);
            }
        };
        var service=open(protector);
        replace(service,AgentSettingsTest.settings(KeyMode.SESSION));
        var oldRun=service.snapshot();
        try (var pool=Executors.newFixedThreadPool(2)) {
            var saved=pool.submit(() -> replace(service,AgentSettingsTest.settings(KeyMode.PERSISTENT)));
            assertTrue(entered.await(3,TimeUnit.SECONDS));
            var closed=pool.submit(() -> { closeStarted.countDown(); service.close(); });
            assertTrue(closeStarted.await(3,TimeUnit.SECONDS));
            assertThrows(java.util.concurrent.TimeoutException.class,() -> closed.get(150,TimeUnit.MILLISECONDS));
            release.countDown();
            saved.get(3,TimeUnit.SECONDS); closed.get(3,TimeUnit.SECONDS);
            assertEquals(KeyMode.PERSISTENT,new ConfigurationCodec().decode(Files.readAllBytes(file())).settings.keyMode());
            assertEquals(CLOSED,assertThrows(AgentConfigurationException.class,service::view).code());
            assertEquals(CLOSED,assertThrows(AgentConfigurationException.class,oldRun::copyKey).code()); assertFalse(oldRun.isCurrent());
            assertThrows(AgentConfigurationException.class,service::snapshot); assertThrows(AgentConfigurationException.class,service::reload);
            try (var clear=SecretChange.clear()) { assertThrows(AgentConfigurationException.class,() -> service.save(1,AgentSettingsTest.settings(KeyMode.NONE),clear)); }
        } finally { release.countDown(); service.close(); }
    }

    @Test void closeInvalidatesSnapshotAndCannotReturnKey() {
        var service=open(new FakeProtector()); replace(service,AgentSettingsTest.settings(KeyMode.SESSION)); var run=service.snapshot();
        service.close(); assertFalse(run.isCurrent()); assertEquals(CLOSED,assertThrows(AgentConfigurationException.class,run::copyKey).code());
    }

    private static AgentSettings withModel(AgentSettings settings,ModelConnection model) { return new AgentSettings(model,settings.profile(),settings.keyMode()); }
    private static boolean allZero(byte[] bytes) { for (byte b:bytes) if (b!=0) return false; return true; }
}
