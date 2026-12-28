package com.datacube.httpdebug.protocol;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CancellationException;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.protocol.UploadBody.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class UploadBodyTest {
    private static final String BOUNDARY = "DataCubeTestBoundary71";
    private static final byte[] ORIGINAL = {0,1,-1,-128,13,10,0};
    @TempDir Path dir;

    private UploadFile sample() throws Exception {
        return UploadFile.select(Files.write(dir.resolve("private-device.bin"),ORIGINAL));
    }

    private static RequestRecipe draft(UploadBody upload,SignatureRule rule) {
        return new RequestRecipe("POST","/data?test=1","",List.of(),Auth.NONE,"",rule,
                ResponseRule.NONE,BodySlots.NONE,null,upload.type(),upload);
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    @Test void repeatedNamesKeepOrderUnicodeAndExactCrLfWithNoLocalPath() throws Exception {
        var file = sample();
        var empty = UploadFile.select(Files.createFile(dir.resolve("empty.bin")));
        var upload = multipart(List.of(Part.text("label","北区\nB"),Part.text("label",""),
                Part.json("meta","{\"qty\": 2}"),Part.file("file",file,"样本.bin",OCTET_STREAM),
                Part.file("file",empty,"empty.txt","text/plain")),BOUNDARY);
        var expected = new ByteArrayOutputStream();
        String start = "--"+BOUNDARY+"\r\nContent-Disposition: form-data; name=\"";
        expected.write((start+"label\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n北区\nB\r\n"
                +start+"label\"\r\nContent-Type: text/plain; charset=UTF-8\r\n\r\n\r\n"
                +start+"meta\"\r\nContent-Type: application/json\r\n\r\n{\"qty\": 2}\r\n"
                +start+"file\"; filename=\"样本.bin\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(UTF_8));
        expected.write(ORIGINAL);
        expected.write(("\r\n"+start+"file\"; filename=\"empty.txt\"\r\nContent-Type: text/plain\r\n\r\n\r\n"
                +"--"+BOUNDARY+"--\r\n").getBytes(UTF_8));
        var recipe = draft(upload,SignatureRule.none());
        var frozen = recipe.freeze("",Instant.EPOCH,"",Authorization.EMPTY);
        assertEquals(5,upload.partCount());
        assertEquals(2,upload.fileCount());
        assertEquals("multipart/form-data; boundary="+BOUNDARY,frozen.contentType());
        assertEquals(expected.size(),upload.length());
        assertEquals(expected.size(),frozen.bodyLength());
        assertArrayEquals(expected.toByteArray(),frozen.body());
        assertEquals(sha(expected.toByteArray()),frozen.material().digest());
        assertArrayEquals(frozen.body(),recipe.freeze("",Instant.now(),"",Authorization.EMPTY).body());
        assertFalse(upload.confirmation().contains(dir.toString()));
        assertTrue(upload.confirmation().contains("样本.bin"));
        assertFalse((upload.toString()+file+recipe+frozen).contains("private-device"));
        assertFalse(RequestInspection.create(recipe,frozen,null).render(true).contains("样本.bin"));
        assertFalse(RequestInspection.create(recipe,frozen,null).render(true).contains("北区"));
        var copy = frozen.body();
        copy[0] = 0;
        assertArrayEquals(expected.toByteArray(),frozen.bodyStream().readAllBytes());
    }

    @Test void hexAndFileAreRawBinaryEvenIfInvalidUtf8OrEmpty() throws Exception {
        var file = sample();
        var raw = binary(file,"image/png");
        assertEquals("image/png",raw.contentType());
        assertArrayEquals(ORIGINAL,raw.assemble());
        assertArrayEquals(ORIGINAL,hex("00 01ff 80\r\n0D\t0a00",OCTET_STREAM).assemble());
        assertEquals(sha(ORIGINAL),file.digest());
        var empty = binary(UploadFile.select(Files.createFile(dir.resolve("empty"))),OCTET_STREAM);
        assertEquals(0,empty.length());
        assertEquals(OCTET_STREAM,draft(empty,SignatureRule.none()).freeze("",Instant.now(),"",Authorization.EMPTY).contentType());
        for (var input : List.of("","\t ","00 0","0 A","0xAF","AB:00","AC_GG","ＦＦ","GG","00".repeat(JsonMessage.REQUEST_BYTES+1))) {
            assertThrows(IllegalArgumentException.class,() -> hex(input,OCTET_STREAM));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"body","body,method","path,body","method,body,path","method,body-sha256,path"})
    void standardHmacSignsBytesAtEachPositionAndNeverDecodesOrRevealsThem(String fields) throws Exception {
        var rule = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,List.of(fields.split(",")),SignatureRule.Unit.SECONDS,
                SignatureRule.Separator.CRLF,SignatureRule.Output.HEX,SignatureRule.KeyFormat.UTF8,"","","X-Signature");
        var file = sample();
        var empty = UploadFile.select(Files.createFile(dir.resolve("zero")));
        for (var upload : List.of(binary(file,OCTET_STREAM),binary(empty,OCTET_STREAM),multipart(List.of(
                Part.text("hidden","PRIVATE-FIELD"),Part.file("file",file,"demo.bin",OCTET_STREAM)),BOUNDARY))) {
            var recipe = draft(upload,rule);
            var frozen = recipe.freeze("",Instant.EPOCH,"",new Authorization("","synthetic-key",null));
            var input = new ByteArrayOutputStream();
            for (int i=0;i<rule.parts().size();i++) {
                if (i>0) input.write("\r\n".getBytes(UTF_8));
                input.write(switch (rule.parts().get(i)) {
                    case "body" -> frozen.body();
                    case "body-sha256" -> sha(frozen.body()).getBytes(UTF_8);
                    case "method" -> "POST".getBytes(UTF_8);
                    case "path" -> "/data".getBytes(UTF_8);
                    default -> throw new AssertionError();
                });
            }
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec("synthetic-key".getBytes(UTF_8),"HmacSHA256"));
            var expected = HexFormat.of().formatHex(mac.doFinal(input.toByteArray()));
            assertEquals(expected,frozen.headers().get("X-Signature"));
            assertEquals(sha(input.toByteArray()),frozen.material().inputDigest());
            assertEquals(input.size(),frozen.material().length());
            var view = RequestInspection.create(recipe,frozen,null);
            if (rule.parts().contains("body")) assertEquals("",view.signingInput());
            for (var text : List.of("PRIVATE-FIELD","demo.bin","private-device","synthetic-key",expected)) {
                assertFalse(view.render(true).contains(text));
            }
            assertThrows(IllegalArgumentException.class,() -> rule.inputOnly(recipe,Instant.EPOCH,""));
        }
    }

    @Test void changedDeletedReplacedOrNonregularFilesNeverFallBackToOlderBytes() throws Exception {
        Path file = dir.resolve("private-device.bin");
        var raw = binary(sample(),OCTET_STREAM);
        var time = Files.getLastModifiedTime(file);
        Files.write(file,new byte[ORIGINAL.length]);
        Files.setLastModifiedTime(file,time);
        var failure = assertThrows(UploadFile.Unavailable.class,raw::assemble);
        assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains(file.toString()));
        Files.delete(file);
        assertThrows(UploadFile.Unavailable.class,raw::assemble);
        Files.write(file,ORIGINAL);
        Files.setLastModifiedTime(file,time);
        assertThrows(UploadFile.Unavailable.class,raw::assemble);
        var fresh = binary(UploadFile.select(file),OCTET_STREAM);
        assertArrayEquals(ORIGINAL,fresh.assemble());
        Files.delete(file);
        assertThrows(UploadFile.Unavailable.class,fresh::assemble);
        Files.write(file,ORIGINAL);
        Files.setLastModifiedTime(file,time);
        assertThrows(UploadFile.Unavailable.class,fresh::assemble);
        assertArrayEquals(ORIGINAL,binary(UploadFile.select(file),OCTET_STREAM).assemble());
        assertThrows(IllegalArgumentException.class,() -> UploadFile.select(dir));
        assertThrows(IllegalArgumentException.class,() -> UploadFile.select(dir.resolve("child/../private-device.bin")));
        Thread.currentThread().interrupt();
        try { assertThrows(CancellationException.class,raw::assemble); }
        finally { Thread.interrupted(); }
    }

    @Test void rejectInvalidMetadataCollisionExtraHeadersAndAmbiguousBodySources() throws Exception {
        var file = sample();
        for (var bad : List.of(""," "," X","\"foo","a\nx","x\r\nHeader: value","x\\z","x\u202Ey","a".repeat(513))) {
            assertThrows(IllegalArgumentException.class,() -> Part.text(bad,"ok"));
            assertThrows(IllegalArgumentException.class,() -> Part.file("img",file,bad,OCTET_STREAM));
        }
        for (var bad : List.of("..",".","C:foo","dir/file.png")) {
            assertThrows(IllegalArgumentException.class,() -> Part.file("img",file,bad,OCTET_STREAM));
        }
        for (var bad : List.of("","text","*/json","image/", "text/plain; charset=utf-8","multipart/form-data","a/b\nX: y")) {
            assertThrows(IllegalArgumentException.class,() -> binary(file,bad));
        }
        assertThrows(IllegalArgumentException.class,() -> Part.json("order","not json"));
        assertThrows(IllegalArgumentException.class,() -> multipart(List.of(Part.text("x","v")),"x\r\n"));
        var collision = multipart(List.of(Part.text("x","aa\r\n--"+BOUNDARY+"\r\n")),BOUNDARY);
        assertThrows(IllegalArgumentException.class,collision::assemble);
        var crafted = UploadFile.select(Files.writeString(dir.resolve("crafted"),"--"+BOUNDARY+"--"));
        assertThrows(IllegalArgumentException.class,() -> multipart(List.of(Part.file("f",crafted,"x",OCTET_STREAM)),BOUNDARY).assemble());
        var body = binary(file,OCTET_STREAM);
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/","x",List.of(),Auth.NONE,"",
                SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,BodyType.BINARY,body));
        for (var bad : List.of(BodyType.MULTIPART,BodyType.JSON,BodyType.TEXT,BodyType.XML)) {
            assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/","",List.of(),Auth.NONE,"",
                    SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,bad,body));
        }
        for (var method : List.of("GET","DELETE","HEAD","OPTIONS")) {
            assertThrows(IllegalArgumentException.class,() -> new RequestRecipe(method,"/","",List.of(),Auth.NONE,"",
                    SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,BodyType.BINARY,body));
        }
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/","",List.of(new Header("Content-Type","x/y")),
                Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,BodyType.BINARY,body));
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/","",List.of(),
                Auth.NONE,"",SignatureRule.demo(),ResponseRule.NONE,new BodySlots("/t",""),null,BodyType.BINARY,body));
    }

    @Test void limitsCoverPartsTextFilesAndAllFramingBytes() throws Exception {
        var text = Part.text("empty","");
        assertThrows(IllegalArgumentException.class,() -> multipart(List.of(),BOUNDARY));
        assertEquals(MAX_PARTS,multipart(Collections.nCopies(MAX_PARTS,text),BOUNDARY).partCount());
        assertThrows(IllegalArgumentException.class,() -> multipart(Collections.nCopies(MAX_PARTS+1,text),BOUNDARY));
        var repeated = Part.file("files",sample(),"x",OCTET_STREAM);
        assertThrows(IllegalArgumentException.class,() -> multipart(Collections.nCopies(MAX_FILES+1,repeated),BOUNDARY));
        var longText = Part.text("text","a".repeat(JsonMessage.REQUEST_BYTES/2+1));
        assertThrows(IllegalArgumentException.class,() -> multipart(List.of(longText,longText),BOUNDARY));
        Path path = dir.resolve("size.bin");
        try (var file = new RandomAccessFile(path.toFile(),"rw")) { file.setLength(MAX_BYTES); }
        var max = UploadFile.select(path);
        assertEquals(MAX_BYTES,binary(max,OCTET_STREAM).length());
        assertThrows(IllegalArgumentException.class,() -> multipart(List.of(Part.file("file",max,"max.bin",OCTET_STREAM)),BOUNDARY));
        try (var file = new RandomAccessFile(path.toFile(),"rw")) { file.setLength(MAX_BYTES+1); }
        assertThrows(IllegalArgumentException.class,() -> UploadFile.select(path));
    }
}
