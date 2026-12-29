package com.datacube.httpdebug.protocol;

import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static com.datacube.httpdebug.protocol.RequestRecipe.BodyType.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class SoapMessageTest {
    private static RequestRecipe recipe(BodyType type,String action,String payload) {
        return new RequestRecipe("POST","/Service.asmx",payload,List.of(),Auth.NONE,"",SignatureRule.none(),
                ResponseRule.NONE,BodySlots.NONE,null,type,null,action);
    }

    @ParameterizedTest @EnumSource(value=BodyType.class,names={"SOAP11","SOAP12"})
    void sendsVersionSpecificHeadersAndPreservesXmlAndEscapes(BodyType type) {
        var xml=SoapMessage.envelope(type,"  <m:Get xmlns:m=\"urn:test\"><m:id>{{id}}</m:id><x a=\"&amp;\"/></m:Get>").replace("\n","\r\n");
        var body=VariableReferences.body(type,xml,BodySlots.NONE,k -> FlowValue.string("A&B<中>\"'{{nested}}"));
        assertEquals(xml.replace("{{id}}","A&amp;B&lt;中&gt;&quot;&apos;{{nested}}"),body);
        var request=recipe(type,"urn:Get",body);
        var frozen=request.freeze("",PublicSample.CLOCK,PublicSample.NONCE,Authorization.EMPTY);
        assertArrayEquals(body.getBytes(UTF_8),frozen.body());
        assertEquals(type,SoapMessage.requestType(frozen.contentType()));
        if (type==SOAP11) {
            assertEquals("\"urn:Get\"",frozen.headers().get("SOAPAction"));
            assertEquals("text/xml; charset=UTF-8",frozen.contentType());
        } else {
            assertNull(frozen.headers().get("SOAPAction"));
            assertEquals("application/soap+xml; charset=UTF-8; action=\"urn:Get\"",frozen.contentType());
        }
        var empty=recipe(type,"",body).freeze("",PublicSample.CLOCK,PublicSample.NONCE,Authorization.EMPTY);
        assertEquals(type.contentType(),empty.contentType());
        assertEquals(type==SOAP11?"\"\"":null,empty.headers().get("SOAPAction"));
        assertTrue(RequestInspection.create(request,frozen,null).overview().contains("urn:Get"));
    }

    @ParameterizedTest @ValueSource(strings={"<a x='{{x}}'/>","<a><!--{{x}}--></a>","<a><![CDATA[{{x}}]]></a>",
            "<a>prefix{{x}}</a>","<a><token>{{x}}</token></a>","<a>{{x}}<other/></a>","<a><b>{{x}}</b><c>&#123;{x}}</c></a>"})
    void onlyWholePlainBusinessTextMayConsumeVariables(String payload) {
        var xml=SoapMessage.envelope(SOAP11,payload);
        assertThrows(IllegalArgumentException.class,() -> SoapMessage.expand(SOAP11,xml,k -> FlowValue.string("x")));
    }

    @Test void neverReplacesHeaderMarkupOrInterpolatesTwice() {
        var text=SoapMessage.envelope(SOAP11,"<Query/>").replace("<soap:Body>","<soap:Header><id>{{id}}</id></soap:Header><soap:Body>");
        assertThrows(IllegalArgumentException.class,() -> SoapMessage.expand(SOAP11,text,k -> FlowValue.string("x")));
        AtomicInteger n=new AtomicInteger();
        var source=SoapMessage.envelope(SOAP12,"<Send><id>{{name}}</id><name>{{name}}</name></Send>");
        assertEquals(source.replace("{{name}}","{{next}}"),SoapMessage.expand(SOAP12,source,k -> {
            n.incrementAndGet();
            return FlowValue.string("{{next}}");
        }));
        assertEquals(2,n.get());
    }

    @Test void requestMetadataCannotBeOverriddenByFieldsAuthOrSigning() {
        var xml=SoapMessage.envelope(SOAP11,"<Get/>");
        for (var action:List.of("a\"b"," leading","x\r\nHidden: 1","https://name:pwd@example.org/","x".repeat(1025))) {
            assertThrows(IllegalArgumentException.class,() -> recipe(SOAP11,action,xml));
        }
        assertThrows(IllegalArgumentException.class,() -> recipe(SOAP12,"relative",SoapMessage.envelope(SOAP12,"<Get/>")));
        assertThrows(IllegalArgumentException.class,() -> recipe(BodyType.XML,"urn:get",xml));
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/",xml,List.of(new Header("soapaction","v")),Auth.NONE,
                "",SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,SOAP11));
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("POST","/",xml,List.of(),Auth.API_KEY,
                "SOAPAction",SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,SOAP11));
        assertThrows(IllegalArgumentException.class,() -> new RequestRecipe("PUT","/",xml,List.of(),Auth.NONE,
                "",SignatureRule.none(),ResponseRule.NONE,BodySlots.NONE,null,SOAP11));
        var production=new ServiceBinding("正式", ServiceBinding.Environment.PRODUCTION,"网关","https://example.test","","","","","");
        assertThrows(IllegalArgumentException.class,() -> production.destination(recipe(SOAP11,"urn:get",xml)));
    }

    @Test void envelopeStructureVersionAndBoundariesAreStrict() {
        String source=SoapMessage.envelope(SOAP11,"<Get/>");
        for (String invalid:List.of(source.replace("UTF-8","GBK"),source.replace("<Get/>",""),source.replace("<Get/>","<Get/><Get/>"),
                source.replace("<Get/>","<soap:Fault/>"),source.replace("</soap:Body>","</soap:Body><soap:Body/>"),
                source.replace("</soap:Body>","</soap:Body><soap:Header/>"),source.replace("<Get/>","not XML<Get/>"),
                source.replace("<Get/>","<a>".repeat(65)+"</a>".repeat(65)),
                source.replace("<Get/>","<a>"+"<i/>".repeat(33000)+"</a>"),
                source.replace("<Get/>","<a>"+"x".repeat(JsonMessage.REQUEST_BYTES)+"</a>"))) {
            assertThrows(IllegalArgumentException.class,() -> SoapMessage.request(SOAP11,invalid));
        }
        assertThrows(IllegalArgumentException.class,() -> SoapMessage.response(SOAP12,source));
        String dtd=source.replace("<soap:Envelope","<!DOCTYPE Envelope [<!ENTITY x SYSTEM 'file:///private-marker'>]><soap:Envelope")
                .replace("<Get/>","<Get>&x;</Get>");
        var error=assertThrows(IllegalArgumentException.class,() -> SoapMessage.request(SOAP11,dtd));
        assertFalse(error.getMessage().contains("private-marker"));
        assertDoesNotThrow(() -> recipe(BodyType.XML,"",dtd));
    }

    @Test void pathsRequireUniqueMatchingNamesOrExplicitOneBasedIndexesAndNeverReadAttributes() {
        var message=SoapMessage.response(SOAP12,SoapMessage.envelope(SOAP12,
                "<m:Reply xmlns:m=\"urn:m\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"><a>01</a>"
                        +"<m:a>02</m:a><m:b><![CDATA[A&B]]></m:b><n xsi:nil=\"true\"/><secret>x</secret></m:Reply>"));
        assertEquals("02",message.field("/Reply/a[2]").text());
        assertEquals("A&B",message.field("/Reply/b").scalar().text());
        assertFalse(message.field("/Reply/a[3]").present());
        assertTrue(message.field("/Reply/n").present());
        assertNull(message.field("/Reply/n").text());
        assertThrows(IllegalArgumentException.class,() -> message.field("/Reply").scalar());
        for (var path:List.of("/Reply/a","/Reply/a[0]","//a","../x","/Reply/m:a","/Reply/@id","/Reply/secret","/Reply/*","/Reply/a/")) {
            assertThrows(IllegalArgumentException.class,() -> message.field(path));
        }
    }

    @Test void soap12FaultReasonIsAnExplicitFailureAndNotADiagnosticValue() {
        var message=SoapMessage.response(SOAP12,SoapMessage.envelope(SOAP12,
                "<soap:Fault><soap:Code><soap:Value>soap:Sender</soap:Value></soap:Code>"
                        +"<soap:Reason><soap:Text xml:lang=\"zh\">未授权</soap:Text></soap:Reason></soap:Fault>"));
        assertTrue(message.fault());
        assertTrue(message.description().contains("未授权"));
        assertTrue(message.description().contains("soap:Sender"));
        assertFalse(message.toString().contains("未授权"));
        assertThrows(IllegalArgumentException.class,() -> message.field("/Fault/Reason/Text"));
    }
}
