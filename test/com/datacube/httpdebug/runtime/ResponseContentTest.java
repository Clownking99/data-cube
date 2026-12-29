package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.SignatureRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.http.HttpHeaders;
import java.nio.ReadOnlyBufferException;
import java.util.List;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ResponseContentTest {
    private static HttpHeaders headers(String key,String... values) {
        return HttpHeaders.of(Map.of(key,List.of(values)),(k,v) -> true);
    }
    private static String name(String value) {
        return ResponseFileName.suggest(headers("Content-Disposition",value),"application/octet-stream",false);
    }

    @ParameterizedTest @ValueSource(strings={"application/yaml","application/x-yaml","application/vnd.oai.openapi",
            "application/vnd.oai.openapi+json","application/vnd.oai.openapi+yaml"})
    void supportedApiDocumentsCanBeReviewedAsText(String mime) {
        assertFalse(ResponseContent.binaryType(ResponseContent.mime(headers("Content-Type",mime+";version=3.1"))));
        assertTrue(ResponseContent.binaryType("application/octet-stream"));
    }

    @Test void unicodeNameTakesPrecedenceWithoutFormOrPathDecoding() {
        assertEquals("样本 +A+B.bin",name("Attachment; FileName=old.txt; FILENAME* = UTF-8'zh-CN'%E6%A0%B7%E6%9C%AC%20+A%2BB.bin"));
        assertEquals("a; b 1.csv",name("inline; tag=\";filename=sneaky.bin\"; filename=\"a; b 1.csv\""));
        assertEquals("test.xlsx",name("ATTACHMENT ; filename = test.xlsx"));
        for (var invalid : List.of("UTF-8''%EE%FF","UTF-8''%E","UTF-8''bad%QQ.bin","UTF-8''x%80.txt","gbk''demo.txt")) {
            assertEquals("legacy.csv",name("attachment;filename*= "+invalid+"; filename=\"legacy.csv\""));
        }
        assertEquals("response.bin",ResponseFileName.suggest(headers("Content-Disposition",
                "attachment;filename=a.bin","attachment;filename=b.bin"),"application/octet-stream",false));
        assertEquals("response.bin",name("attachment;filename=\""+"a".repeat(121)+".bin\""));
        assertEquals("response.bin",name("attachment;filename="+"a".repeat(31000)+".bin"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"../private.bin","/root.txt","C:\\fakepath\\data.json","\\\\server\\share\\file.txt",
            "..\\hidden.csv","a:stream.txt","abc.exe","invoice.pdf.lnk","image.png.cmd","foo.js","foo.ps1",
            "CON.txt","prn .csv","lpt1.bin","COM9.test.txt",".profile.txt",".","..","a. ","a?b.txt","a%2Fb.pdf",
            "a\"tail.txt"," leading.txt","a|b.json","a*.pdf","report.htm","test.svg","a\u202Etxt.bin"})
    void untrustedNameCannotChooseDirectoryDeviceOrActiveSuffix(String candidate) {
        assertEquals("response.bin",name("attachment;filename=\""+candidate+"\""));
    }

    @Test void ignoresAmbiguousAndEncodedPathSuggestions() {
        for (var hostile : List.of("filename=a.bin; FILENAME=b.bin","filename=\"unclosed.pdf",
                "filename*=UTF-8''..%2fprivate.bin","filename*=UTF-8''x%5cbackup.csv",
                "filename*=UTF-8''bad%00name.bin","filename*=UTF-8''a%0D%0Ab.bin",
                "filename*=UTF-8''a%E2%80%AEevil.bin","filename*=UTF-8''COM%C2%B9.bin",
                "filename*=UTF-8''%20.bin","filename*=UTF-8''%2Ffile.bin;filename=local.txt",
                "filename=old.bin;filename*=UTF-8''x.exe","filename=a.txt, attachment; filename=b.txt")) {
            assertEquals("response.bin",name("attachment;"+hostile),hostile);
        }
        assertEquals("response.bin",name("unknown; filename=service.pdf"));
        var empty = headers("X-Test","ignored");
        assertEquals("response.json",ResponseFileName.suggest(empty,"application/problem+json",false));
        assertEquals("response.txt",ResponseFileName.suggest(empty,"text/html",false));
        assertEquals("response.pdf",ResponseFileName.suggest(empty,"application/pdf",false));
        assertEquals("response.bin",ResponseFileName.suggest(headers("Content-Disposition",
                "attachment; filename=report.pdf"),"application/pdf",true));
    }

    @Test void ownedBytesHaveIndependentReadPositionsAndNeverExposeMutableStorage() {
        var bytes = new byte[]{0,1,2,-1};
        var original = bytes.clone();
        var h = headers("Content-Type","APPLICATION/OCTET-STREAM; charset=UTF-8");
        var body = new ResponseBody(bytes,false);
        var source = ResponseContent.capture(200,h,body,ExchangeResult.decode(h,body));
        assertNotNull(source);
        bytes[0] = 8;
        assertEquals(0,source.preview().get());
        assertEquals(0,source.preview().position());
        assertThrows(ReadOnlyBufferException.class,() -> source.preview().put((byte)3));
        var first = source.fileBytes();
        first[2] = 7;
        assertArrayEquals(original,source.fileBytes());
        assertEquals(SignatureRule.sha256(original),source.digest());
        assertTrue(source.binary());
        assertEquals("application/octet-stream",source.mediaType());
        assertFalse(source.toString().contains(source.digest()));
    }

    @Test void partialOrMalformedFramingDoesNotYieldASavableDocument() throws Exception {
        var body = new ResponseBody("{\"code\":0}".getBytes(UTF_8),false);
        var length = Integer.toString(body.value().length);
        body.checkLength(headers("Content-Length",length),"GET",200);
        body.checkLength(headers("Transfer-Encoding","chunked"),"GET",200);
        body.checkLength(headers("Content-Length","200"),"HEAD",200);
        for (var invalid : List.of(headers("Content-Length",length,length),headers("Content-Length","1"),
                headers("Content-Length","-1"),headers("Content-Length","0".repeat(20)+"9".repeat(32)),
                headers("Transfer-Encoding","identity, chunked"),HttpHeaders.of(
                        Map.of("Content-Length",List.of(length),"Transfer-Encoding",List.of("chunked")),(k,v)->true))) {
            assertThrows(IOException.class,() -> body.checkLength(invalid,"GET",200));
        }
        var h = headers("Content-Range","bytes 0-9/20");
        var fragment = ResponseContent.capture(200,h,body,ExchangeResult.decode(h,body));
        assertTrue(fragment.partial());
        assertThrows(IllegalStateException.class,fragment::fileBytes);
        for (int status : new int[]{101,204,205,304}) {
            assertNull(ResponseContent.capture(status,h,body,ExchangeResult.decode(h,body)));
        }
        var truncated = new ResponseBody(body.value(),true);
        assertNull(ResponseContent.capture(200,h,truncated,ExchangeResult.decode(h,truncated)));
    }
}
