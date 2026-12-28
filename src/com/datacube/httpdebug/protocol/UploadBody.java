package com.datacube.httpdebug.protocol;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static com.datacube.httpdebug.protocol.RequestRecipe.BodyType;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Ordered description of an opaque request entity. Construction does not touch the filesystem. */
public final class UploadBody {
    public static final int MAX_BYTES = 16 << 20;
    public static final int MAX_FILES = 16;
    public static final int MAX_PARTS = 128;
    public static final String OCTET_STREAM = "application/octet-stream";
    private static final Pattern MIME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,63}/[A-Za-z0-9][A-Za-z0-9!#$&^_.+-]{0,126}");
    private final BodyType type;
    private final String contentType;
    private final List<Piece> pieces;
    private final int length;
    private final int fileCount;
    private final int partCount;
    private final String confirmation;
    private final byte[] delimiter;

    public static final class Part {
        private final String name, value, filename, media;
        private final UploadFile file;

        private Part(String name, String value, UploadFile file, String filename, String media) {
            this.name = quoted(name,false);
            this.value = value;
            this.file = file;
            this.filename = filename;
            this.media = media;
        }

        public static Part text(String name, String value) {
            if (value == null) throw new IllegalArgumentException("请核对文本字段的值");
            return new Part(name,value,null,"","text/plain; charset=UTF-8");
        }

        public static Part json(String name, String value) {
            JsonMessage.parse(value);
            return new Part(name,value,null,"","application/json");
        }

        public static Part file(String name, UploadFile file, String filename, String media) {
            if (file == null) throw new IllegalArgumentException("请为已启用的文件字段选择文件");
            return new Part(name,null,file,quoted(filename,true),mediaType(media));
        }

        private String header(String boundary) {
            return "--"+boundary+"\r\nContent-Disposition: form-data; name=\""+name+"\""
                    +(file == null ? "" : "; filename=\""+filename+"\"")
                    +"\r\nContent-Type: "+media+"\r\n\r\n";
        }

        @Override public String toString() { return file == null ? "表单内容" : "文件字段"; }
    }

    private record Piece(byte[] data, UploadFile file) {
        int length() { return file == null ? data.length : file.length(); }
        void write(byte[] dest,int offset) {
            if (file == null) System.arraycopy(data,0,dest,offset,data.length);
            else file.copyVerified(dest,offset);
        }
    }

    private UploadBody(BodyType type, String media, List<Piece> pieces, int fileCount, int partCount,
                       String confirmation, String boundary) {
        this.type = type;
        this.contentType = media;
        this.pieces = List.copyOf(pieces);
        this.fileCount = fileCount;
        this.partCount = partCount;
        this.confirmation = confirmation;
        this.delimiter = boundary.isEmpty() ? null : ("--"+boundary).getBytes(UTF_8);
        long size = pieces.stream().mapToLong(Piece::length).sum();
        if (size > MAX_BYTES) throw tooLarge();
        this.length = (int)size;
    }

    public static UploadBody binary(UploadFile file, String media) {
        if (file == null) throw new IllegalArgumentException("请先选择文件");
        return new UploadBody(BodyType.BINARY,mediaType(media),List.of(new Piece(null,file)),1,0,
                "本机文件  "+quoted(file.fileName(),true)+" · 仅发送文件内容，不发送文件名","");
    }

    public static UploadBody hex(String value, String media) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("请输入十六进制字节，例如 00 FF 41");
        if (value.length() > 4 * JsonMessage.REQUEST_BYTES) throw invalidHex();
        var bytes = new byte[Math.min(value.length()/2,JsonMessage.REQUEST_BYTES)];
        int high = -1, pos = 0;
        for (int i=0;i<value.length();i++) {
            char c = value.charAt(i);
            if (high < 0 && (c==' ' || c=='\t' || c=='\r' || c=='\n')) continue;
            int nibble = Character.digit(c,16);
            if (c>127 || nibble<0) throw invalidHex();
            if (high<0) high=nibble;
            else {
                if (pos == bytes.length) throw invalidHex();
                bytes[pos++]=(byte)(high*16+nibble);
                high=-1;
            }
        }
        if (high>=0 || pos==0) throw invalidHex();
        return new UploadBody(BodyType.BINARY,mediaType(media),
                List.of(new Piece(java.util.Arrays.copyOf(bytes,pos),null)),0,0,"十六进制输入 · 仅发送解码后的字节","");
    }

    /** Keep this boundary with the editor so preview, confirmation, signing and dispatch agree. */
    public static String newBoundary() { return "----DataCube"+UUID.randomUUID().toString().replace("-",""); }

    public static UploadBody multipart(List<Part> parts, String boundary) {
        if (boundary == null || !boundary.matches("[a-zA-Z0-9_-]{16,64}")) {
            throw new IllegalArgumentException("表单分隔符无效");
        }
        if (parts.isEmpty() || parts.size()>MAX_PARTS) throw new IllegalArgumentException("请启用 1 至 128 个表单字段");
        int files=0, textBytes=0;
        var pieces = new ArrayList<Piece>();
        var summary = new StringBuilder();
        for (var part : parts) {
            pieces.add(new Piece(part.header(boundary).getBytes(UTF_8),null));
            if (part.file != null) {
                if (++files > MAX_FILES) throw new IllegalArgumentException("每次最多上传 16 个文件");
                pieces.add(new Piece(null,part.file));
                summary.append("\n").append(part.name).append(" → ").append(part.filename);
                if (!part.filename.equals(part.file.fileName())) {
                    summary.append("（本机 ").append(quoted(part.file.fileName(),true)).append("）");
                }
                summary.append(" · ").append(part.file.length()).append(" 字节 · ").append(part.media)
                        .append(" · SHA-256 ").append(part.file.digest(),0,12).append("…");
            } else {
                byte[] data = JsonMessage.utf8(part.value,JsonMessage.REQUEST_BYTES);
                textBytes += data.length;
                if (textBytes > JsonMessage.REQUEST_BYTES) throw new IllegalArgumentException("表单文本合计超过 1 MiB");
                pieces.add(new Piece(data,null));
            }
            pieces.add(new Piece(new byte[]{13,10},null));
        }
        pieces.add(new Piece(("--"+boundary+"--\r\n").getBytes(UTF_8),null));
        return new UploadBody(BodyType.MULTIPART,"multipart/form-data; boundary="+boundary,pieces,files,parts.size(),
                parts.size()+" 个字段 · "+files+" 个文件"+summary,boundary);
    }

    private static String quoted(String value, boolean filename) {
        if (value == null || value.isBlank() || !value.equals(value.strip())
                || value.chars().anyMatch(c -> Character.isISOControl(c) || c=='"' || c=='\\'
                        || Character.getType(c)==Character.FORMAT || c==0x2028 || c==0x2029)
                || filename && (value.contains("/") || value.contains(":") || value.equals(".") || value.equals(".."))) {
            throw new IllegalArgumentException(filename ? "请使用不含路径、引号或控制字符的文件名" : "请核对字段名，不能留空或含引号、反斜线、控制字符");
        }
        JsonMessage.utf8(value,filename ? 512 : 256);
        return value;
    }

    public static String mediaType(String media) {
        if (media == null || !MIME.matcher(media).matches() || media.regionMatches(true,0,"multipart/",0,10)) {
            throw new IllegalArgumentException("请填写文件媒体类型，例如 application/octet-stream，不含参数");
        }
        return media;
    }

    private static IllegalArgumentException invalidHex() {
        return new IllegalArgumentException("每字节填写两位十六进制数，字节间可留空格或换行，解码后最多 1 MiB");
    }

    static IllegalArgumentException tooLarge() { return new IllegalArgumentException("上传正文合计超过 16 MiB（含表单分隔符和字段头）"); }

    public BodyType type() { return type; }
    public String contentType() { return contentType; }
    public int length() { return length; }
    public int fileCount() { return fileCount; }
    public int partCount() { return partCount; }
    /** Only for the local confirmation dialog. Do not put this in receipts or logs. */
    public String confirmation() { return confirmation; }

    /** Worker-only. The returned bytes belong exclusively to this freeze, including zero-byte files. */
    byte[] assemble() {
        UploadFile.checkCancelled();
        var bytes = new byte[length];
        int offset=0;
        for (int i=0;i<pieces.size();i++) {
            UploadFile.checkCancelled();
            var piece = pieces.get(i);
            piece.write(bytes,offset);
            // Multipart is emitted as header, content, CRLF. Only content can mimic a delimiter.
            if (delimiter!=null && i%3==1) checkDelimiter(bytes,offset,offset+piece.length());
            offset += piece.length();
        }
        return bytes;
    }

    private void checkDelimiter(byte[] bytes,int from,int end) {
        for (int i=from;i<=end-delimiter.length;i++) {
            if ((i & 65535)==0) UploadFile.checkCancelled();
            if ((i==from || bytes[i-1]=='\n') && bytes[i]=='-'
                    && java.util.Arrays.equals(bytes,i,i+delimiter.length,delimiter,0,delimiter.length)) {
                throw new IllegalArgumentException("上传内容包含表单分隔符，请重新建立表单");
            }
        }
    }

    @Override public String toString() { return type+" · "+length+" 字节"; }
}
