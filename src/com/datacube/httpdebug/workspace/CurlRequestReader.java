package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import tools.jackson.databind.node.ArrayNode;

import java.util.*;

/** Turn one literal cURL request into the same editable, unbound data as a collection item. No shell is invoked. */
final class CurlRequestReader {
    private static final Set<String> VALUES=Set.of("-X","--request","--url","-H","--header","-d","--data","--data-raw",
            "--data-binary","--json","-u","--user","--oauth2-bearer","--max-time","-m","-b","--cookie");
    private final ApiImport.Builder out;
    private final ArrayNode headers=JsonMessage.JSON.createArrayNode();
    private final StringJoiner data=new StringJoiner("&");
    private String url,method,auth;
    private boolean content,accept,json;

    private CurlRequestReader(ApiImport.Builder out) { this.out=out; }

    static ApiImport parse(String source,ApiImport.Builder out) {
        JsonMessage.utf8(source,CurlDraft.LIMIT);
        var reader=new CurlRequestReader(out);
        reader.consume(CurlDraft.split(source.strip(),source.startsWith("curl.exe --disable --globoff ")));
        reader.finish();
        return out.finish("cURL","导入的请求");
    }

    private void consume(List<String> words) {
        for (int i=1;i<words.size();i++) {
            String word=words.get(i);
            switch (word) {
                case "-q","--disable","-g","--globoff","-s","--silent","-S","--show-error","-i","--include" -> { continue; }
                case "-L","--location","--compressed" -> {
                    out.notices.add("未采用自动跳转或压缩选项，请核对实际请求");
                    continue;
                }
                case "-I","--head" -> { method("HEAD"); continue; }
            }
            if (!word.startsWith("-")) { address(word);continue; }
            String value;
            if (word.length()>2 && "XdHumb".indexOf(word.charAt(1))>=0) {
                value=word.substring(2);
                word=word.substring(0,2);
            } else {
                if (!VALUES.contains(word)) throw new IllegalArgumentException("不支持此 cURL 选项，请仅提供单条 HTTP 请求。文件、代理和脚本不会读取或执行");
                if (++i>=words.size()) throw new IllegalArgumentException("cURL 选项缺少参数");
                value=words.get(i);
            }
            if (value.equals("-") || value.stripLeading().startsWith("@") && !word.equals("--data-raw")) {
                throw new IllegalArgumentException("不读取文件、标准输入或外部引用，请提供文字正文");
            }
            switch (word) {
                case "-X","--request" -> method(value);
                case "--url" -> address(value);
                case "-H","--header" -> header(value);
                case "-b","--cookie" -> {
                    if (!value.contains("=")) throw new IllegalArgumentException("不读取 Cookie 文件");
                    out.notices.add("未保存 Cookie，请在请求页单独处理");
                }
                case "-u","--user" -> auth("basic");
                case "--oauth2-bearer" -> auth("bearer");
                case "-m","--max-time" -> {
                    if (!value.matches("[0-9]{1,6}(?:\\.[0-9]{1,6})?")) throw new IllegalArgumentException("cURL 超时参数无效");
                    if (!value.equals("20")) out.notices.add("超时时间使用 DataCube 当前设置");
                }
                case "-d","--data","--data-raw","--data-binary","--json" -> {
                    if (value.isEmpty() || json || word.equals("--json") && data.length()!=0) {
                        throw new IllegalArgumentException("请使用非空的单段 JSON 或普通表单");
                    }
                    json=word.equals("--json");
                    data.add(value);
                }
                default -> throw new IllegalArgumentException("不支持此 cURL 选项");
            }
        }
    }

    private void method(String value) {
        if (method!=null) throw new IllegalArgumentException("请仅指定一次方法");
        method=value;
    }

    private void address(String value) {
        if (url!=null || !(value.regionMatches(true,0,"https://",0,8) || value.regionMatches(true,0,"http://",0,7))) {
            throw new IllegalArgumentException("只接受一个完整的 HTTP(S) 地址");
        }
        url=value;
    }

    private void auth(String type) {
        if (auth!=null) throw new IllegalArgumentException("仅支持一种鉴权方式");
        auth=type;
    }

    private void header(String raw) {
        int mark=raw.indexOf(':');
        if (mark<=0 || raw.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("请求头需为单行名称和值");
        String name=raw.substring(0,mark);
        String value=raw.substring(mark+1).strip();
        if (value.isEmpty()) throw new IllegalArgumentException("请展开空值或删除默认头的指令");
        content|=name.equalsIgnoreCase("Content-Type");
        accept|=name.equalsIgnoreCase("Accept");
        headers.addObject().put("key",name).put("value",value);
    }

    private void finish() {
        if (url==null) throw new IllegalArgumentException("请提供 HTTP(S) 地址");
        if (method==null) method=data.length()==0?"GET":"POST";
        var doc=JsonMessage.JSON.createObjectNode();
        var request=doc.putArray("item").addObject().put("name","导入的请求").putObject("request");
        request.put("method",method).put("url",url).set("header",headers);
        if (auth!=null) request.putObject("auth").put("type",auth);
        if (data.length()>0) {
            String body=data.toString();
            if (!content) {
                if (json) header("Content-Type: application/json");
                else if (body.stripLeading().startsWith("{") || body.stripLeading().startsWith("[")) {
                    header("Content-Type: application/json");
                    out.notices.add("缺少 Content-Type，已按 JSON 处理，请核实原接口");
                } else header("Content-Type: application/x-www-form-urlencoded");
            }
            if (json && !accept) header("Accept: application/json");
            request.putObject("body").put("mode","raw").put("raw",body);
        }
        new PostmanReader(out).read(doc);
    }
}
