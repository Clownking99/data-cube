package com.datacube.agent.config;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static com.datacube.agent.config.AgentConfigurationException.Code.*;

/** Same-directory atomic replacement with optimistic byte identity, not a filesystem durability guarantee. */
final class AtomicConfigurationStore {
    // Serializes this component's in-JVM stores, including two services for the same path.
    // An arbitrary external writer can still race the final identity check and atomic move.
    private static final Object COMMIT_LOCK = new Object();
    private final Path path;
    private final FileOps io;
    private volatile AgentConfigurationService.CleanupStatus cleanupStatus=AgentConfigurationService.CleanupStatus.NOT_NEEDED;

    interface FileOps {
        byte[] read(Path file) throws IOException;
        Path createTemp(Path parent) throws IOException;
        void write(Path file, byte[] bytes) throws IOException;
        void replace(Path temporary, Path target) throws IOException;
        void delete(Path temporary) throws IOException;
    }

    static class NioFileOps implements FileOps {
        @Override public byte[] read(Path file) throws IOException {
            if (Files.isSymbolicLink(file)) throw new IOException("unadmitted file");
            try (var in = Files.newInputStream(file)) {
                byte[] bytes = in.readNBytes(ConfigurationCodec.MAX_FILE_BYTES + 1);
                if (bytes.length > ConfigurationCodec.MAX_FILE_BYTES) throw new AgentConfigurationException(CORRUPT_CONFIGURATION);
                return bytes;
            }
        }
        @Override public Path createTemp(Path parent) throws IOException { return Files.createTempFile(parent,".agent-config-",".tmp"); }
        @Override public void write(Path file, byte[] bytes) throws IOException {
            try (var channel = FileChannel.open(file,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)) {
                var buffer=ByteBuffer.wrap(bytes); while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
        }
        @Override public void replace(Path temporary, Path target) throws IOException {
            Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }
        @Override public void delete(Path temporary) throws IOException { Files.deleteIfExists(temporary); }
    }

    record Loaded(byte[] bytes, String version) {
        @Override public String toString() { return "LoadedConfiguration[redacted]"; }
    }

    AtomicConfigurationStore(Path path) { this(path,new NioFileOps()); }
    AtomicConfigurationStore(Path path, FileOps io) {
        if (path == null || io == null) throw new AgentConfigurationException(INVALID_CONFIGURATION);
        this.path=path.toAbsolutePath().normalize(); this.io=io;
    }

    Loaded load() {
        try { byte[] bytes=io.read(path); return new Loaded(bytes,version(bytes)); }
        catch (NoSuchFileException absent) { return new Loaded(null,"missing"); }
        catch (AgentConfigurationException safe) { throw safe; }
        catch (Exception failure) { throw new AgentConfigurationException(CONFIG_IO); }
    }

    String save(String expectedVersion, byte[] bytes) {
        synchronized (COMMIT_LOCK) {
            cleanupStatus=AgentConfigurationService.CleanupStatus.NOT_NEEDED;
            Path temporary=null;
            try {
                if (!load().version().equals(expectedVersion)) throw new AgentConfigurationException(CONFLICT);
                temporary=io.createTemp(path.getParent());
                io.write(temporary,bytes);
                if (!load().version().equals(expectedVersion)) throw new AgentConfigurationException(CONFLICT);
                io.replace(temporary,path);
                temporary=null;
                return version(bytes);
            } catch (AtomicMoveNotSupportedException unavailable) {
                throw new AgentConfigurationException(ATOMIC_REPLACE_UNSUPPORTED);
            } catch (AgentConfigurationException safe) { throw safe; }
            catch (Exception failure) { throw new AgentConfigurationException(CONFIG_IO); }
            finally {
                if (temporary != null) {
                    try { io.delete(temporary); cleanupStatus=AgentConfigurationService.CleanupStatus.COMPLETE; }
                    catch (Exception cleanupFailure) { cleanupStatus=AgentConfigurationService.CleanupStatus.FAILED; }
                }
            }
        }
    }

    AgentConfigurationService.CleanupStatus cleanupStatus() { return cleanupStatus; }

    private static String version(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError("SHA-256 unavailable"); }
    }
}
