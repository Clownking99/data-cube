package com.datacube.httpdebug.tools;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import com.datacube.httpdebug.workspace.ApiTemplate;
import com.datacube.httpdebug.workspace.ApiWorkspace;
import com.datacube.httpdebug.workspace.ServiceBinding;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.net.http.HttpHeaders;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;

/** Passive facts from one approved exchange, plus explicitly selected local release files. */
public final class ReleaseCheck {
    private ReleaseCheck() {}

    public record Peer(Instant notBefore, Instant expires, String apiVersion, Instant responseDate) {
        public static final Peer UNKNOWN = new Peer(null,null,"",null);
        public String summary(Instant start, long elapsed) {
            var result = new StringBuilder();
            if (expires == null) result.append("未取得 HTTPS 证书");
            else result.append("HTTPS 叶证书有效期  ").append(notBefore).append(" 至 ").append(expires);
            result.append("\n接口版本  ").append(apiVersion.isEmpty() ? "未声明" : apiVersion);
            if (responseDate != null) {
                long delta = responseDate.toEpochMilli()-start.toEpochMilli();
                result.append("\nDate 相对本机的参考区间  ").append(delta-elapsed).append(" 至 ")
                        .append(delta+999).append(" ms（含秒级取整，可能来自代理）");
            }
            return result.toString();
        }
    }

