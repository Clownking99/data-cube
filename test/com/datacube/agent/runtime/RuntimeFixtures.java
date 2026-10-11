package com.datacube.agent.runtime;

import com.datacube.agent.config.AgentSettings.Protocol;
import java.nio.charset.StandardCharsets;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Independent provider fixtures; never calls the production request encoder. */
final class RuntimeFixtures {
    static final JsonMapper JSON=JsonMapper.builder().build();
    record Call(String id,String name,String args) {}
    static byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static String quoted(String s){return JSON.writeValueAsString(s);}
    static String args(String field,String value){return "{\"scope\":\"scope1\",\"revision\":\"metadata1\",\""+field+"\":"+quoted(value)+"}";}
    static Call search(String id){return new Call(id,"search_catalog",args("query","synthetic"));}
    static String frame(String json){return "data: "+json+"\n\n";}
    static String item(Call c,int index){return "{\"id\":\"i"+index+"\",\"type\":\"function_call\",\"status\":\"completed\",\"call_id\":"+quoted(c.id())+",\"name\":"+quoted(c.name())+",\"arguments\":"+quoted(c.args())+"}";}
    static String full(Protocol p,List<Call> calls,String text,boolean usage){
        String u=usage?(p==Protocol.RESPONSES?",\"usage\":{\"input_tokens\":10,\"output_tokens\":3,\"total_tokens\":13}":",\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":3,\"total_tokens\":13}"):"";
        if(p==Protocol.RESPONSES){var items=new ArrayList<String>();for(int i=0;i<calls.size();i++)items.add(item(calls.get(i),i));
            if(calls.isEmpty())items.add("{\"id\":\"m\",\"type\":\"message\",\"role\":\"assistant\",\"status\":\"completed\",\"content\":[{\"type\":\"output_text\",\"text\":"+quoted(text)+",\"annotations\":[]}]}");
            return "{\"id\":\"response\",\"object\":\"response\",\"status\":\"completed\",\"output\":["+String.join(",",items)+"]"+u+"}";}
        String tools="";if(!calls.isEmpty()){var list=new ArrayList<String>();for(var c:calls)list.add("{\"id\":"+quoted(c.id())+",\"type\":\"function\",\"function\":{\"name\":"+quoted(c.name())+",\"arguments\":"+quoted(c.args())+"}}");tools=",\"tool_calls\":["+String.join(",",list)+"]";}
        return "{\"id\":\"chat\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":"+quoted(text)+tools+"},\"finish_reason\":\""+(calls.isEmpty()?"stop":"tool_calls")+"\"}]"+u+"}";
    }
    static String stream(Protocol p,List<Call> calls,String text,boolean usage){
        if(p==Protocol.CHAT_COMPLETIONS){var out=new StringBuilder();
            if(calls.isEmpty())out.append(chat("{\"role\":\"assistant\",\"content\":"+quoted(text)+"}","stop"));
            else{for(int i=0;i<calls.size();i++){var c=calls.get(i);out.append(chat("{\"tool_calls\":[{\"index\":"+i+",\"id\":"+quoted(c.id())+",\"type\":\"function\",\"function\":{\"name\":"+quoted(c.name())+",\"arguments\":"+quoted(c.args())+"}}]}",null));}out.append(chat("{}","tool_calls"));}
            if(usage)out.append(frame("{\"id\":\"chat\",\"object\":\"chat.completion.chunk\",\"model\":\"synthetic\",\"created\":123,\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":3,\"total_tokens\":13}}"));
            return out+frame("[DONE]");}
        var frames=new ArrayList<String>();frames.add("\"type\":\"response.created\",\"response\":{\"id\":\"response\",\"object\":\"response\",\"status\":\"in_progress\",\"output\":[]}");
        for(int i=0;i<calls.size();i++){var c=calls.get(i);String indexes="\"output_index\":"+i+",\"item_id\":\"i"+i+"\"";
            frames.add("\"type\":\"response.output_item.added\",\"output_index\":"+i+",\"item\":"+item(c,i).replace("completed","in_progress").replace(quoted(c.args()),"\"\""));
            frames.add("\"type\":\"response.function_call_arguments.delta\","+indexes+",\"delta\":"+quoted(c.args()));
            frames.add("\"type\":\"response.function_call_arguments.done\","+indexes+",\"arguments\":"+quoted(c.args()));
            frames.add("\"type\":\"response.output_item.done\",\"output_index\":"+i+",\"item\":"+item(c,i));}
        if(calls.isEmpty()){
            String indexes="\"output_index\":0,\"content_index\":0,\"item_id\":\"m\"";String part="{\"type\":\"output_text\",\"text\":"+quoted(text)+",\"annotations\":[]}";
            frames.add("\"type\":\"response.output_item.added\",\"output_index\":0,\"item\":{\"id\":\"m\",\"type\":\"message\",\"role\":\"assistant\",\"status\":\"in_progress\",\"content\":[]}");
            frames.add("\"type\":\"response.content_part.added\","+indexes+",\"part\":{\"type\":\"output_text\",\"text\":\"\",\"annotations\":[]}");
            frames.add("\"type\":\"response.output_text.delta\","+indexes+",\"delta\":"+quoted(text));frames.add("\"type\":\"response.output_text.done\","+indexes+",\"text\":"+quoted(text));
            frames.add("\"type\":\"response.content_part.done\","+indexes+",\"part\":"+part);
            frames.add("\"type\":\"response.output_item.done\",\"output_index\":0,\"item\":{\"id\":\"m\",\"type\":\"message\",\"role\":\"assistant\",\"status\":\"completed\",\"content\":["+part+"]}");
        }
        frames.add("\"type\":\"response.completed\",\"response\":"+full(p,calls,text,usage));var out=new StringBuilder();for(int i=0;i<frames.size();i++)out.append(frame("{\"sequence_number\":"+i+","+frames.get(i)+"}"));return out.toString();
    }
    static String chat(String delta,String finish){return frame("{\"id\":\"chat\",\"object\":\"chat.completion.chunk\",\"created\":123,\"model\":\"synthetic\",\"choices\":[{\"index\":0,\"delta\":"+delta+",\"finish_reason\":"+(finish==null?"null":quoted(finish))+"}]}");}
}
