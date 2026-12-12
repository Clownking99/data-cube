package com.datacube.agent.config;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static com.datacube.agent.config.AgentConfigurationException.Code.*;
import static com.datacube.agent.config.AgentSettings.*;

/**
 * Explicit-path, synchronous configuration transaction and controlled key access.
 * Save/reload/close share one lock. Close waits for an already-entered save to settle;
 * once close wins that lock no new operation or key copy can start. No network work exists here.
 */
public final class AgentConfigurationService implements AutoCloseable {
    public enum KeyStatus { NOT_REQUIRED, INPUT_REQUIRED, READY, UNAVAILABLE, BINDING_MISMATCH }
    public enum CleanupStatus { NOT_NEEDED, COMPLETE, FAILED }
    public record View(long revision, Optional<AgentSettings> settings, KeyStatus keyStatus) {
        public boolean keyAvailable() { return keyStatus==KeyStatus.NOT_REQUIRED || keyStatus==KeyStatus.READY; }
        public Optional<AgentConfigurationException.Code> keyError() {
            return switch (keyStatus) {
                case UNAVAILABLE -> Optional.of(PROTECTION_FAILED);
                case BINDING_MISMATCH -> Optional.of(SECRET_BINDING_MISMATCH);
                default -> Optional.empty();
            };
        }
    }
    public enum InvalidationReason { SAVED, RELOADED, CLOSED }
    public record Invalidation(long revision, InvalidationReason reason) { }

    public static final class RunSnapshot {
        private final AgentConfigurationService owner;
        private final long revision;
        private final AgentSettings settings;

        private RunSnapshot(AgentConfigurationService owner, long revision, AgentSettings settings) {
            this.owner=owner; this.revision=revision; this.settings=settings;
        }
        public AgentSettings settings() { return settings; }
        public long revision() { return revision; }
        /** Identity check only; no lock, IO, settings read or key access. */
        public boolean belongsTo(AgentConfigurationService service) { return owner==service; }
        public boolean isCurrent() { return !owner.closed && owner.revision==revision; }
        /** Caller owns this copy and must wipe it; invalidation cannot recall copies already delivered. */
        public char[] copyKey() { return owner.copyKey(this); }
        @Override public String toString() { return "AgentRunSnapshot[revision="+revision+", secret-redacted]"; }
    }

    private final AtomicConfigurationStore store;
    private final ConfigurationCodec codec;
    private final SecretProtector protector;
    private final List<Consumer<Invalidation>> listeners = new ArrayList<>();
    private AgentSettings settings;
    private char[] key;
    private KeyStatus keyStatus=KeyStatus.INPUT_REQUIRED;
    private String diskVersion;
    private volatile long revision;
    private volatile boolean closed;

    public AgentConfigurationService(Path explicitFile, SecretProtector protector) {
        this(new AtomicConfigurationStore(explicitFile),new ConfigurationCodec(),protector);
    }

    AgentConfigurationService(AtomicConfigurationStore store, ConfigurationCodec codec, SecretProtector protector) {
        if (store == null || codec == null || protector == null) throw new AgentConfigurationException(INVALID_CONFIGURATION);
        this.store=store; this.codec=codec; this.protector=protector;
        loadAndPublish();
    }

    public synchronized View view() { checkOpen(); return currentView(); }
    public synchronized CleanupStatus lastCleanupStatus() { checkOpen(); return store.cleanupStatus(); }

    public synchronized RunSnapshot snapshot() {
        checkOpen();
        if (settings == null) throw new AgentConfigurationException(INVALID_CONFIGURATION);
        return new RunSnapshot(this,revision,settings);
    }

    public AutoCloseable onInvalidated(Consumer<Invalidation> listener) {
        synchronized (this) {
            checkOpen();
            if (listener == null) throw new AgentConfigurationException(INVALID_CONFIGURATION);
            listeners.add(listener);
        }
        return () -> { synchronized (this) { listeners.remove(listener); } };
    }

    public View reload() {
        View result; List<Consumer<Invalidation>> notify;
        synchronized (this) {
            checkOpen(); loadAndPublish(); result=currentView(); notify=List.copyOf(listeners);
        }
        notifyListeners(notify,new Invalidation(result.revision(),InvalidationReason.RELOADED));
        return result;
    }