    public static Peer observe(Optional<SSLSession> session, HttpHeaders headers) {
        Instant from = null, until = null, date = null;
        if (session.isPresent()) {
            try {
                var chain = session.get().getPeerCertificates();
                if (chain.length > 0 && chain[0] instanceof X509Certificate leaf) {
                    from = leaf.getNotBefore().toInstant();
                    until = leaf.getNotAfter().toInstant();
                }
            } catch (SSLPeerUnverifiedException ignored) { /* unavailable, never infer */ }
        }
        var versions = headers.allValues("X-API-Version");
        String version = versions.size() == 1 && version(versions.getFirst())
                ? versions.getFirst() : "";
        List<String> dates = headers.allValues("Date");
        if (dates.size() == 1) {
            try { date = ZonedDateTime.parse(dates.getFirst(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant(); }
            catch (RuntimeException ignored) { /* no reliable time */ }
        }
        return new Peer(from,until,version,date);
    }

    public record Artifact(long bytes, String sha256, boolean compared, boolean matches) {
        public String summary() {
            return bytes+" 字节 · "+(compared ? matches ? "与提供的摘要一致" : "摘要不符" : "未提供预期值")
                    +"\nSHA-256  "+sha256;
        }
    }

    public static Artifact verify(Path file, String expected) throws IOException {
        if (!expected.isEmpty() && !expected.matches("(?i)[0-9a-f]{64}")) {
            throw new IllegalArgumentException("预期 SHA-256 应为 64 位十六进制");
        }
        if (file.toString().startsWith("\\\\") || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("LOCAL_FILE_REQUIRED");
        }
        BasicFileAttributes before = Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (before.size() == 0) throw new IllegalArgumentException("安装包为空");
        if (before.size() > (2L << 30)) throw new IllegalArgumentException("请选择 2 GiB 以内的安装包");
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(); }
        long total = 0;
        try (var stream = Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
            var buffer = new byte[65536];
            for (int n; (n = stream.read(buffer)) != -1; ) {
                if (Thread.currentThread().isInterrupted()) throw new CancellationException();
                total += n;
                if (total > before.size()) throw new IOException("ARTIFACT_CHANGED");
                digest.update(buffer,0,n);
            }
        }
        var after = Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (!Objects.equals(before.fileKey(),after.fileKey()) || before.size() != total || after.size() != total
                || !before.lastModifiedTime().equals(after.lastModifiedTime())) throw new IOException("ARTIFACT_CHANGED");
        String actual = HexFormat.of().formatHex(digest.digest());
        return new Artifact(total,actual,!expected.isEmpty(),actual.equalsIgnoreCase(expected));
    }

    private static boolean version(String value) {
        return value.matches("[vV]?[0-9]{1,5}(?:\\.[0-9]{1,5}){0,3}");
    }

    /** A local-only comparison key, independent of all per-request values and credentials. */
    public static String scope(ApiWorkspace.Registration site, ApiTemplate template) {
        if (site == null || template == null || template.risk() != ServiceBinding.Risk.QUERY) {
            throw new IllegalArgumentException("验收基线需要已登记现场和查询模板");
        }
        var identity = site.revision() + "\n" + site.service().baseUrl() + "\n" + template.fingerprint();
        return SignatureRule.sha256(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** A comparison file is untrusted data. Only the same registered endpoint and query may be paired. */
    public record Observation(String scope, ServiceBinding.Environment environment, Instant captured,
                              int status, String apiVersion, Instant expires, RequestRecipe.Business business) {
        public Observation {
            if (!scope.matches("[a-f0-9]{64}") || environment == ServiceBinding.Environment.UNBOUND
                    || status < 100 || status > 599 || !apiVersion.isEmpty() && !version(apiVersion)) {
                throw new IllegalArgumentException("无效的验收记录");
            }
            Objects.requireNonNull(captured);
            Objects.requireNonNull(business);
        }

        public String encode() {
            return JsonMessage.JSON.createObjectNode().put("format","datacube-release/1").put("scope",scope)
                    .put("environment",environment.name()).put("time",captured.toString()).put("http",status)
                    .put("version",apiVersion).put("certificateExpiry",expires == null ? "" : expires.toString())
                    .put("business",business.name()).toPrettyString();
        }

        public Observation readEarlier(String text) {
            Observation old;
            try {
                var node = JsonMessage.parse(text,4096);
                String expiry = node.get("certificateExpiry").asString();
                old = new Observation(node.get("scope").asString(),
                        ServiceBinding.Environment.valueOf(node.get("environment").asString()),
                        Instant.parse(node.get("time").asString()),node.get("http").asInt(),
                        node.get("version").asString(),expiry.isEmpty() ? null : Instant.parse(expiry),
                        RequestRecipe.Business.valueOf(node.get("business").asString()));
                if (!node.equals(JsonMessage.parse(old.encode()))) throw new IllegalArgumentException();
            } catch (RuntimeException e) {
                throw new IllegalArgumentException("基线格式无效，请选择 DataCube 导出的验收基线");
            }
            checkEarlier(old);
            return old;
        }

        private void checkEarlier(Observation old) {
            if (old.environment != environment || !old.scope.equals(scope)) {
                throw new IllegalArgumentException("基线的现场、登记版本或查询模板不一致");
            }
            if (!old.captured.isBefore(captured)) throw new IllegalArgumentException("请选择本次请求之前的基线");
        }

        private String summary() {
            return "采集时间  " + captured + "\nHTTP  " + status + "   ·   业务条件  " + switch (business) {
                case ACCEPTED -> "通过"; case REJECTED -> "未通过"; case UNKNOWN -> "未确认";
            } + "\n接口版本  " + (apiVersion.isEmpty() ? "未声明" : apiVersion)
                    + "\nHTTPS 叶证书到期  " + (expires == null ? "未观察" : expires);
        }

        private static String change(Object old, Object current) {
            return old == null || current == null || "".equals(old) || "".equals(current)
                    ? "资料不足" : old.equals(current) ? "一致" : "有变化";
        }

        private String compare(Observation old) {
            checkEarlier(old);
            return "接口版本  " + change(old.apiVersion, apiVersion)
                    + "   ·   证书到期时间  " + change(old.expires,expires)
                    + "\nHTTP 状态  " + change(old.status,status)
                    + "   ·   业务判断  " + (old.business == RequestRecipe.Business.UNKNOWN
                    || business == RequestRecipe.Business.UNKNOWN ? "资料不足" : change(old.business,business));
        }
    }

    /** Export exactly the allowlisted preview, never the original files, endpoints or raw responses. */
    public static String report(Observation current, Observation earlier, Artifact artifact, int configChanges) {
        var out = new StringBuilder("DataCube · 现场验收记录\n");
        if (current != null) {
            out.append("环境  ").append(current.environment).append("   ·   清单标识  ")
                    .append(current.scope,0,12).append('\n');
            if (earlier != null) out.append("\n对照结果\n").append(current.compare(earlier))
                    .append("\n同一登记与查询模板，未比较参数。基线由操作者提供，未验证来源。\n")
                    .append("\n升级前\n").append(earlier.summary()).append('\n');
            out.append(earlier == null ? "\n本次观察\n" : "\n升级后\n").append(current.summary()).append('\n');
        }
        return out.append("\n安装包  ").append(artifact == null ? "未核对" : artifact.summary())
                .append("\n配置差异  ").append(configChanges < 0 ? "未比较" : configChanges+" 项")
                .append("\n仅记录已选择的检查，摘要一致不代表安装包来源可信。").toString();
    }
}
