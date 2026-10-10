package agent.a0;

import java.nio.file.*;
import java.util.*;

public final class Experiment {
    static Map<String,Object> args(){return Map.of("runId","run-demo","configRevision","cfg-v1","metadataRevision","demo-1","schema","DEMO");}
    public static void main(String[] args)throws Exception{
        if(args.length>0&&args[0].equals("server")){McpFixture.server(Path.of(args[1]),Path.of(args[2]),Integer.parseInt(args[3]),Integer.parseInt(args[4]),args[5]);return;}
        if(args.length!=3||!args[0].equals("probe"))throw new IllegalArgumentException("Explicit probe <synthetic-fixture> <output-directory> required");
        Path fixture=Path.of(args[1]).toAbsolutePath(),out=Path.of(args[2]).toAbsolutePath();
        try(var mcp=new McpFixture(fixture,out.resolve("mcp"),8,4096,"normal");var model=new ModelLoop(out.resolve("http"),"responses","normal")){
            if(mcp.client.listTools().tools().size()!=5)throw new AssertionError("discovery");
            var result=new ModelLoop.Host(mcp,model.uri(),"responses",true,true).run();
            if(!"COMPLETED".equals(result.get("status"))||!Boolean.TRUE.equals(result.get("complete")))throw new AssertionError("loop");Json.write(out.resolve("probe-result.json"),result);
        }
    }
}
