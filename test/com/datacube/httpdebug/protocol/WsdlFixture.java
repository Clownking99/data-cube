package com.datacube.httpdebug.protocol;

public final class WsdlFixture {
    private WsdlFixture() {}
    public static final String SOURCE="""
            <?xml version="1.0" encoding="UTF-8"?>
            <definitions xmlns="http://schemas.xmlsoap.org/wsdl/" targetNamespace="urn:datacube"
                         xmlns:tns="urn:datacube" xmlns:xsd="http://www.w3.org/2001/XMLSchema"
                         xmlns:soap="http://schemas.xmlsoap.org/wsdl/soap/"
                         xmlns:soap12="http://schemas.xmlsoap.org/wsdl/soap12/">
              <types>
                <xsd:schema elementFormDefault="qualified" targetNamespace="urn:datacube">
                  <xsd:element name="GetOrder" type="tns:OrderInput"/>
                  <xsd:complexType name="OrderInput">
                    <xsd:sequence>
                      <xsd:element name="id" type="xsd:string"/>
                      <xsd:element name="qty" type="xsd:int"/>
                    </xsd:sequence>
                  </xsd:complexType>
                  <xsd:element name="GetOrderResponse">
                    <xsd:complexType>
                      <xsd:sequence>
                        <xsd:element name="id" type="xsd:string"/>
                        <xsd:element name="code" type="xsd:string"/>
                      </xsd:sequence>
                    </xsd:complexType>
                  </xsd:element>
                </xsd:schema>
              </types>
              <message name="OrderInputMessage"><part name="parameters" element="tns:GetOrder"/></message>
              <message name="OrderOutputMessage"><part name="parameters" element="tns:GetOrderResponse"/></message>
              <portType name="Orders">
                <operation name="FetchOrder">
                  <input message="tns:OrderInputMessage"/>
                  <output message="tns:OrderOutputMessage"/>
                </operation>
              </portType>
              <binding name="Order11" type="tns:Orders">
                <soap:binding transport="http://schemas.xmlsoap.org/soap/http" style="document"/>
                <operation name="FetchOrder">
                  <soap:operation soapAction="urn:datacube:GetOrder"/>
                  <input><soap:body use="literal"/></input>
                  <output><soap:body use="literal"/></output>
                </operation>
              </binding>
              <binding name="Order12" type="tns:Orders">
                <soap12:binding transport="http://schemas.xmlsoap.org/soap/http" style="document"/>
                <operation name="FetchOrder">
                  <soap12:operation soapAction="urn:datacube:GetOrder"/>
                  <input><soap12:body use="literal"/></input>
                  <output><soap12:body use="literal"/></output>
                </operation>
              </binding>
              <service name="OrdersService">
                <port name="OrderSoap" binding="tns:Order11"><soap:address location="https://api.example.test/service11"/></port>
                <port name="OrderSoap12" binding="tns:Order12"><soap12:address location="https://api.example.test/service12"/></port>
              </service>
            </definitions>
            """;
}
