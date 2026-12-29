package com.datacube.httpdebug.protocol;

import org.junit.jupiter.api.Test;
import static com.datacube.httpdebug.protocol.RequestRecipe.BodyType.*;
import static org.junit.jupiter.api.Assertions.*;

class WsdlCatalogTest {
    private static final String SOURCE=WsdlFixture.SOURCE;

    @Test void correlatesEachBindingWithItsOwnPortAndMessageElement() {
        var catalog=WsdlCatalog.parse(SOURCE);
        assertEquals(2,catalog.operations().size());
        assertTrue(catalog.notices().isEmpty());
        for (int i=0;i<2;i++) {
            var op=catalog.operations().get(i);
            assertEquals(i==0?SOAP11:SOAP12,op.version());
            assertEquals("FetchOrder",op.name());
            assertEquals("OrdersService",op.service());
            assertEquals("https://api.example.test/service"+(11+i),op.address());
            assertEquals("urn:datacube:GetOrder",op.action());
            assertTrue(op.notice().isEmpty());
            var message=SoapMessage.request(op.version(),op.message());
            assertEquals("GetOrder",message.operation());
            assertEquals("0",message.field("/GetOrder/qty").text());
            assertEquals("",message.field("/GetOrder/id").text());
            var doc=BoundedXml.root(op.message(),WsdlCatalog.LIMIT);
            assertEquals(1,doc.getElementsByTagNameNS("urn:datacube","qty").getLength());
            assertTrue(op.message().contains("<qty>0</qty>"));
            assertFalse(op.message().contains("Response"));
        }
    }

    @Test void usesOnlyTheLocalQualifiedDefinitionAndWarnsAboutExternalSchemaOrIncompleteSamples() {
        String external=SOURCE.replace("<types>","<import location=\"file:///not-read.wsdl\"/><types>")
                .replace("type=\"tns:OrderInput\"","type=\"other:OrderInput\" xmlns:other=\"urn:other\"")
                .replace("<xsd:element name=\"GetOrder\"","<xsd:include schemaLocation=\"https://example.invalid/schema.xsd\"/><xsd:element name=\"GetOrder\"");
        var catalog=WsdlCatalog.parse(external);
        assertTrue(catalog.notices().getFirst().contains("未加载"));
        var op=catalog.operations().getFirst();
        assertTrue(op.notice().contains("外部"));
        assertFalse(op.message().contains("qty"));
        assertFalse(op.message().contains("example.invalid"));
        assertFalse(catalog.toString().contains("file:"));
    }

    @Test void unsafeEndpointIsNotCopiedAndMissingServiceDoesNotInventHost() {
        for (String unsafe:java.util.List.of("https://u:private@example.test","file:///sample","https://example.test/a?api_key=abc",
                "http://example.test/a#credentials","//example.test/path","https://example.test/{{host}}")) {
            var op=WsdlCatalog.parse(SOURCE.replace("https://api.example.test/service11",unsafe)).operations().getFirst();
            assertEquals("",op.address());
            assertTrue(op.notice().contains("服务地址"));
        }
        var noService=WsdlCatalog.parse(SOURCE.replaceAll("(?s)<service .*?</service>",""));
        assertEquals(2,noService.operations().size());
        assertEquals("",noService.operations().getFirst().address());
    }

    @Test void rpcLiteralWrapsParametersAndDoesNotUseOutputOrOtherVersions() {
        var catalog=WsdlCatalog.parse(SOURCE.replace("style=\"document\"","style=\"rpc\"")
                .replace("<part name=\"parameters\" element=\"tns:GetOrder\"/>","<part name=\"number\" type=\"xsd:int\"/>")
                .replace("<soap:body use=\"literal\"","<soap:body namespace=\"urn:rpc\" use=\"literal\""));
        var op=catalog.operations().getFirst();
        assertTrue(op.message().contains("<FetchOrder xmlns=\"urn:rpc\">"));
        assertTrue(op.message().contains("<number xmlns=\"\">0</number>"));
        assertEquals("0",SoapMessage.request(op.version(),op.message()).field("/FetchOrder/number").text());
    }

    @Test void rejectsMalformedDocumentsEncodedBindingsAndExternalDtds() {
        for (String bad:java.util.List.of("<notWsdl/>",SOURCE.replace("use=\"literal\"","use=\"encoded\""),
                SOURCE.replace("http://schemas.xmlsoap.org/soap/http","urn:not-http"),
                SOURCE.replace("<definitions ","<!DOCTYPE definitions SYSTEM 'file:///must-not-open'><definitions "),
                SOURCE.replace("<types>","<portType name=\"Orders\"/><types>"),
                SOURCE.replace("tns:Orders","unknown:Orders"),"x".repeat(WsdlCatalog.LIMIT+1))) {
            assertThrows(IllegalArgumentException.class,() -> WsdlCatalog.parse(bad));
        }
    }

    @Test void boundedRecursiveTypesAndMultipleSchemasDoNotLoopOrReadDefaults() {
        var op=WsdlCatalog.parse(SOURCE.replace("name=\"qty\" type=\"xsd:int\"",
                "name=\"qty\" type=\"tns:OrderInput\" maxOccurs=\"unbounded\"")
                .replace("name=\"id\" type=\"xsd:string\"","name=\"id\" type=\"xsd:string\" default=\"hidden\""))
                .operations().getFirst();
        assertTrue(op.notice().contains("递归"));
        assertTrue(op.notice().contains("重复"));
        assertFalse(op.message().contains("hidden"));
        assertTrue(op.message().length()<1024);
    }
}
