package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;

import java.net.URI;
import java.util.*;
import java.util.regex.Pattern;

import static com.datacube.httpdebug.protocol.RequestRecipe.Auth;

/** Parse a small literal cURL subset into a value-free, unbound draft. No command, file or URL handlers. */
public record CurlDraft(ApiTemplate structure,List<String> manualHeaders) {
    public static final int LIMIT = 128 * 1024;
    private static final int MAX_WORDS = 144;
    private static final Pattern CUSTOM = Pattern.compile("(?:[a-z0-9_-]*token|(?:x[-_])?api[-_]?key)");
    private static final Pattern SIGNING = Pattern.compile(
            "(?:.*(?:signature|timestamp|nonce|digest|hmac)|(?:.*[-_])?(?:x|api|app|req|request|client)?(?:sign|time))(?:[-_].*)?");
    private static final Pattern CONTENT = Pattern.compile("(?i)application/json(?:\\s*;\\s*charset\\s*=\\s*(?:utf-8|\"utf-8\"))?");
    private static final Pattern ROUTE = Pattern.compile("[a-zA-Z][a-zA-Z0-9._~-]{0,63}");

    public CurlDraft { manualHeaders = List.copyOf(manualHeaders); }

    public static CurlDraft parse(String source) {
        JsonMessage.utf8(source,LIMIT);
        var words = split(source.strip(),false);
        if (words.isEmpty() || !Set.of("curl","curl.exe").contains(words.getFirst())) {
            throw new IllegalArgumentException("请粘贴以 curl 或 curl.exe 开头的单条命令");
        }
        var options = new Options();
        for (int i=1;i<words.size();i++) {
            String word = words.get(i);
            if (!word.startsWith("-")) {
                options.url(word);
                continue;
            }
            if (!Set.of("-X","--request","-H","--header","--url","-d","--data","--data-raw","--data-binary","--json").contains(word)) {
                throw new IllegalArgumentException("存在不支持的选项。只接受方法、URL、请求头和一段 JSON，不支持文件或传输选项");
            }
            if (++i >= words.size()) throw new IllegalArgumentException("选项缺少参数");
            String value = words.get(i);
            if (value.isBlank() || value.stripLeading().startsWith("@") || value.equals("-")) {
                throw new IllegalArgumentException("请直接提供文字，不能引用文件、标准输入或空参数");
            }
            switch (word) {
                case "-X", "--request" -> options.method(value);
                case "-H", "--header" -> options.header(value);
                case "--url" -> options.url(value);
                default -> options.body(value);
            }
        }
        return options.build();
    }

