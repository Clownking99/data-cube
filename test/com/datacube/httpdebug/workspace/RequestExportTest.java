package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import com.datacube.httpdebug.workspace.RequestCollections.Entry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.nio.file.*;
import java.util.*;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.workspace.RequestExport.*;
import static org.junit.jupiter.api.Assertions.*;

class RequestExportTest {
    private static final Destination HOST=new Destination("","https://example.test/edge");
    private static RequestDraft original(BodyType type,String body,Auth auth,String name) {
        return new RequestDraft(HOST,ServiceBinding.Risk.WRITE,"POST","/ship/{{baseUrl}}?x=1&x=2&ref={{ref}}",
                List.of(new Header("X-Org","clinic"),new Header("X-Id","{{id}}")),type,body,type.soap()?"urn:Get":"",
                auth,name,SignatureRule.none(),BodySlots.NONE,Checks.NONE);
    }

    @Test void defaultsDoNotExportLiteralBusinessValuesOrTheService() {
        var d=original(BodyType.JSON,"{\"x\":\"user-value\",\"order\":\"{{id}}\",\"enabled\":true}",Auth.BEARER,"");
        var result=collection("业务",List.of(new Entry("退单",d)),false);
        var raw=result.text();
        assertFalse(raw.contains("clinic") || raw.contains("user-value") || raw.contains("example.test"));
        var doc=JsonMessage.parse(raw);
        assertEquals("baseUrl2",doc.path("variable").path(0).path("key").asString());
        var req=doc.at("/item/0/request");
        assertEquals("{{baseUrl2}}/ship/{{baseUrl}}?x=example&x=example&ref={{ref}}",req.path("url").asString());
        assertEquals("{\"x\":\"example\",\"order\":\"{{id}}\",\"enabled\":false}",req.at("/body/raw").asString());
        assertEquals("",req.at("/auth/bearer/0/value").asString());
        assertFalse(doc.has("event"));
        assertFalse(result.toString().contains("user-value"));
    }

    @Test void roundTripsJsonFormXmlAndSoapWithOnlyAuthDeclarationsAndNoEnvironment(@TempDir Path dir) throws Exception {
        var list=List.of(new Entry("JSON",original(BodyType.JSON," {\"value\":1.20, \"id\":\"{{id}}\"} ",Auth.BASIC,"")),
                new Entry("表单",original(BodyType.FORM,"x=2&x=a+b",Auth.API_KEY,"X-API-Key")),
                new Entry("XML",original(BodyType.XML,"<item>原文</item>",Auth.NONE,"")),
                new Entry("文本",original(BodyType.TEXT,"plain contents",Auth.BEARER,"")),
                new Entry("旧版",original(BodyType.SOAP11,SoapMessage.envelope(BodyType.SOAP11,"<Get/>"),Auth.API_KEY_QUERY,"client")),
                new Entry("新版",original(BodyType.SOAP12,SoapMessage.envelope(BodyType.SOAP12,"<Get/>"),Auth.NONE,"")));
        assertThrows(IllegalArgumentException.class,()->collection("一组请求",list,false));
        var result=collection("一组请求",list,true);
        assertFalse(result.text().contains("example.test"));
        var file=dir.resolve(result.fileName());
        result.write(file);
        assertThrows(FileAlreadyExistsException.class,()->result.write(file));
        assertEquals(result.text(),Files.readString(file));
        var parsed=ApiImport.parse(Files.readString(file),ApiImportTest.DATA);
        assertEquals(list.size(),parsed.rows().size());
        for (int i=0;i<list.size();i++) {
            var row=parsed.rows().get(i);
            var d=list.get(i).draft();
            assertTrue(row.supported(),row.notices().toString());
            assertEquals(d.target(),row.entry().draft().target());
            assertEquals(d.body(),row.entry().draft().body());
            assertEquals(d.auth(),row.entry().draft().auth());
            assertEquals(d.authName(),row.entry().draft().authName());
            assertEquals(d.headers(),row.entry().draft().headers());
            assertEquals(d.type(),row.entry().draft().type());
            assertEquals(d.action(),row.entry().draft().action());
            assertFalse(row.entry().draft().destination().bound());
        }
    }

    @ParameterizedTest @EnumSource(value=Format.class,names={"BASH","POWERSHELL"})
    void commandUsesOnlyQuotedLiteralsAndNeverReadsAnAtPath(Format format) {
        var d=original(BodyType.TEXT,"@local-file '$(test)' & \u0060 + 中文",Auth.API_KEY_QUERY,"apiKey");
        var out=curl(format,d,true,true);
        assertTrue(out.text().startsWith(format==Format.BASH?"curl --disable --globoff":"curl.exe --disable --globoff"));
        assertTrue(out.text().contains("--data-raw '@local-file "));
        assertTrue(out.text().contains(format==Format.BASH?"'\\''$(test)'\\''":"''$(test)''"));
        assertTrue(out.text().contains("--url 'https://example.test/edge/ship/"));
        assertFalse(out.text().contains("apiKey"));
        assertFalse(curl(format,d,true,false).text().contains("example.test"));
        assertThrows(IllegalArgumentException.class,()->curl(format,d,false,true));
        var soap=curl(format,original(BodyType.SOAP12,SoapMessage.envelope(BodyType.SOAP12,"<Get/>"),Auth.NONE,""),true,false);
        assertTrue(soap.text().contains("application/soap+xml; charset=UTF-8; action=\"urn:Get\""));
        assertFalse(soap.text().contains("SOAPAction:"));
    }

    @Test void avoidsExecutableSuffixAndRejectsSpecialQuoteBoundaries() {
        var d=original(BodyType.TEXT,"O\u2019Neil",Auth.NONE,"");
        assertThrows(IllegalArgumentException.class,()->curl(Format.POWERSHELL,d,true,false));
        assertEquals("curl.txt",curl(Format.BASH,d,true,false).fileName());
        assertThrows(IllegalArgumentException.class,()->curl(Format.BASH,d.withoutDestination(),true,true));
        assertThrows(IllegalArgumentException.class,()->curl(Format.BASH,original(BodyType.TEXT,"one\r\ntwo",Auth.NONE,""),true,true));
    }

    @Test void headHasNoSyntheticBodyOrContentType() {
        var d=new RequestDraft(HOST,ServiceBinding.Risk.QUERY,"HEAD","/info",List.of(),BodyType.JSON,"","",
                Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE);
        var cmd=curl(Format.BASH,d,false,false).text();
        assertTrue(cmd.contains("--head"));
        assertFalse(cmd.contains("--data")||cmd.contains("Content-Type"));
    }
}
