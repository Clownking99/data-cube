package com.datacube.httpdebug.protocol;

import org.w3c.dom.*;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

/** Parsing is opt-in for SOAP and WSDL. Plain XML requests stay opaque. */
final class BoundedXml {
    private BoundedXml() {}

    static Element root(String raw,int limit) {
        JsonMessage.utf8(raw,limit);
        if (raw.chars().filter(c -> c=='<').limit(32769).count()>32768) {
            throw new IllegalArgumentException("XML 元素过多，请缩小报文");
        }
        try {
            var factory = DocumentBuilderFactory.newDefaultNSInstance();
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities",false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities",false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
            factory.setAttribute("jdk.xml.maxElementDepth",64);
            factory.setAttribute("jdk.xml.elementAttributeLimit",64);
            factory.setAttribute("jdk.xml.maxXMLNameLimit",512);
            var parser = factory.newDocumentBuilder();
            parser.setEntityResolver((id,url) -> { throw new SAXException(); });
            parser.setErrorHandler(new DefaultHandler() {
                @Override public void error(SAXParseException e) throws SAXException { throw e; }
                @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
            });
            String text = raw.startsWith("\ufeff") ? raw.substring(1) : raw;
            var doc = parser.parse(new InputSource(new StringReader(text)));
            if (doc.getXmlEncoding()!=null && !"UTF-8".equalsIgnoreCase(doc.getXmlEncoding())) {
                throw new IllegalArgumentException("XML 声明请使用 UTF-8");
            }
            if (!"1.0".equals(doc.getXmlVersion())) throw new IllegalArgumentException("仅支持 XML 1.0");
            return doc.getDocumentElement();
        } catch (SAXParseException e) {
            throw new IllegalArgumentException("XML 格式、DTD 或限额错误（第 "+e.getLineNumber()+" 行，第 "+e.getColumnNumber()+" 列）");
        } catch (javax.xml.parsers.ParserConfigurationException | SAXException | java.io.IOException e) {
            throw new IllegalArgumentException("无法按受限模式读取 XML");
        }
    }

    static boolean is(Element item,String ns,String name) {
        return ns.equals(item.getNamespaceURI()) && name.equals(item.getLocalName());
    }

    static List<Element> children(Element e) {
        var list = new ArrayList<Element>();
        for (var n = e.getFirstChild();n!=null;n=n.getNextSibling()) if (n instanceof Element item) list.add(item);
        return list;
    }

    static List<Element> children(Element e,String ns,String name) {
        return children(e).stream().filter(item -> is(item,ns,name)).toList();
    }

    static String escape(String value) {
        return value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
                .replace("\"","&quot;").replace("'","&apos;");
    }
}