    /** POSIX-style single/double quotes and explicit line continuations only. Never evaluate a shell. */
    static List<String> split(String raw,boolean powershellLiterals) {
        var words = new ArrayList<String>();
        StringBuilder word = new StringBuilder();
        char quote = 0;
        boolean started = false;
        for (int i=0;i<raw.length();i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c) && c!='\t' && c!='\n' && c!='\r') throw syntax();
            if (c=='\'' || c=='"') {
                if (quote == 0) { quote=c; started=true; continue; }
                if (quote == c) {
                    if (powershellLiterals && c=='\'' && i+1<raw.length() && raw.charAt(i+1)==c) {
                        word.append(c);
                        i++;
                        continue;
                    }
                    quote=0;
                    continue;
                }
            }
            if (quote!='\'' && c=='\\') {
                if (++i == raw.length()) throw syntax();
                char next = raw.charAt(i);
                if (next=='\r' && i+1<raw.length() && raw.charAt(i+1)=='\n') { i++; continue; }
                if (next=='\n') continue;
                if (next!='\\' && next!='"' && !(quote==0 && (next=='\'' || next==' '))) throw syntax();
                word.append(next);
                started = true;
                continue;
            }
            if (quote!='\'' && (c=='$' || c=='`')) throw syntax();
            if (quote==0) {
                if (c==' ' || c=='\t') {
                    if (started) {
                        words.add(word.toString());
                        if (words.size() >= MAX_WORDS) throw new IllegalArgumentException("命令参数过多");
                        word.setLength(0);
                        started = false;
                    }
                    continue;
                }
                if ("|&;<>()^#{}\r\n".indexOf(c)>=0) throw syntax();
            }
            word.append(c);
            started = true;
        }
        if (quote!=0) throw syntax();
        if (started) words.add(word.toString());
        return words;
    }

    private static IllegalArgumentException syntax() {
        return new IllegalArgumentException("请检查引号与续行。只解析单条文字命令，不支持变量展开、管道、重定向或命令串联");
    }

    private static final class Options {
        private String method;
        private String target;
        private String body;
        private Auth auth = Auth.NONE;
        private String custom = "";
        private final List<RequestRecipe.Header> headers = new ArrayList<>();
        private final List<String> manual = new ArrayList<>();
        private final Set<String> names = new HashSet<>();

        void method(String value) {
            if (method != null) throw new IllegalArgumentException("请只指定一次请求方法");
            method = HttpFields.templateMethod(value);
        }

        void body(String value) {
            if (body != null) throw new IllegalArgumentException("只接受一段完整 JSON 正文");
            body = BodyPattern.capture(value).sample();
        }

        void url(String value) {
            if (target != null) throw new IllegalArgumentException("每次只接受一个 HTTP 或 HTTPS 地址");
            URI uri;
            try { uri = URI.create(value); }
            catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("请核对 URL 和百分号编码"); }
            if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getRawFragment()!=null
                    || uri.getRawAuthority().endsWith(":") || uri.getPort()==0 || uri.getPort()>65535) {
                throw new IllegalArgumentException("请提供完整 HTTP 或 HTTPS 地址，不可含用户信息或片段");
            }
            String path = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            target = HttpFields.target(path+(uri.getRawQuery()==null ? "" : "?"+uri.getRawQuery()));
            for (String segment : path.split("/")) {
                if (!segment.isEmpty() && (!ROUTE.matcher(segment).matches() || segment.matches(".*\\d{5}.*")
                        || segment.matches("(?i)[0-9a-f-]{16,}"))) {
                    throw new IllegalArgumentException("请只保留英文固定路由，移除路径中的动态标识、长数字或编码内容");
                }
            }
        }

        void header(String value) {
            int colon = value.indexOf(':');
            if (colon <= 0 || value.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("请求头请使用单行的 名称: 值");
            }
            String name = value.substring(0,colon);
            if (name.length()>96) throw new IllegalArgumentException("请求头名称超过限额");
            String key = name.toLowerCase(Locale.ROOT);
            String content = value.substring(colon+1).strip();
            if (content.isEmpty() || content.length()>8192 || !names.add(key) || names.size()>60) {
                throw new IllegalArgumentException("请检查空值、重复头或请求头限额");
            }
            switch (key) {
                case "content-type" -> {
                    if (!CONTENT.matcher(content).matches()) throw new IllegalArgumentException("只支持 UTF-8 的 application/json");
                }
                case "accept" -> {
                    if (!content.equalsIgnoreCase("application/json") && !content.equals("*/*")) {
                        throw new IllegalArgumentException("只支持通用或 JSON 返回格式");
                    }
                }
                case "authorization" -> {
                    if (!content.regionMatches(true,0,"Bearer ",0,7) || content.length()<=7) {
                        throw new IllegalArgumentException("Authorization 只识别 Bearer 形式，原值不会带入");
                    }
                    auth(Auth.BEARER,"");
                }
                default -> {
                    if (CUSTOM.matcher(key).matches()) auth(Auth.CUSTOM,HttpFields.customName(name));
                    else if (SIGNING.matcher(key).matches()) manual.add(HttpFields.businessName(name));
                    else headers.add(new RequestRecipe.Header(name,"example"));
                }
            }
        }

        void auth(Auth type,String name) {
            if (auth!=Auth.NONE) throw new IllegalArgumentException("每次只可识别一个 Token 头，请手动核对鉴权方式");
            auth = type;
            custom = name;
        }

        CurlDraft build() {
            if (target==null) throw new IllegalArgumentException("缺少 HTTP 或 HTTPS 地址");
            if (method==null) method = body==null ? "GET" : "POST";
            var shape = new RequestRecipe(method,target,body==null ? "" : body,headers,auth,custom,
                    SignatureRule.none(),RequestRecipe.ResponseRule.NONE);
            var template = ApiTemplate.capture("临时","请求结构","1",ServiceBinding.Risk.UNKNOWN,shape);
            template.synthetic();
            return new CurlDraft(template,manual);
        }
    }

    @Override public String toString() { return "未绑定的请求结构"; }
}