    public View save(long expectedRevision, AgentSettings desired, SecretChange change) {
        View result; List<Consumer<Invalidation>> notify;
        synchronized (this) {
            checkOpen();
            if (expectedRevision != revision) throw new AgentConfigurationException(CONFLICT);
            if (desired == null || change == null) throw new AgentConfigurationException(INVALID_CONFIGURATION);
            char[] candidate=null;
            byte[] bound=null;
            byte[] protectedBytes=null;
            try {
                var kind=change.kind();
                if (kind==SecretChange.Kind.KEEP && (SecretEnvelope.gemini(desired) || SecretEnvelope.gemini(settings))
                        && !sameKeyBinding(desired,settings)) throw new AgentConfigurationException(KEY_REPLACEMENT_REQUIRED);
                if (desired.keyMode()==KeyMode.NONE) {
                    if (kind==SecretChange.Kind.REPLACE) throw new AgentConfigurationException(INVALID_CONFIGURATION);
                } else {
                    if (kind==SecretChange.Kind.CLEAR) throw new AgentConfigurationException(INVALID_CONFIGURATION);
                    if (kind==SecretChange.Kind.REPLACE) candidate=change.copyReplacement();
                    else if (keyStatus==KeyStatus.UNAVAILABLE || keyStatus==KeyStatus.BINDING_MISMATCH)
                        throw new AgentConfigurationException(SECRET_UNAVAILABLE);
                    else if (key != null) {
                        if (!sameKeyBinding(desired,settings)) throw new AgentConfigurationException(KEY_REPLACEMENT_REQUIRED);
                        candidate=key.clone();
                    }
                }
                if (candidate != null) SecretEnvelope.validateKey(desired, candidate);
                String scheme="";
                protectedBytes=new byte[0];
                if (desired.keyMode()==KeyMode.PERSISTENT) {
                    if (candidate == null) throw new AgentConfigurationException(SECRET_UNAVAILABLE);
                    bound=SecretEnvelope.encode(desired,candidate);
                    try { scheme=protector.scheme(); protectedBytes=protector.protect(bound); }
                    catch (Exception | LinkageError backend) { throw new AgentConfigurationException(PROTECTION_FAILED); }
                    if (scheme == null || protectedBytes == null) throw new AgentConfigurationException(PROTECTION_FAILED);
                }
                byte[] encoded=codec.encode(new ConfigurationCodec.Stored(desired,scheme,protectedBytes));
                String savedVersion=store.save(diskVersion,encoded);
                wipeKey(); key=candidate; candidate=null; settings=desired; diskVersion=savedVersion; revision++;
                keyStatus=availableStatus(settings,key);
                result=currentView(); notify=List.copyOf(listeners);
            } finally {
                if (candidate != null) Arrays.fill(candidate,'\0');
                if (bound != null) Arrays.fill(bound,(byte)0);
                if (protectedBytes != null) Arrays.fill(protectedBytes,(byte)0);
            }
        }
        notifyListeners(notify,new Invalidation(result.revision(),InvalidationReason.SAVED));
        return result;
    }

    private void loadAndPublish() {
        var loaded=store.load();
        AgentSettings next=null; char[] nextKey=null; byte[] plain=null;
        KeyStatus nextStatus=KeyStatus.INPUT_REQUIRED;
        try {
            if (loaded.bytes()!=null) {
                var stored=codec.decode(loaded.bytes()); next=stored.settings;
                if (next.keyMode()==KeyMode.PERSISTENT) {
                    try {
                        if (!stored.scheme.equals(protector.scheme())) throw new AgentConfigurationException(PROTECTION_FAILED);
                        plain=protector.unprotect(stored.payload);
                        nextKey=SecretEnvelope.decode(next,plain);
                        nextStatus=KeyStatus.READY;
                    } catch (AgentConfigurationException safe) {
                        nextStatus=safe.code()==SECRET_BINDING_MISMATCH ? KeyStatus.BINDING_MISMATCH : KeyStatus.UNAVAILABLE;
                    } catch (Exception | LinkageError backend) { nextStatus=KeyStatus.UNAVAILABLE; }
                } else {
                    nextStatus=availableStatus(next,null);
                }
            }
            wipeKey(); key=nextKey; nextKey=null; settings=next; diskVersion=loaded.version(); revision++;
            keyStatus=nextStatus;
        } finally {
            if (plain!=null) Arrays.fill(plain,(byte)0);
            if (nextKey!=null) Arrays.fill(nextKey,'\0');
        }
    }

    private synchronized char[] copyKey(RunSnapshot snapshot) {
        checkOpen();
        if (snapshot.owner!=this || snapshot.revision!=revision) throw new AgentConfigurationException(STALE_RUN);
        if (key==null) throw new AgentConfigurationException(keyStatus==KeyStatus.BINDING_MISMATCH ? SECRET_BINDING_MISMATCH : SECRET_UNAVAILABLE);
        return key.clone();
    }

    private static boolean sameKeyBinding(AgentSettings a, AgentSettings b) {
        return b!=null && SecretEnvelope.purpose(a).equals(SecretEnvelope.purpose(b))
                && a.model().id().equals(b.model().id()) && a.model().baseUri().equals(b.model().baseUri())
                && (!SecretEnvelope.gemini(a) || a.model().modelName().equals(b.model().modelName()));
    }

    private View currentView() {
        return new View(revision,Optional.ofNullable(settings),keyStatus);
    }

    private static KeyStatus availableStatus(AgentSettings settings,char[] key) {
        return settings.model().authentication()==Authentication.NONE ? KeyStatus.NOT_REQUIRED
                : key==null ? KeyStatus.INPUT_REQUIRED : KeyStatus.READY;
    }

    private void checkOpen() { if (closed) throw new AgentConfigurationException(CLOSED); }
    private void wipeKey() { if (key!=null) Arrays.fill(key,'\0'); key=null; }

    private static void notifyListeners(List<Consumer<Invalidation>> notify, Invalidation event) {
        for (var listener:notify) {
            try { listener.accept(event); }
            catch (RuntimeException ignored) { /* A callback cannot roll back an already committed file or leak its cause. */ }
        }
    }

    @Override public void close() {
        List<Consumer<Invalidation>> notify; long invalidatedRevision;
        synchronized (this) {
            if (closed) return;
            closed=true; wipeKey(); revision++; invalidatedRevision=revision;
            notify=List.copyOf(listeners); listeners.clear();
        }
        notifyListeners(notify,new Invalidation(invalidatedRevision,InvalidationReason.CLOSED));
    }

    @Override public String toString() { return "AgentConfigurationService[secret-redacted]"; }
}
