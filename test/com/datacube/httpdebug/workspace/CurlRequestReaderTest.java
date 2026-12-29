package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.workspace.RequestDraft.*;
import static com.datacube.httpdebug.workspace.RequestExport.*;
import static org.junit.jupiter.api.Assertions.*;

class CurlRequestReaderTest {
    private static RequestDraft parse(String source,boolean keep) {
        var doc=ApiImport.parse(source,new ApiImport.Options(keep,true,true));
        assertEquals("cURL",doc.format());
        var row=doc.rows().getFirst();
        assertTrue(row.supported(),row.notices().toString());
        return row.entry().draft();
    }

    @Test void oneReviewedPatchKeepsRepeatedParametersAndDropsTransportAndCredentials() {
        var command="""
                curl --location --compressed -XPATCH 'https://excluded.example/orders/42?tag=A&tag=B&token=excluded-1' \\
                    -H 'Authorization: Bearer excluded-2' -H 'Cookie: value=excluded-3' \\
                    -H 'X-Group: East' -H 'X-Timestamp: excluded-4' \\
                    --json '{"sku":"公开","qty":2,"secret":"excluded-5"}'
                """;
        var result=parse(command,true);
        assertEquals("PATCH",result.method());
        assertEquals("/orders/42?tag=A&tag=B",result.target());
        assertEquals(Auth.BEARER,result.auth());
        assertFalse(result.destination().bound());
        assertEquals(List.of(new Header("X-Group","East"),new Header("Accept","application/json")),result.headers());
        assertFalse(result.overview().contains("excluded"));
        assertEquals("{\"sku\":\"公开\",\"qty\":2}",result.body());
        var empty=parse(command,false);
        assertEquals("/orders/42?tag=example&tag=example",empty.target());
        assertEquals("{\"sku\":\"example\",\"qty\":0}",empty.body());
        assertFalse(empty.overview().contains("East"));
    }

    @Test void repeatedDataAddsFormFieldsWhileBasicPasswordIsNotImported() {
        var d=parse("curl.exe -u 'foo:excluded' -d 'city=A+B' -d 'city=A%2BB' -b 'x=excluded' https://example.invalid/write",true);
        assertEquals(BodyType.FORM,d.type());
        assertEquals("city=A+B&city=A%2BB",d.body());
        assertEquals(Auth.BASIC,d.auth());
        assertEquals("POST",d.method());
        assertFalse(d.overview().contains("excluded"));
        assertEquals("HEAD",parse("curl -I https://example.invalid",false).method());
    }

    @ParameterizedTest @EnumSource(value=Format.class,names={"BASH","POWERSHELL"})
    void exportedQuotedDataRoundTripsThroughTheEditableImporter(Format format) {
        for (var type:List.of(BodyType.JSON,BodyType.TEXT,BodyType.XML,BodyType.FORM,BodyType.SOAP12)) {
            var raw=switch(type) {
                case JSON -> "{\"name\":\"O'Neil & 李\", \"part\":\"{{value}}\", \"qty\":1.20}";
                case TEXT -> "@text 'one' \\two & \u0060 $literal \n尾行";
                case FORM -> "name=O%27Neil&name=two%20words&k=%2b";
                case XML -> "<item note=\"it's ok\">A&amp;B</item>";
                default -> SoapMessage.envelope(type,"<Get/>");
            };
            var draft=new RequestDraft(new Destination("","https://example.invalid"),ServiceBinding.Risk.WRITE,type.soap()?"POST":"PUT",
                    "/orders/{{id}}?k=o%27k&k=other",List.of(new Header("X-Group","O'Neil")),type,raw,
                    type.soap()?"urn:get":"",Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE);
            var command=curl(format,draft,true,true).text();
            var other=parse(command,true);
            // HTTP has no DataCube impact flag. A POST must be classified again after importing.
            var expected=new RequestDraft(Destination.UNBOUND,type.soap()?ServiceBinding.Risk.UNKNOWN:ServiceBinding.Risk.WRITE,
                    draft.method(),draft.target(),draft.headers(),type,raw,draft.action(),Auth.NONE,"",SignatureRule.none(),BodySlots.NONE,Checks.NONE);
            assertEquals(expected,other,command);
        }
    }

    @ParameterizedTest @ValueSource(strings={
            "curl -K filename","curl --data @filename https://example.invalid",
            "curl -H @file https://example.invalid","curl https://example.invalid | echo ignored",
            "curl --upload-file name https://example.invalid","curl--trace", "curl --insecure https://example.invalid",
            "curl https://example.invalid --next https://example.invalid",
            "curl $(other)","curl --url file:///ignored","curl -d @- https://example.invalid",
            "curl https://example.invalid https://example.invalid","curl -b private.txt https://example.invalid",
            "curl 'https://example.invalid'\ncurl https://example.invalid"})
    void importerIsNotACommandRunner(String input) {
        assertThrows(IllegalArgumentException.class,() -> ApiImport.parse(input,ApiImportTest.DATA));
    }
}
