package datacube.pilot;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Test-only launcher. The test and JavaFX driver are never packaged. */
public final class PilotTest {
    public static void main(String[] args) throws Exception {
        var pilot = new LocalPilot();
        try (pilot) {
            if (pilot.messages.closed() || !pilot.server.getAddress().getAddress().isLoopbackAddress()
                    || Files.exists(pilot.folder.resolve("pilot.p12"))) throw new AssertionError("profile isolation");
            var child = pilot.desktop();
            var cmd = child.command();
            cmd.set(0,Path.of(System.getProperty("java.home"),"bin/java.exe").toString());
            cmd.addAll(cmd.indexOf("-m"),List.of("-Dprism.order=sw","--patch-module","com.datacube="+args[0]));
            cmd.set(cmd.size()-1,"com.datacube/com.datacube.fx.PilotContractTest");
            var app = child.redirectOutput(ProcessBuilder.Redirect.INHERIT).start();
            try {
                if (!app.waitFor(120,TimeUnit.SECONDS) || app.exitValue()!=0) throw new AssertionError("pilot UI failed");
            } finally {
                if (app.isAlive()) app.destroyForcibly().waitFor(5,TimeUnit.SECONDS);
            }
            var first = Files.readAllLines(pilot.log);
            var second = Files.readAllLines(pilot.stageLog);
            if (first.size()!=64 || second.size()!=2 || first.stream().anyMatch(l -> !l.contains("site=演练甲"))
                    || second.stream().anyMatch(l -> !l.contains("site=演练乙"))) throw new AssertionError("mixed sites");
            var lines = java.util.stream.Stream.concat(first.stream(),second.stream()).sorted(
                    java.util.Comparator.comparingInt(s -> Integer.parseInt(s.split(" n=")[1]))).toList();
            var events = lines.stream().map(l -> l.split(" event=")[1].split(" ")[0]).toList();
            if (!events.equals(List.of("denied","login-denied","login","stock","outbound-rejected","outbound",
                    "recorded-no-response","status-recorded","denied","status-absent","duplicate","login-form",
                    "preview-POST","preview-PUT","preview-PATCH","preview-GET","preview-DELETE","preview-HEAD","preview-OPTIONS",
                    "preview-POST","preview-PUT","preview-PATCH","download-GET",
                    "session-basic","session-header","session-query","session-denied","session-cleared","session-denied",
                    "flow-start","flow-match","flow-start","wsdl","soap11","soap-fault",
                    "flow-start","soap12","flow-done","flow-start","soap-fault",
                    "flow-start","soap12","flow-done","flow-start","soap-fault",
                    "flow-match","flow-done","flow-mismatch","flow-match","flow-done",
                    "oauth-rejected","oauth-basic","order-number","order-string","oauth-form","order-string",
                    "flow-match","graph-fields","graph-order","graph-partial","stream","ws-open","ws-watch","ws-binary","ws-ping","ws-close"))) {
                throw new AssertionError("missing request, automatic retry, or wrong event: "+events);
            }
            if (lines.stream().anyMatch(line -> line.contains("lab-demo") || line.contains("stage-demo")
                    || line.contains("sample") || line.contains("trial") || line.contains("OUT-0268")
                    || line.contains("orders.v1") || line.contains("已备货") || line.contains("发货单")
                    || line.contains("GetOrder") || line.contains("Envelope") || line.contains("confirmed")
                    || line.contains("FLOW-42") || line.contains("demo-flow-42") || line.contains("orderId")
                    || line.contains("demo_session") || line.contains("dHJpYWw6") || line.contains("api_key")
                    || line.contains("DEMO-UPLOAD") || line.contains("upload-demo.bin")
                    || line.contains("DATACUBE-DEMO") || line.contains("响应样本") || line.contains("report.bin")
                    || line.contains("第二行") || line.contains("中心库") || line.contains("East") || line.contains("sha256"))) {
                throw new AssertionError("request material logged");
            }
        }
        if (!pilot.messages.closed()) throw new AssertionError("WSS listener retained");
        System.out.println("PASS 61 HTTP requests and 5 WSS events across approved actions, two sites, one lost receipt, form login, seven methods, multipart, binary, hex, download, Basic, API keys and cookies, OAuth, JSON Schema, HAR, GraphQL, SSE, WebSocket, response checks and variables, WSDL, four sequential runs and two runs from an imported API with CSV or JSON input, no extra sends and closed listener");
    }
}
