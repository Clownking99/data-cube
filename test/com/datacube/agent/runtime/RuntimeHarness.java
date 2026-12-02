package com.datacube.agent.runtime;

import com.datacube.agent.config.*;
import com.datacube.agent.config.AgentSettings.*;
import com.datacube.agent.protocol.*;
import com.datacube.agent.protocol.ProtocolData.*;
import java.net.URI;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static com.datacube.agent.runtime.RuntimeData.*;
import static org.junit.jupiter.api.Assertions.*;

final class RuntimeHarness implements AutoCloseable {
    static final String KEY="SYNTHETIC-runtime-only-1984";
    static final Binding BINDING=new Binding("scope1","metadata1");
    static final Budget DEFAULT=new Budget(200,16384,16384,16384,65536,8,4,5000,32768);
    static final SecretProtector PROTECTOR=new SecretProtector(){
        public String scheme(){return "synthetic-runtime-only";}
        public byte[] protect(byte[] b){return b.clone();}
        public byte[] unprotect(byte[] b){return b.clone();}
    };
    final AgentConfigurationService configuration;
    final ScopeAuthority authority=new ScopeAuthority(BINDING);
    final AgentRuntime runtime;
    final AgentSettings settings;
    RuntimeHarness(Path path,URI base,Protocol protocol,AgentProfile profile,HostTools tools,int timeout,Duration settle){
        this(path,base,protocol,profile,tools,timeout,settle,DirectToolRouter.FACTORY);
    }
    RuntimeHarness(Path path,URI base,Protocol protocol,AgentProfile profile,HostTools tools,int timeout,Duration settle,ToolRouter.Factory routerFactory){
        this(path,base,protocol,profile,tools,timeout,settle,routerFactory,null);
    }
    RuntimeHarness(Path path,URI base,Protocol protocol,AgentProfile profile,HostTools tools,int timeout,Duration settle,ToolRouter.Factory routerFactory,java.net.ProxySelector proxy){
        configuration=new AgentConfigurationService(path.resolve(UUID.randomUUID()+".properties"),PROTECTOR);
        settings=new AgentSettings(new ModelConnection("synthetic","Synthetic",protocol,base,"synthetic",Authentication.BEARER,timeout),profile,KeyMode.SESSION);
        try(var key=SecretChange.replace(KEY.toCharArray())){configuration.save(configuration.view().revision(),settings,key);}
        runtime=new AgentRuntime(configuration,tools,settle,routerFactory,proxy);
    }
    RuntimeHarness(Path path,URI base,Protocol protocol,HostTools tools){this(path,base,protocol,profile(DEFAULT),tools,1500,Duration.ofSeconds(1));}
    RuntimeHarness(Path path,URI base,Protocol protocol,HostTools tools,java.net.ProxySelector proxy){this(path,base,protocol,profile(DEFAULT),tools,1500,Duration.ofSeconds(1),DirectToolRouter.FACTORY,proxy);}
    static AgentProfile profile(Budget b){return new AgentProfile("synthetic",Set.of(SyntheticTool.values()),true,true,b);}
    static StrictJson.Value json(String value){return StrictJson.parse(RuntimeFixtures.bytes(value),1048576);}
    static Source source(Sensitivity sensitivity,Completeness complete){return new Source(BINDING.scope(),BINDING.revision(),Instant.parse("2026-10-11T00:00:00Z"),sensitivity,complete);}
    static ToolOutput output(){return new ToolOutput(source(Sensitivity.METADATA,Completeness.COMPLETE),FactStatus.SUCCESS,json("{\"host\":true}"),List.of());}
    static HostTools search(HostTools.Tool tool){return new HostTools(Map.of(SyntheticTool.SEARCH_CATALOG,tool),Set.of());}
    Input input(boolean stream){return new Input(new UserInput("synthetic-user-雪"),List.of(),BINDING,authority,stream);}
    View run(boolean stream)throws Exception{return complete(runtime.start(input(stream)));}
    static View complete(AgentRuntime.RunHandle handle)throws Exception{
        return complete(handle, Duration.ofSeconds(5));
    }
    static View complete(AgentRuntime.RunHandle handle, Duration timeout) throws Exception {
        long end = System.nanoTime() + timeout.toNanos();
        View result = handle.await(timeout);
        while(result.settlement()!=Settlement.COMPLETE&&System.nanoTime()<end){Thread.sleep(5);result=handle.view();}
        assertEquals(Settlement.COMPLETE,result.settlement(),result + " failure=" + result.failure() + " router=" + result.router());
        assertTrue(result.taskEnded());assertTrue(result.clientTerminated());assertTrue(result.executorTerminated());return result;
    }
    static void failure(View view,RuntimeFailure.Code code){assertEquals(Optional.of(code),view.failure());assertEquals(State.FAILED,view.state());}
    static void gate(CountDownLatch latch)throws Exception{assertTrue(latch.await(3,TimeUnit.SECONDS),"synthetic gate");}
    static void uninterruptible(CountDownLatch release){boolean interrupted=false;while(true)try{release.await();break;}catch(InterruptedException ignored){interrupted=true;}if(interrupted)Thread.currentThread().interrupt();}
    @Override public void close()throws Exception{runtime.close();authority.close();configuration.close();long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);while(!runtime.closedAndSettled()&&System.nanoTime()<end)Thread.sleep(5);assertTrue(runtime.closedAndSettled(),"owner threads must terminate");}
}
