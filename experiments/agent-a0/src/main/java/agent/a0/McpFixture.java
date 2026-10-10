package agent.a0;

import io.modelcontextprotocol.client.*;
import io.modelcontextprotocol.client.transport.*;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.*;
import io.modelcontextprotocol.server.transport.*;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** Both ends use official SDK 2.0.1. Reflection is experiment-only exit observation. */
final class McpFixture implements AutoCloseable {
    final Path output; final StdioClientTransport transport; final McpSyncClient client;Process process;
    String protocol;boolean closed;
    McpFixture(Path fixture,Path output,int rows,int bytes,String mode) throws Exception {
        this.output=output;Files.createDirectories(output);
        List<String> argv=new ArrayList<>(List.of("-Duser.home="+System.getProperty("user.home"),"-Djava.io.tmpdir="+System.getProperty("java.io.tmpdir")));
        String module=System.getProperty("a0.module");
        if(module!=null)argv.addAll(List.of("--add-opens=agent.a0.merged.module/io.modelcontextprotocol.client.transport=agent.a0","-m",module+"/agent.a0.Experiment"));
        else {
            if(Boolean.getBoolean("a0.productionProbe"))argv.addAll(List.of("--add-modules=com.datacube,jdk.httpserver","--add-opens=com.datacube.merged.module/io.modelcontextprotocol.client.transport=ALL-UNNAMED","-Da0.productionProbe=true"));
            argv.addAll(List.of("-cp",System.getProperty("java.class.path"),"agent.a0.Experiment"));
        }
        argv.addAll(List.of("server",fixture.toString(),output.toString(),Integer.toString(rows),Integer.toString(bytes),mode));
        var parameters=ServerParameters.builder(Path.of(System.getProperty("java.home"),"bin","java.exe").toString()).args(argv).build();
        transport=new StdioClientTransport(parameters,new JacksonMcpJsonMapper(Json.MAPPER),16384){
            @Override protected ProcessBuilder getProcessBuilder(){var b=new ProcessBuilder();b.environment().clear();for(String key:List.of("SystemRoot","WINDIR","PATH","TEMP","TMP","HOME","USERPROFILE")){String v=System.getenv(key);if(v!=null)b.environment().put(key,v);}b.directory(output.toFile());return b;}
        };
        transport.setStdErrorHandler(line->{try{Files.writeString(output.resolve("sdk-stderr.txt"),line+"\n",StandardOpenOption.CREATE,StandardOpenOption.APPEND);}catch(IOException error){throw new UncheckedIOException(error);}});
        Json.write(output.resolve("child-command.json"),Map.of("executable",parameters.getCommand(),"argv",argv,"fixtureSha256",java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(fixture)))));
        client=McpClient.sync(transport).requestTimeout(Duration.ofSeconds(2)).initializationTimeout(Duration.ofSeconds(10)).build();
        Exception initializationFailure=null;
        try{protocol=client.initialize().protocolVersion();}catch(Exception error){initializationFailure=error;}
        finally{var field=StdioClientTransport.class.getDeclaredField("process");field.setAccessible(true);process=(Process)field.get(transport);}
        if(initializationFailure!=null){try{close();}catch(Exception cleanup){initializationFailure.addSuppressed(cleanup);}throw initializationFailure;}
    }
    Map<String,Object> call(String name,Map<String,Object> arguments){
        var result=client.callTool(new McpSchema.CallToolRequest(name,arguments,null));
        if(result.structuredContent() instanceof Map<?,?>)return Json.map(result.structuredContent());
        if(Boolean.TRUE.equals(result.isError()))return Map.of("status","REJECTED","reason","SDK_VALIDATION_OR_TOOL_ERROR","detail",Json.text(result.content()));
        throw new IllegalStateException("NO_STRUCTURED_RESULT:"+Json.text(result));
    }
    @Override public void close() throws Exception {
        if(closed)return;closed=true;
        boolean forced=false,sdkCloseCompleted=false,naturalExit=false;long closeStart=System.nanoTime();
        try{
            if(process!=null){try{process.getOutputStream().close();}catch(IOException ignored){}naturalExit=process.waitFor(1,TimeUnit.SECONDS);}
            // SDK 2.0.1 sync close is bounded by its own DEFAULT_CLOSE_TIMEOUT_MS=10000.
            // Its transport calls Process.destroy even if the server has already exited.
            sdkCloseCompleted=client.closeGracefully();
        }finally{
            if(process!=null && !process.waitFor(3,TimeUnit.SECONDS)){forced=true;process.destroyForcibly();}
            boolean exited=process!=null && process.waitFor(3,TimeUnit.SECONDS);
            Map<String,Object> receipt=new LinkedHashMap<>();receipt.put("pid",process==null?null:process.pid());receipt.put("actualExited",exited);receipt.put("actualExit",exited?process.exitValue():null);receipt.put("harnessForced",forced);receipt.put("stdinClosed",true);receipt.put("naturalExitBeforeSdkClose",naturalExit);receipt.put("sdkCloseRequested",true);receipt.put("sdkCloseCompleted",sdkCloseCompleted);receipt.put("sdkCloseTimeoutMs",10000);receipt.put("cleanupElapsedMs",TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-closeStart));receipt.put("protocol",protocol);Json.write(output.resolve("process-exit.json"),receipt);
            if(!exited)throw new IllegalStateException("PHYSICAL_EXIT_NOT_OBSERVED");
            if(!sdkCloseCompleted)throw new IllegalStateException("SDK_CLOSE_INCOMPLETE");
        }
    }
    static void server(Path fixture,Path output,int rows,int bytes,String mode) throws Exception {
        if(mode.equals("exit"))System.exit(23);
        var gate=new ToolGate("run-demo",Json.object(Files.readString(fixture)),rows,bytes,8);
        var eof=new CountDownLatch(1);
        InputStream in=new FilterInputStream(System.in){final OutputStream log=Files.newOutputStream(output.resolve("stdio-in.bin"));int count;
            @Override public int read()throws IOException{int b=super.read();if(b>=0){if(++count>262144)throw new IOException("WIRE_CAP");log.write(b);log.flush();}else eof.countDown();return b;}
            @Override public int read(byte[] b,int o,int l)throws IOException{int n=in.read(b,o,l);if(n>0){count+=n;if(count>262144)throw new IOException("WIRE_CAP");log.write(b,o,n);log.flush();}else if(n<0)eof.countDown();return n;}};
        OutputStream out=new FilterOutputStream(System.out){final OutputStream log=Files.newOutputStream(output.resolve("stdio-out.bin"));int count;
            @Override public void write(byte[] b,int o,int l)throws IOException{count+=l;if(count>262144)throw new IOException("WIRE_CAP");out.write(b,o,l);log.write(b,o,l);log.flush();}
            @Override public void write(int b)throws IOException{if(++count>262144)throw new IOException("WIRE_CAP");out.write(b);log.write(b);log.flush();}};
        var provider=new StdioServerTransportProvider(new JacksonMcpJsonMapper(Json.MAPPER),in,out,16384);
        var server=McpServer.sync(provider).serverInfo("a0-synthetic","1").capabilities(McpSchema.ServerCapabilities.builder().tools(false).build()).build();
        for(String name:ToolGate.TOOLS){
            var schema=ToolGate.schema(name);
            server.addTool(new McpServerFeatures.SyncToolSpecification(McpSchema.Tool.builder(name,schema).description("Synthetic read fixture only").build(),(exchange,request)->{
                if(mode.equals("slow")){try{Files.writeString(output.resolve("body-entered"),"entered");Thread.sleep(30000);}catch(Exception e){Thread.currentThread().interrupt();}}
                var data=gate.invoke(name,request.arguments());return new McpSchema.CallToolResult(List.of(new McpSchema.TextContent(Json.text(data))),!"SUCCESS".equals(data.get("status")),data,null);
            }));
        }
        eof.await();server.close();System.exit(0);
    }
}
