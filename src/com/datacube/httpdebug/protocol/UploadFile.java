package com.datacube.httpdebug.protocol;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.concurrent.CancellationException;

/** A tab-local reference. Only the user-facing leaf name is exposed, never the path or an open handle. */
public final class UploadFile {
    private static final int CHUNK = 64 * 1024;
    private final Path path;
    private final Stamp stamp;
    private final String digest;
    private volatile boolean invalidated;

    /** Do not attach an IOException: it can contain the full local path. */
    public static final class Unavailable extends IllegalArgumentException {
        private Unavailable() { super("上传文件已变化或不可用，请重新选择"); }
    }

    private record Stamp(Object key, FileTime created, FileTime modified, long size) {}

    private UploadFile(Path path, Stamp stamp, String digest) {
        this.path = path;
        this.stamp = stamp;
        this.digest = digest;
    }

    /** Run on a worker. Selecting a file retains metadata only. */
    public static UploadFile select(Path selected) {
        checkCancelled();
        Path path = selected.toAbsolutePath();
        if (path.getFileName() == null || path.toString().startsWith("\\\\") || !path.equals(path.normalize())) {
            throw new IllegalArgumentException("请选择本地普通文件");
        }
        var initial = inspect(path);
        if (initial.size() > UploadBody.MAX_BYTES) throw UploadBody.tooLarge();
        return new UploadFile(path,initial,read(path,initial,null,0));
    }

    public String fileName() { return path.getFileName().toString(); }
    public int length() { return Math.toIntExact(stamp.size()); }
    public String digest() { return digest; }

    /** The actual bytes being assembled are hashed, with no later reopening by the HTTP client. */
    void copyVerified(byte[] output, int offset) {
        // A missing or changed selection cannot silently become valid again, even on file systems
        // which restore the old timestamps and expose no stable file key after replacement.
        if (invalidated) throw new Unavailable();
        try {
            if (!digest.equals(read(path,stamp,output,offset)) || invalidated) throw new Unavailable();
        } catch (Unavailable e) {
            invalidated = true;
            throw e;
        }
    }

    private static Stamp inspect(Path path) {
        checkCancelled();
        try {
            for (var parent = path.getParent(); parent != null; parent = parent.getParent()) {
                var directory = Files.readAttributes(parent,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if (!directory.isDirectory() || directory.isSymbolicLink() || directory.isOther()) throw new Unavailable();
            }
            var attrs = Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.isOther()) throw new Unavailable();
            return new Stamp(attrs.fileKey(),attrs.creationTime(),attrs.lastModifiedTime(),attrs.size());
        } catch (IOException | SecurityException failure) {
            checkCancelled();
            throw new Unavailable();
        }
    }

    private static String read(Path path, Stamp expected, byte[] output, int offset) {
        if (!expected.equals(inspect(path))) throw new Unavailable();
        try (var channel = FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            var hash = MessageDigest.getInstance("SHA-256");
            int remaining = Math.toIntExact(expected.size());
            if (channel.size() != remaining) throw new Unavailable();
            var buffer = ByteBuffer.allocate(CHUNK);
            while (remaining > 0) {
                checkCancelled();
                buffer.clear().limit(Math.min(CHUNK,remaining));
                int count = channel.read(buffer);
                if (count <= 0) throw new Unavailable();
                hash.update(buffer.array(),0,count);
                if (output != null) System.arraycopy(buffer.array(),0,output,offset,count);
                offset += count;
                remaining -= count;
            }
            if (channel.read(buffer.clear().limit(1)) != -1 || !expected.equals(inspect(path))) throw new Unavailable();
            return HexFormat.of().formatHex(hash.digest());
        } catch (IOException | SecurityException failure) {
            checkCancelled();
            throw new Unavailable();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 不可用");
        }
    }

    static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    @Override public String toString() { return "上传文件 · "+length()+" 字节"; }
}
