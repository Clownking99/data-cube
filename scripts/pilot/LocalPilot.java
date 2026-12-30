package datacube.pilot;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.core.StreamReadFeature;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Optional exercise companion, compiled separately from the desktop. Uses its own synthetic profile, a
 * throwaway loopback TLS certificate and fixed public examples. Never read the operator's workspace.
 */
public final class LocalPilot implements AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();
    private static final int MAX_BODY = 16 * 1024;
    private static final Path BIN = Path.of(System.getProperty("java.home"),"bin");
    private static final String STATUS = "/api/v1/receipt-status?receiptNo=DEMO-7";
    private static final String OUTBOUND = "/gateway/v1/outbound/query";
    private static final String STOCK = "/api/v1/stock?item=A%20B&warehouse=%E5%8C%97%26%E5%8D%97";
    private static final String WRITE = "/api/v1/receipts";
    private static final String AUTH = "/auth/token";
    private static final String PREVIEW = "/api/v1/preview";
    private static final String SESSION = "/api/v1/session/";
    private static final String FLOW = "/api/v1/flow/";
    private static final String DOWNLOAD = "/api/v1/download";
    private static final List<String> METHODS = List.of("GET","POST","PUT","PATCH","DELETE","HEAD","OPTIONS");
    private static final List<String> TYPES = List.of("application/json","application/x-www-form-urlencoded",
            "text/plain; charset=UTF-8","application/xml; charset=UTF-8","application/octet-stream");
    private static final String LOGIN_FORM = "clientId=trial&clientSecret=sample";
    private static final String LOGIN = "{\"clientId\":\"trial\",\"clientSecret\":\"sample\"}";
    private static final String RECEIPT = "{\"receiptNo\":\"DEMO-7\",\"count\":3,\"confirmed\":true}";
    private static final String[] DOCUMENTS = {"01-outbound.json","02-stock.json","03-receipt.json","05-receipt-status.json"};
    private static final String[] FINGERPRINTS = {
            "08d15822185ba1e3c281be710b15ded8aca02a314eb0493311dfc956f854cd19",
            "8b52d964e01d9855b3dfb30f8de2bf020feae563162b08d296560a150c03a387",
            "a263773646f89eb03c406a8666824967114ecd199cfee6c698cbaa0ea12a7aad",
            "b02f1b66e9300f09fc16c3a33348faa80504a1939379f2898314f507ed798391"
    };

    private record Lab(String prefix,String environment,String label,String token,AtomicBoolean handled) {}
    private final List<Lab> labs = List.of(
            new Lab("/lab","TEST","演练甲","lab-demo",new AtomicBoolean()),
            new Lab("/stage","STAGING","演练乙","stage-demo",new AtomicBoolean()));
    final Path folder, home, log, stageLog;
    final HttpsServer server;
    final PilotSocket messages;
    private int counter;

    LocalPilot() throws Exception {
        folder = Files.createTempDirectory("DataCube-pilot-").toRealPath();
        home = Files.createDirectory(folder.resolve("profile"));
        log = Files.createFile(folder.resolve("pilot.log"));
        stageLog = Files.createFile(folder.resolve("stage.log"));
        Files.write(folder.resolve("upload-demo.bin"),new byte[]{0,1,2,3,10,13,-1,-128});
        Files.createDirectory(folder.resolve("tmp"));
        Files.createDirectory(folder.resolve("local"));
        Files.createDirectory(folder.resolve("roaming"));
        var ca = folder.resolve("local-demo.cer");
        var tls = certificate(ca);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1",0),8);
        PilotSocket live=null;
        try {
            live=new PilotSocket(tls,event -> observe(labs.getFirst(),event));
            messages=live;
            server.setHttpsConfigurator(new HttpsConfigurator(tls));
            server.createContext("/",this::handle);
            workspace(ca);
            server.start();
        } catch (Exception failure) {
            server.stop(0);
            if (live!=null) live.close();
            throw failure;
        }
    }

    private static String sha(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void cleanEnvironment(ProcessBuilder child) {
        child.environment().keySet().removeIf(key -> key.matches("(?i)(?:DATACUBE_.*|_JAVA_OPTIONS|JDK_JAVA_OPTIONS|JAVA_TOOL_OPTIONS|CLASSPATH)"));
    }

    private SSLContext certificate(Path ca) throws Exception {
        Path store = folder.resolve("pilot.p12");
        String random = UUID.randomUUID().toString();
        var create = new ProcessBuilder(BIN.resolve("keytool.exe").toString(),"-genkeypair","-alias","demo",
                "-keyalg","EC","-keystore",store.toString(),"-storetype","PKCS12","-storepass:env","PILOT_STORE",
                "-validity","2","-dname","CN=DataCube Local Pilot","-ext","SAN=IP:127.0.0.1","-ext","BC=ca:true")
                .directory(folder.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        cleanEnvironment(create);
        create.environment().put("PILOT_STORE",random);
        var child = create.start();
        try {
            if (!child.waitFor(30,TimeUnit.SECONDS) || child.exitValue()!=0) throw new IOException("临时证书生成失败");
            var keys = KeyStore.getInstance(store.toFile(),random.toCharArray());
            var manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            manager.init(keys,random.toCharArray());
            var ctx = SSLContext.getInstance("TLS");
            ctx.init(manager.getKeyManagers(),null,null);
            Files.write(ca,keys.getCertificate("demo").getEncoded(),StandardOpenOption.CREATE_NEW);
            return ctx;
        } finally {
            if (child.isAlive()) child.destroyForcibly().waitFor(5,TimeUnit.SECONDS);
            Files.deleteIfExists(store);
        }
    }

    private void workspace(Path ca) throws Exception {
        var root = JSON.createObjectNode().put("format","datacube-sites/1");
        var services = root.putArray("services");
        for (var lab : labs) {
            services.addObject().put("site",lab.label).put("environment",lab.environment).put("name","仅本机练习")
                    .put("url","https://127.0.0.1:"+server.getAddress().getPort()+lab.prefix)
                    .put("proxy","").put("caFile",ca.toString()).put("caHash",sha(Files.readAllBytes(ca)))
                    .put("sqlId","").put("redisId","").put("revision",UUID.randomUUID().toString()).putArray("queries");
        }
        services.addObject().put("site",labs.getFirst().label).put("environment","TEST").put("name","消息练习")
                .put("url","https://127.0.0.1:"+messages.port()+"/lab").put("proxy","")
                .put("caFile",ca.toString()).put("caHash",sha(Files.readAllBytes(ca)))
                .put("sqlId","").put("redisId","").put("revision",UUID.randomUUID().toString()).putArray("queries");
        var templates = root.putArray("templates");
        for (int i=0;i<DOCUMENTS.length;i++) {
            try (var source = LocalPilot.class.getResourceAsStream("/examples/"+DOCUMENTS[i])) {
                if (source == null) throw new IOException("演练模板缺失");
                var t = JSON.readTree(source.readNBytes(65536));
                if (!sha(t.toString().getBytes(UTF_8)).equals(FINGERPRINTS[i])) throw new IOException("演练模板版本不匹配");
                templates.add(t);
            }
        }
        Path config = Files.createDirectories(home.resolve(".datacube/ops")).resolve("workspace-v1.json");
        Files.writeString(config,root.toString(),UTF_8,StandardOpenOption.CREATE_NEW);
        Files.writeString(config.resolveSibling("workspace-v1.json.collections.json"),practiceCollection().toString(),
                UTF_8,StandardOpenOption.CREATE_NEW);
    }

    /** Public, preconfigured examples in the throwaway lab only. Starting the lab never runs them. */
    private static ObjectNode practiceCollection() throws IOException {
        var first=step("查订单","/api/v1/flow/start",false);
        try (var sample=LocalPilot.class.getResourceAsStream("/examples/order-response.schema.json")) {
            if (sample==null) throw new IOException("演练结构断言缺失");
            first.put("jsonSchema",new String(sample.readNBytes(65536),UTF_8));
        }
        first.withArray("captures").addObject().put("source","JSON").put("field","/data/orderId").put("name","orderId");
        first.withArray("captures").addObject().put("source","JSON").put("field","/data/qty").put("name","qty");
        var middle=step("核对数量","/api/v1/service12",true);
        String body="""
                <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope">
                  <s:Body>
                    <GetOrder xmlns="urn:datacube">
                      <id>{{orderId}}</id>
                      <qty>{{qty}}</qty>
                    </GetOrder>
                  </s:Body>
                </s:Envelope>""";
        middle.put("body",body);
        middle.withArray("checks").addObject().put("source","SOAP").put("field","/GetOrderResponse/code")
                .put("operator","EQ").put("expected","OK");
        middle.withArray("captures").addObject().put("source","SOAP").put("field","/GetOrderResponse/id").put("name","confirmed");
        var mismatch=middle.deepCopy().put("name","数量不符").put("body",body.replace("{{qty}}","8"));
        var last=step("核对回执","/api/v1/flow/done?id={{confirmed}}",false);
        last.withArray("checks").addObject().put("source","JSON").put("field","/orderId")
                .put("operator","EQ").put("expected","{{orderId}}");
        var root=JSON.createObjectNode().put("format","datacube-local-requests/1");
        var group=root.putArray("groups").addObject().put("name","订单示例");
        group.putArray("requests").add(first).add(middle).add(last);
        var runs=group.putArray("scenarios");
        runs.addObject().put("name","订单核对").putArray("steps").add(first).add(middle).add(last);
        runs.addObject().put("name","数量异常").putArray("steps").add(first).add(mismatch).add(last);
        return root;
    }

    private static ObjectNode step(String name,String target,boolean soap) {
        var req=JSON.createObjectNode().put("name",name).put("site","演练甲/TEST/仅本机练习").put("base","")
                .put("risk","QUERY").put("method",soap?"POST":"GET").put("target",target)
                .put("type",soap?"SOAP12":"JSON").put("body","").put("action",soap?"urn:datacube:GetOrder":"")
                .put("auth","NONE").put("authName","").put("timeSlot","").put("nonceSlot","")
                .put("successPointer",soap?"":"/code").put("successJson",soap?"":"0").put("mode","ALL");
        req.putObject("signing").put("algorithm","NONE").put("unit","SECONDS").put("separator","LF").put("output","HEX")
                .put("keyFormat","UTF8").put("timeHeader","").put("nonceHeader","").put("signatureHeader","").putArray("parts");
        for (var list:List.of("headers","checks","captures")) req.putArray(list);
        return req;
    }

    ProcessBuilder desktop() throws java.net.URISyntaxException {
        var pilot = Path.of(LocalPilot.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var child = new ProcessBuilder(BIN.resolve("javaw.exe").toString(),"-Xmx256m",
                "-Ddatacube.intranet=true","-Duser.home="+home,"-Djava.io.tmpdir="+folder.resolve("tmp"),
                "-Djavafx.preloader=datacube.pilot.PilotWindow","-cp",pilot.toString(),
                "--enable-native-access=com.datacube,javafx.graphics","-m","com.datacube/com.datacube.DataCubeFx")
                .directory(home.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        cleanEnvironment(child);
        var env=child.environment();
        env.put("HOME",home.toString());
        env.put("USERPROFILE",home.toString());
        env.put("LOCALAPPDATA",folder.resolve("local").toString());
        env.put("APPDATA",folder.resolve("roaming").toString());
        env.put("TEMP",folder.resolve("tmp").toString());
        env.put("TMP",folder.resolve("tmp").toString());
        return child;
    }

    private static boolean has(HttpExchange e,String name,String value) {
        return List.of(value).equals(e.getRequestHeaders().get(name));
    }

    private static boolean clock(HttpExchange e,String name,boolean millis) {
        String value = e.getRequestHeaders().getFirst(name);
        if (value == null || !value.matches("[0-9]{10,13}") || !has(e,name,value)) return false;
        long now = System.currentTimeMillis();
        long sent = Long.parseLong(value)*(millis ? 1 : 1000);
        return Math.abs(sent-now) <= 60_000;
    }

    private static boolean signed(HttpExchange e,byte[] body,boolean write) throws Exception {
        var headers=e.getRequestHeaders();
        String stamp = headers.getFirst("X-Timestamp"), nonce = headers.getFirst("X-Nonce");
        if (!clock(e,"X-Timestamp",write) || nonce == null || !nonce.matches("[a-zA-Z0-9_-]{1,128}")
                || !has(e,"X-Nonce",nonce)) return false;
        String target = e.getRequestURI().toASCIIString();
        String input = write ? String.join("|","POST",target,"example","DEMO-7",stamp,nonce,sha(body))
                : String.join("\n","POST",target,"example",stamp,nonce,sha(body));
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("example".getBytes(UTF_8),"HmacSHA256"));
        byte[] bytes = mac.doFinal(input.getBytes(UTF_8));
        return has(e,"X-Signature",write ? Base64.getEncoder().encodeToString(bytes) : HexFormat.of().formatHex(bytes));
    }


    private static boolean outboundBody(byte[] bytes) {
        // Only synthetic values. The signature is checked on the original bytes, even for formatted JSON.
        var data = JSON.readTree(bytes);
        return data != null && data.isObject() && data.size()==3
                && (data.path("orderNo").isString() && data.path("warehouse").isString())
                && (("OUT-0268".equals(data.path("orderNo").asString())
                    && "中心库".equals(data.path("warehouse").asString()))
                    || ("example".equals(data.path("orderNo").asString())
                    && "example".equals(data.path("warehouse").asString())))
                && data.path("includeLines").isBoolean() && !data.path("includeLines").asBoolean();
    }

    private void handle(HttpExchange e) {
        try (e) {
            if (!e.getRemoteAddress().getAddress().isLoopbackAddress()
                    || !has(e,"Host","127.0.0.1:"+server.getAddress().getPort())
                    || e.getRequestURI().isAbsolute() || e.getRequestURI().getRawAuthority()!=null) return;
            String target = e.getRequestURI().toASCIIString();
            for (Lab lab : labs) {
                if (!target.startsWith(lab.prefix+"/")) continue;
                String route = target.substring(lab.prefix.length());
                if (route.equals("/oauth/token") || route.equals("/api/v1/order") || route.equals("/api/v1/order-as-text")) {
                    oauth(lab,e,route);
                    return;
                }
                if (route.equals("/graphql")) { graph(lab,e); return; }
                if (route.equals("/api/v1/events")) { events(lab,e); return; }
                if (route.equals(PREVIEW)) {
                    preview(lab,e);
                    return;
                }
                if (route.equals("/api/v1/Orders.asmx?wsdl") || route.equals("/api/v1/service11") || route.equals("/api/v1/service12")) {
                    webService(lab,e,route);
                    return;
                }
                if (route.startsWith(FLOW)) {
                    flow(lab,e,route);
                    return;
                }
                if (route.startsWith(SESSION)) {
                    session(lab,e,route);
                    return;
                }
                if (route.equals(DOWNLOAD)) {
                    download(lab,e);
                    return;
                }
                if (!List.of(STOCK,STATUS,AUTH,OUTBOUND,WRITE).contains(route)) break;
                boolean get = route.equals(STOCK) || route.equals(STATUS);
                if (!(get ? "GET" : "POST").equals(e.getRequestMethod())) break;
                byte[] bytes = e.getRequestBody().readNBytes(MAX_BODY+1);
                if (bytes.length > MAX_BODY || get && bytes.length!=0) break;
                try {
                    dispatch(lab,e,route,bytes);
                } catch (tools.jackson.core.JacksonException badJson) {
                    reply(lab,e,400,"invalid","{\"code\":400}");
                }
                return;
            }
            send(e,400,"{\"code\":400}");
        } catch (Exception ignored) {
            // A broken connection must never cause a retry or log request data.
        }
    }

    /** Only fixed documents and fixed replies. This is not a GraphQL execution engine. */
    private void graph(Lab lab,HttpExchange e) throws IOException {
        byte[] bytes=e.getRequestBody().readNBytes(MAX_BODY+1);
        if (!"POST".equals(e.getRequestMethod()) || bytes.length>MAX_BODY || !has(e,"Content-Type","application/json")
                || !has(e,"Accept","application/graphql-response+json, application/json;q=0.9")
                || e.getRequestHeaders().containsKey("Authorization") || e.getRequestHeaders().containsKey("Cookie")) {
            reply(lab,e,400,"graph-rejected","{\"code\":400}");
            return;
        }
        String event="graph-invalid",result="{\"errors\":[{\"message\":\"Expected the sample query\"}]}";
        try {
            var data=JSON.readTree(bytes);
            String doc=data.path("query").asString("").replaceAll("\\s","");
            String name=data.path("operationName").asString("");
            if (name.equals("DataCubeFields") && doc.startsWith("queryDataCubeFields{__schema{")) {
                event="graph-fields";
                result="""
                        {"data":{"__schema":{"queryType":{"name":"Query"},"mutationType":null,"types":[
                        {"name":"Query","fields":[{"name":"order","args":[{"name":"id","defaultValue":null,
                        "type":{"kind":"NON_NULL","name":null,"ofType":{"kind":"SCALAR","name":"ID"}}}],
                        "type":{"kind":"OBJECT","name":"Order"}}]},
                        {"name":"Order","fields":[{"name":"id","args":[],"type":{"kind":"SCALAR","name":"ID"}},
                        {"name":"qty","args":[],"type":{"kind":"SCALAR","name":"Int"}}]}]}}}
                        """;
            } else if (List.of("GetOrder","order").contains(name)
                    && doc.equals("query"+name+"($id:ID!){order(id:$id){idqty}}")) {
                if ("FLOW-42".equals(data.path("variables").path("id").asString(""))) {
                    event="graph-order";
                    result="{\"data\":{\"order\":{\"id\":\"FLOW-42\",\"qty\":7}}}";
                } else {
                    event="graph-partial";
                    result="{\"data\":{\"order\":null},\"errors\":[{\"message\":\"Order unavailable\",\"path\":[\"order\"]}]}";
                }
            }
        } catch (tools.jackson.core.JacksonException ignored) {}
        observe(lab,event);
        byte[] body=result.getBytes(UTF_8);
        e.getResponseHeaders().set("Content-Type","application/graphql-response+json; charset=utf-8");
        e.getResponseHeaders().set("Cache-Control","no-store");
        e.sendResponseHeaders(200,body.length);
        e.getResponseBody().write(body);
    }

    private void events(Lab lab,HttpExchange e) throws Exception {
        if (!"GET".equals(e.getRequestMethod()) || e.getRequestBody().read()!=-1
                || !has(e,"Accept","text/event-stream") || e.getRequestHeaders().containsKey("Authorization")
                || e.getRequestHeaders().containsKey("Cookie")) {
            reply(lab,e,400,"stream-rejected","{\"code\":400}");
            return;
        }
        observe(lab,"stream");
        e.getResponseHeaders().set("Content-Type","text/event-stream; charset=utf-8");
        e.getResponseHeaders().set("Cache-Control","no-store");
        e.sendResponseHeaders(200,0);
        var out=e.getResponseBody();
        out.write(": connected\nretry: 3000\n\n".getBytes(UTF_8));
        int n=40;
        for (String part:List.of("请求已接收，","正在核对订单，","库存充足，","发货单已生成。")) {
            String event="id: "+(++n)+"\nevent: progress\ndata: {\"delta\":\""+part+"\",\"orderId\":\"FLOW-42\"}\n\n";
            out.write(event.getBytes(UTF_8));
            out.flush();
            Thread.sleep(430);
        }
        out.write("event: done\ndata: [DONE]\n\n".getBytes(UTF_8));
    }

    /** Fixed receipt only. No body parsing, side effects or reflection of supplied fields. */
    private void preview(Lab lab,HttpExchange e) throws Exception {
        String method = e.getRequestMethod();
        e.getResponseHeaders().set("Allow",String.join(", ",METHODS));
        e.getResponseHeaders().set("Cache-Control","no-store");
        e.getResponseHeaders().set("Connection","close");
        byte[] bytes = e.getRequestBody().readNBytes(MAX_BODY+1);
        var types = e.getRequestHeaders().get("Content-Type");
        boolean multipart = types!=null && types.size()==1 &&
                types.getFirst().matches("multipart/form-data; boundary=----DataCube[0-9a-f]{32}");
        boolean valid = METHODS.contains(method) && !e.getRequestHeaders().containsKey("Authorization")
                && !e.getRequestHeaders().containsKey("X-Access-Token")
                && (bytes.length==0 || bytes.length<=MAX_BODY && List.of("POST","PUT","PATCH").contains(method)
                        && (multipart || TYPES.stream().anyMatch(type -> has(e,"Content-Type",type))));
        if (!valid) {
            observe(lab,"preview-rejected");
            e.sendResponseHeaders(400,-1);
            return;
        }
        observe(lab,"preview-"+method);
        if (method.equals("HEAD") || method.equals("OPTIONS")) {
            e.sendResponseHeaders(method.equals("HEAD") ? 200 : 204,-1);
            return;
        }
        send(e,200,"{\"code\":0,\"method\":\""+method+"\",\"bytes\":"+bytes.length
                +",\"sha256\":\""+sha(bytes)+"\"}");
    }

    private static final String ORDER_WSDL="""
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
                <port name="OrderSoap" binding="tns:Order11"><soap:address location="ROOT/api/v1/service11"/></port>
                <port name="OrderSoap12" binding="tns:Order12"><soap12:address location="ROOT/api/v1/service12"/></port>
              </service>
            </definitions>
            """;

    private void webService(Lab lab,HttpExchange exchange,String route) throws IOException {
        var body=exchange.getRequestBody().readNBytes(MAX_BODY+1);
        boolean get=exchange.getRequestMethod().equals("GET");
        if (get && route.equals("/api/v1/Orders.asmx?wsdl") && body.length==0) {
            String root="https://127.0.0.1:"+server.getAddress().getPort()+lab.prefix;
            xml(lab,exchange,"text/xml","wsdl",ORDER_WSDL.replace("ROOT/",root+"/"));
            return;
        }
        boolean twelve=route.equals("/api/v1/service12");
        if (!exchange.getRequestMethod().equals("POST") || body.length>MAX_BODY
                || !twelve && !route.equals("/api/v1/service11")) {
            reply(lab,exchange,400,"invalid","{\"code\":400}");
            return;
        }
        String media=twelve?"application/soap+xml":"text/xml";
        String ns=twelve?"http://www.w3.org/2003/05/soap-envelope":"http://schemas.xmlsoap.org/soap/envelope/";
        String action="\"urn:datacube:GetOrder\"";
        boolean accepted=has(exchange,"Content-Type",media+"; charset=UTF-8"+(twelve?"; action="+action:""))
                && (twelve?!exchange.getRequestHeaders().containsKey("SOAPAction"):has(exchange,"SOAPAction",action))
                && matchesOrder(body,ns);
        String payload=accepted?"<GetOrderResponse xmlns=\"urn:datacube\"><id>FLOW-42</id><code>OK</code></GetOrderResponse>"
                : twelve?"<s:Fault><s:Code><s:Value>s:Sender</s:Value></s:Code><s:Reason><s:Text xml:lang=\"zh\">请核对订单参数</s:Text></s:Reason></s:Fault>"
                : "<s:Fault><faultcode>s:Client</faultcode><faultstring>请核对订单参数</faultstring></s:Fault>";
        xml(lab,exchange,media,accepted?(twelve?"soap12":"soap11"):"soap-fault",
                "<s:Envelope xmlns:s=\""+ns+"\"><s:Body>"+payload+"</s:Body></s:Envelope>");
    }

    /** A separate streaming reader checks the small public sample. Neither faults nor events echo input. */
    private static boolean matchesOrder(byte[] body,String envelope) {
        if (body.length>8192) return false;
        try {
            var f=javax.xml.stream.XMLInputFactory.newDefaultFactory();
            f.setProperty(javax.xml.stream.XMLInputFactory.SUPPORT_DTD,false);
            f.setProperty(javax.xml.stream.XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES,false);
            f.setProperty(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD,"");
            var reader=f.createXMLStreamReader(new java.io.ByteArrayInputStream(body),"UTF-8");
            try {
                for (var local:List.of("Envelope","Body","GetOrder","id","qty")) {
                    String ns=(local.equals("Envelope") || local.equals("Body"))?envelope:"urn:datacube";
                    reader.nextTag();
                    reader.require(javax.xml.stream.XMLStreamConstants.START_ELEMENT,ns,local);
                    if (local.equals("id") && !reader.getElementText().equals("FLOW-42")) return false;
                    if (local.equals("qty") && !reader.getElementText().equals("7")) return false;
                }
                for (var local:List.of("GetOrder","Body","Envelope")) {
                    reader.nextTag();
                    reader.require(javax.xml.stream.XMLStreamConstants.END_ELEMENT,
                            local.equals("GetOrder")?"urn:datacube":envelope,local);
                }
                return reader.next()==javax.xml.stream.XMLStreamConstants.END_DOCUMENT;
            } finally { reader.close(); }
        } catch (javax.xml.stream.XMLStreamException | IllegalArgumentException invalid) { return false; }
    }

    private void xml(Lab lab,HttpExchange exchange,String media,String event,String xml) throws IOException {
        observe(lab,event);
        byte[] data=xml.getBytes(UTF_8);
        exchange.getResponseHeaders().set("Content-Type",media+"; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control","no-store");
        exchange.getResponseHeaders().set("Connection","close");
        exchange.sendResponseHeaders(200,data.length);
        exchange.getResponseBody().write(data);
    }

    /** Fixed public values, never echo the incoming body. */
    private void flow(Lab lab,HttpExchange e,String route) throws IOException {
        var bytes = e.getRequestBody().readNBytes(MAX_BODY+1);
        if (route.equals(FLOW+"done?id=FLOW-42") && e.getRequestMethod().equals("GET") && bytes.length==0) {
            reply(lab,e,200,"flow-done","{\"code\":0,\"orderId\":\"FLOW-42\"}");
            return;
        }
        if (route.equals(FLOW+"start") && e.getRequestMethod().equals("GET") && bytes.length==0) {
            e.getResponseHeaders().set("X-Trace-Id","demo-flow-42");
            reply(lab,e,200,"flow-start","{\"code\":0,\"data\":{\"orderId\":\"FLOW-42\",\"qty\":7,\"active\":true}}");
            return;
        }
        if (route.equals(FLOW+"orders/FLOW-42?orderId=FLOW-42") && e.getRequestMethod().equals("POST")
                && bytes.length>0 && bytes.length<=MAX_BODY && has(e,"Content-Type","application/json")
                && has(e,"X-Trace-Id","demo-flow-42")) {
            try {
                var expected = JSON.readTree("{\"orderId\":\"FLOW-42\",\"qty\":7,\"active\":true}");
                if (expected.equals(JSON.readTree(bytes))) {
                    e.getResponseHeaders().set("X-Trace-Id","demo-flow-42");
                    reply(lab,e,200,"flow-match","{\"code\":0,\"matched\":true,\"orderId\":\"FLOW-42\"}");
                    return;
                }
            } catch (tools.jackson.core.JacksonException invalid) {
                // Use the same fixed mismatch response. Do not log bad input.
            }
        }
        reply(lab,e,400,"flow-mismatch","{\"code\":400,\"matched\":false}");
    }

    /** Synthetic credentials only. Validate at the peer without reflecting any inputs into a log or body. */
    private void session(Lab lab,HttpExchange e,String route) throws IOException {
        if (!"GET".equals(e.getRequestMethod()) || e.getRequestBody().read()!=-1) {
            reply(lab,e,400,"session-invalid","{\"code\":400}");
            return;
        }
        String pair = "demo_session="+lab.token+"-session";
        String attributes = "; Path="+lab.prefix+SESSION+"; Secure; HttpOnly; SameSite=Strict";
        var fields = e.getRequestHeaders();
        boolean basic = fields.containsKey("Authorization");
        boolean key = fields.containsKey("X-API-Key");
        boolean cookie = fields.containsKey("Cookie");
        String id = route.substring(SESSION.length());
        if (id.equals("basic") && !key && !cookie
                && has(e,"Authorization","Basic "+Base64.getEncoder().encodeToString("trial:sample:42".getBytes(UTF_8)))) {
            e.getResponseHeaders().add("Set-Cookie",pair+attributes+"; Max-Age=900");
            reply(lab,e,200,"session-basic","{\"code\":0,\"step\":\"basic\"}");
        } else if (!basic && has(e,"Cookie",pair) && id.equals("header") && has(e,"X-API-Key","sample+key/42")) {
            reply(lab,e,200,"session-header","{\"code\":0,\"step\":\"header\"}");
        } else if (!basic && !key && has(e,"Cookie",pair) && id.equals("query?api_key=sample%2Bkey%2F42")) {
            reply(lab,e,200,"session-query","{\"code\":0,\"step\":\"query\"}");
        } else if (!basic && !key && has(e,"Cookie",pair) && id.equals("logout")) {
            e.getResponseHeaders().add("Set-Cookie","demo_session="+attributes+"; Max-Age=0");
            reply(lab,e,200,"session-cleared","{\"code\":0,\"step\":\"logout\"}");
        } else {
            reply(lab,e,401,"session-denied","{\"code\":401}");
        }
    }

    /** A fixed three-page synthetic file. Neither request data nor local files are reflected. */
    private void download(Lab lab,HttpExchange e) throws IOException {
        if (!"GET".equals(e.getRequestMethod()) || e.getRequestHeaders().containsKey("Authorization")
                || e.getRequestHeaders().containsKey("X-Access-Token") || e.getRequestBody().read()!=-1) {
            reply(lab,e,400,"download-rejected","{\"code\":400}");
            return;
        }
        byte[] data = new byte[768];
        for (int i=0;i<data.length;i++) data[i]=(byte)i;
        var label = "DATACUBE-DEMO-V1".getBytes(UTF_8);
        System.arraycopy(label,0,data,0,label.length);
        observe(lab,"download-GET");
        var headers = e.getResponseHeaders();
        headers.set("Cache-Control","no-store");
        headers.set("Connection","close");
        headers.set("Content-Type","application/octet-stream");
        headers.set("Content-Disposition","attachment; filename=report.bin; filename*=UTF-8''%E5%93%8D%E5%BA%94%E6%A0%B7%E6%9C%AC.bin");
        e.sendResponseHeaders(200,data.length);
        e.getResponseBody().write(data);
    }

    /** Public client credentials fixture only. No supplied credentials or request content are reflected. */
    private void oauth(Lab lab,HttpExchange e,String route) throws IOException {
        String bearer=lab.token+"-oauth";
        byte[] body=e.getRequestBody().readNBytes(MAX_BODY+1);
        if (route.equals("/oauth/token")) {
            String expected="grant_type=client_credentials&scope=orders.read";
            boolean basic=has(e,"Authorization","Basic dHJpYWw6c2FtcGxl") && Arrays.equals(body,expected.getBytes(UTF_8));
            boolean form=!e.getRequestHeaders().containsKey("Authorization") &&
                    Arrays.equals(body,(expected+"&client_id=trial&client_secret=sample").getBytes(UTF_8));
            if ((basic || form) && e.getRequestMethod().equals("POST")
                    && has(e,"Content-Type","application/x-www-form-urlencoded") && !e.getRequestHeaders().containsKey("Cookie")) {
                reply(lab,e,200,basic?"oauth-basic":"oauth-form","{\"token_type\":\"Bearer\",\"access_token\":\""
                        +bearer+"\",\"scope\":\"orders.read\",\"expires_in\":600}");
            } else reply(lab,e,401,"oauth-rejected","{\"error\":\"invalid_client\"}");
            return;
        }
        if (!e.getRequestMethod().equals("GET") || body.length!=0 || !has(e,"Authorization","Bearer "+bearer)) {
            reply(lab,e,401,"order-denied","{\"code\":401}");
            return;
        }
        boolean typed=route.equals("/api/v1/order");
        reply(lab,e,200,typed?"order-number":"order-string","{\"code\":0,\"data\":{\"orderId\":\"FLOW-42\",\"qty\":"
                +(typed?"7":"\"7\"")+",\"active\":true}}");
    }

    private void dispatch(Lab lab,HttpExchange e,String route,byte[] bytes) throws Exception {
        if (route.equals(AUTH)) {
            boolean form = has(e,"Content-Type","application/x-www-form-urlencoded")
                    && Arrays.equals(LOGIN_FORM.getBytes(UTF_8),bytes);
            boolean json = has(e,"Content-Type","application/json") && Arrays.equals(LOGIN.getBytes(UTF_8),bytes);
            if ((json || form)
                    && !e.getRequestHeaders().containsKey("Authorization")
                    && !e.getRequestHeaders().containsKey("X-Access-Token")) {
                reply(lab,e,200,form ? "login-form" : "login","{\"code\":0,\"data\":{\"token\":\""+lab.token+"\",\"ttl\":600}}");
            } else reply(lab,e,401,"login-denied","{\"code\":401}");
            return;
        }
        boolean query = route.equals(STOCK) || route.equals(STATUS);
        if (!(query ? has(e,"X-Access-Token",lab.token) : has(e,"Authorization","Bearer "+lab.token))) {
            reply(lab,e,401,"denied","{\"code\":401}");
            return;
        }
        switch (route) {
            case STOCK -> {
                boolean ok = has(e,"X-Tenant-Id","example") && clock(e,"X-Time",true);
                reply(lab,e,200,ok ? "stock" : "stock-rejected",
                        ok ? "{\"success\":true,\"available\":17}" : "{\"success\":false}");
            }
            case STATUS -> {
                boolean processed = lab.handled.get();
                reply(lab,e,200,processed ? "status-recorded" : "status-absent",
                        processed ? "{\"code\":0,\"state\":\"RECORDED\",\"trace\":\"DEMO-7\"}"
                                : "{\"code\":404,\"state\":\"NOT_FOUND\"}");
            }
            case OUTBOUND -> {
                boolean ok = has(e,"X-Tenant-Id","example") && signed(e,bytes,false) && outboundBody(bytes);
                reply(lab,e,200,ok ? "outbound" : "outbound-rejected",
                        ok ? "{\"code\":\"OK\",\"trace\":\"DEMO-8\",\"count\":1}" : "{\"code\":\"REJECTED\"}");
            }
            case WRITE -> {
                if (!has(e,"X-Request-Id","DEMO-7") || !has(e,"X-Client-Id","example")
                        || !signed(e,bytes,true) || !Arrays.equals(bytes,RECEIPT.getBytes(UTF_8))) {
                    reply(lab,e,200,"receipt-rejected","{\"code\":400}");
                } else if (!lab.handled.compareAndSet(false,true)) {
                    reply(lab,e,409,"duplicate","{\"code\":409}");
                } else {
                    // The synthetic receipt is recorded. Close before headers to exercise an unknown result.
                    observe(lab,"recorded-no-response");
                }
            }
            default -> throw new IllegalArgumentException();
        }
    }

    private synchronized void observe(Lab lab,String event) {
        boolean lost = event.equals("recorded-no-response");
        String trace = lost || event.startsWith("status-") || event.equals("duplicate") ? " trace=DEMO-7" : "";
        String line = Instant.now()+(lost ? " WARN" : " INFO")+" site="+lab.label+trace+" event="+event+" n="+(++counter);
        System.out.println(line);
        try {
            if (counter <= 500) Files.writeString(lab==labs.getFirst() ? log : stageLog,
                    line+"\n",UTF_8,StandardOpenOption.APPEND);
        } catch (IOException failure) {
            if (counter==1) System.err.println("演练日志不可写。");
        }
    }

    private void reply(Lab lab,HttpExchange e,int code,String event,String body) throws IOException {
        observe(lab,event);
        send(e,code,body);
    }

    private static void send(HttpExchange e,int code,String body) throws IOException {
        byte[] data = body.getBytes(UTF_8);
        e.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");
        e.getResponseHeaders().set("Cache-Control","no-store");
        e.getResponseHeaders().set("Connection","close");
        e.sendResponseHeaders(code,data.length);
        e.getResponseBody().write(data);
    }

    @Override public void close() { messages.close(); server.stop(0); }

    public static void main(String[] args) {
        if (args.length!=0) throw new IllegalArgumentException("演练入口不接收参数");
        try (var demo = new LocalPilot()) {
            System.out.println("本机演练已就绪。请勿使用真实服务、账号、Token、密钥或业务数据。");
            System.out.println("请在新窗口中选择「演练甲」，按 pilot/README.md 练习。关闭新窗口即可停止演练。");
            System.out.println("演练甲日志  "+demo.log);
            System.out.println("演练乙日志  "+demo.stageLog);
            System.out.println("上传示例文件  "+demo.folder.resolve("upload-demo.bin"));
            System.out.println("演练地址  https://127.0.0.1:"+demo.server.getAddress().getPort()+"/lab");
            System.out.println("消息练习  wss://127.0.0.1:"+demo.messages.port()+"/lab/orders");
            System.out.println("OAuth 令牌地址  https://127.0.0.1:"+demo.server.getAddress().getPort()+"/lab/oauth/token");
            var app = demo.desktop().start();
            System.out.println("演练窗口进程  "+app.pid());
            if (app.waitFor()!=0) throw new IOException("桌面端未正常退出");
            System.out.println("演练已结束。再次启动将使用全新配置。");
        } catch (Exception ex) {
            System.err.println("演练未正常完成。请确认完整解压预览包，并允许使用临时目录和本机回环地址。");
            System.exit(1);
        }
    }
}
