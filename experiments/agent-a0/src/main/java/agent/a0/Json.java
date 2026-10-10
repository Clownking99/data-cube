package agent.a0;

import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

final class Json {
    static final JsonMapper MAPPER = JsonMapper.builder().build();
    static String text(Object value) { return MAPPER.writeValueAsString(value); }
    @SuppressWarnings("unchecked") static Map<String,Object> object(String raw) {
        Object value=MAPPER.readValue(raw,Object.class);
        if(!(value instanceof Map<?,?>)) throw new IllegalArgumentException("OBJECT_REQUIRED");
        return (Map<String,Object>)value;
    }
    static void write(Path path,Object value) throws Exception {
        Files.createDirectories(path.getParent());Files.writeString(path,text(value));
    }
    @SuppressWarnings("unchecked") static Map<String,Object> map(Object value) {return (Map<String,Object>)value;}
    @SuppressWarnings("unchecked") static List<Map<String,Object>> rows(Object value) {return (List<Map<String,Object>>)value;}
}
