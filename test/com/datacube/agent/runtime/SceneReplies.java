package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.util.List;

/** Test-only provider wire fixtures shared with actual FX Scene tests. Never included in product. */
public final class SceneReplies {
    private SceneReplies() {}
    public static String answer(Protocol protocol,boolean stream,boolean tool,String scope,String revision,String text,boolean usage){
        var calls=tool?List.of(new RuntimeFixtures.Call("scene-call","search_catalog","{\"scope\":"+RuntimeFixtures.quoted(scope)+",\"revision\":"+RuntimeFixtures.quoted(revision)+",\"query\":\"synthetic\"}")):List.<RuntimeFixtures.Call>of();
        String answer=stream?RuntimeFixtures.stream(protocol,calls,text,usage):RuntimeFixtures.full(protocol,calls,text,usage);
        if(stream&&tool&&protocol==Protocol.CHAT_COMPLETIONS)answer=RuntimeFixtures.chat("{\"role\":\"assistant\",\"content\":"+RuntimeFixtures.quoted(text)+"}",null)+answer;
        return answer;
    }
}
