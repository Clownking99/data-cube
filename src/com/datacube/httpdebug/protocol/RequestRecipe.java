package com.datacube.httpdebug.protocol;

import tools.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Values live in a request tab. They are never part of a portable template or diagnostic message. */
public record RequestRecipe(String method, String target, String body, List<Header> headers,
                            Auth auth, String authName, SignatureRule signing, ResponseRule response, BodySlots slots,
                            TargetParameters targetParameters, BodyType bodyType, UploadBody upload, String soapAction) {
    public RequestRecipe(String method,String target,String body,List<Header> headers,Auth auth,String authName,
                         SignatureRule signing,ResponseRule response,BodySlots slots,TargetParameters parameters,
                         BodyType type,UploadBody upload) {
        this(method,target,body,headers,auth,authName,signing,response,slots,parameters,type,upload,"");
    }
    public RequestRecipe(String method,String target,String body,List<Header> headers,Auth auth,String authName,
                         SignatureRule signing,ResponseRule response) {
        this(method,target,body,headers,auth,authName,signing,response,BodySlots.NONE);
    }
    public RequestRecipe(String method,String target,String body,List<Header> headers,Auth auth,String authName,
                         SignatureRule signing,ResponseRule response,BodySlots slots) {
        this(method,target,body,headers,auth,authName,signing,response,slots,null);
    }
    public RequestRecipe(String method,String target,String body,List<Header> headers,Auth auth,String authName,
                         SignatureRule signing,ResponseRule response,BodySlots slots,TargetParameters parameters) {
        this(method,target,body,headers,auth,authName,signing,response,slots,parameters,BodyType.JSON);
    }
    public RequestRecipe(String method,String target,String body,List<Header> headers,Auth auth,String authName,
                         SignatureRule signing,ResponseRule response,BodySlots slots,TargetParameters parameters,BodyType type) {
        this(method,target,body,headers,auth,authName,signing,response,slots,parameters,type,null);
    }
    public enum Auth {
        NONE, BEARER, CUSTOM, BASIC, API_KEY, API_KEY_QUERY;

        public boolean token() { return this == BEARER || this == CUSTOM; }
        public boolean portable() { return this == NONE || token(); }
        public String description(String authName) {
            return switch (this) {
                case NONE -> "无";
                case BEARER -> "Authorization · Bearer";
                case CUSTOM -> authName+" · 自定义 Token";
                case BASIC -> "Authorization · Basic Auth · UTF-8";
                case API_KEY -> authName+" · API Key 请求头";
                case API_KEY_QUERY -> authName+" · API Key 查询参数";
            };
        }
    }
    public enum Business { ACCEPTED, REJECTED, UNKNOWN }

    /** One owner for entity metadata, independent of user-supplied business headers. */
    public enum BodyType {
        JSON("application/json"), GRAPHQL("application/json"), FORM("application/x-www-form-urlencoded"),
        TEXT("text/plain; charset=UTF-8"), XML("application/xml; charset=UTF-8"),
        MULTIPART("multipart/form-data"), BINARY(UploadBody.OCTET_STREAM),
        SOAP11("text/xml; charset=UTF-8"), SOAP12("application/soap+xml; charset=UTF-8");

        private final String contentType;
        BodyType(String contentType) { this.contentType = contentType; }
        public String contentType() { return contentType; }
        public boolean soap() { return this == SOAP11 || this == SOAP12; }
        public boolean opaque() { return this == MULTIPART || this == BINARY; }
        public String label() {
            return switch (this) {
                case JSON -> "JSON";
                case GRAPHQL -> "GraphQL";
                case FORM -> "URL 表单";
                case TEXT -> "纯文本";
                case XML -> "XML";
                case SOAP11 -> "SOAP 1.1";
                case SOAP12 -> "SOAP 1.2";
                case MULTIPART -> "文件表单";
                case BINARY -> "二进制";
            };
        }

        void validate(String body, BodySlots slots) {
            if (this != JSON && slots.active()) throw new IllegalArgumentException("正文动态字段只适用于 JSON，请先清除指针");
            switch (this) {
                case BINARY, MULTIPART -> {
                    if (!body.isEmpty()) throw new IllegalArgumentException("上传不能同时附带文本草稿");
                }
                case JSON -> { if (!body.isEmpty()) JsonMessage.parse(body); }
                case GRAPHQL -> GraphQl.read(body);
                case FORM -> {
                    if (FormBody.parse(body).isEmpty()) throw new IllegalArgumentException("请至少启用一个表单字段");
                }
                case SOAP11, SOAP12 -> SoapMessage.request(this,body);
                case TEXT, XML -> {
                    // XML is opaque text. Never load a parser, schema, DTD or external entity here.
                    JsonMessage.utf8(body,JsonMessage.REQUEST_BYTES);
                    if (body.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t')) {
                        throw new IllegalArgumentException("正文含无法显示的控制字符");
                    }
                }
            }
        }
    }

    public record Header(String name, String value) {
        public Header { HttpFields.businessName(name); }
        @Override public String toString() { return name; }
    }

    public record Authorization(String token, String signingKey, Instant expiresAt, String username, String password,
                                String apiKey, CookieSession.Plan cookies) {
        public static final Authorization EMPTY = new Authorization("", "", null);

        public Authorization(String token, String signingKey, Instant expiresAt) {
            this(token,signingKey,expiresAt,"","","",CookieSession.Plan.OFF);
        }

        public Authorization { Objects.requireNonNull(cookies); }

        public Authorization withCookies(CookieSession.Plan plan) {
            return new Authorization(token,signingKey,expiresAt,username,password,apiKey,plan);
        }

        private String basicHeader() {
            if (username == null || username.isBlank() || username.contains(":") || password == null
                    || username.chars().anyMatch(Character::isISOControl)
                    || password.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("Basic 用户名不能为空或含冒号，用户名和密码不能含控制字符");
            }
            byte[] bytes = JsonMessage.utf8(username+":"+password, 6138);
            try { return "Basic "+java.util.Base64.getEncoder().encodeToString(bytes); }
            finally { java.util.Arrays.fill(bytes,(byte)0); }
        }

        private String checkedKey() {
            if (apiKey == null || apiKey.isBlank() || apiKey.length()>8192
                    || !apiKey.equals(apiKey.strip()) || apiKey.chars().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("请填写 API Key 值，两端不能有空白，不能含控制字符");
            }
            return apiKey;
        }

        @Override public String toString() { return "[会话凭据]"; }
    }

    /** A response condition is a JSON Pointer and a typed scalar literal. No inference on missing values. */
    public record ResponseRule(String pointer, String expectedJson) {
        public static final ResponseRule NONE = new ResponseRule("", "");
        public ResponseRule {
            Objects.requireNonNull(expectedJson);
            if (pointer == null || pointer.isEmpty() != expectedJson.isEmpty() || pointer.length() > 512
                    || (!pointer.isEmpty() && !pointer.matches("(?:/(?:[^~/\\p{Cntrl}]|~[01])*)+"))) {
                throw new IllegalArgumentException("业务成功条件需要 JSON 指针和对应的 JSON 值");
            }
            if (!expectedJson.isEmpty()) {
                var value = JsonMessage.parse(expectedJson, 256);
                if (!value.isString() && !value.isIntegralNumber() && !value.isBoolean()) {
                    throw new IllegalArgumentException("业务成功值只能是 JSON 字符串、整数或布尔值");
                }
            }
        }

        public Business assess(JsonNode body) {
            if (pointer.isEmpty() || body == null) return Business.UNKNOWN;
            JsonNode actual = body.at(pointer);
            if (actual.isMissingNode() || actual.isNull() || actual.isContainer()) return Business.UNKNOWN;
            return actual.equals(JsonMessage.parse(expectedJson, 256)) ? Business.ACCEPTED : Business.REJECTED;
        }
    }

    public RequestRecipe {
        var action = RequestMethod.parse(method);
        HttpFields.target(target);
        if (targetParameters != null && !target.equals(targetParameters.target())) {
            throw new IllegalArgumentException("路径参数与目标已不一致，请重新填写");
        }
        Objects.requireNonNull(body);
        headers = List.copyOf(headers);
        Objects.requireNonNull(auth);
        Objects.requireNonNull(signing);
        Objects.requireNonNull(response);
        if (auth == Auth.API_KEY_QUERY) HttpFields.checkQueryKey(target,authName);
        else if (auth != Auth.CUSTOM && auth != Auth.API_KEY && !"".equals(authName)) {
            throw new IllegalArgumentException("请清空未启用的自定义授权头");
        }
        if (!action.allowsBody() && (!body.isEmpty() || bodyType != BodyType.JSON)) {
            throw new IllegalArgumentException(method+" 仅支持路径和 Query，请清空正文");
        }
        if (action == RequestMethod.HEAD && !response.equals(ResponseRule.NONE)) {
            throw new IllegalArgumentException("HEAD 没有响应正文，不能配置 JSON 成功条件");
        }
        Objects.requireNonNull(bodyType).validate(body,Objects.requireNonNull(slots));
        if (bodyType.opaque() ? upload == null || upload.type() != bodyType : upload != null) {
            throw new IllegalArgumentException("正文格式与上传材料不匹配");
        }
        if (bodyType==BodyType.GRAPHQL && action!=RequestMethod.POST) throw new IllegalArgumentException("GraphQL 请求请选择 POST");
        if (bodyType.soap()) {
            if (action!=RequestMethod.POST) throw new IllegalArgumentException("SOAP 请求请选择 POST");
            SoapMessage.checkAction(bodyType,soapAction);
            if (headers.stream().anyMatch(h -> h.name().equalsIgnoreCase("SOAPAction"))
                    || "SOAPAction".equalsIgnoreCase(authName)
                    || List.of(signing.timestampHeader(),signing.nonceHeader(),signing.signatureHeader())
                        .stream().anyMatch("SOAPAction"::equalsIgnoreCase)) {
                throw new IllegalArgumentException("SOAPAction 请在 SOAP 正文页统一配置");
            }
            if (!response.equals(ResponseRule.NONE)) throw new IllegalArgumentException("SOAP 请使用 SOAP 字段断言，并留空 JSON 成功条件");
        } else if (!"".equals(soapAction)) throw new IllegalArgumentException("SOAP Action 仅用于 SOAP 请求");
        slots.validate(method,signing);
        checkNames(headers.stream().map(Header::name).toList(), auth, authName, signing);
    }

    public static void checkNames(List<String> names, Auth auth, String authName, SignatureRule rule) {
        var all = new HttpFields();
        for (String name : names) all.business(name, "value");
        for (String part : rule.parts()) if (part.startsWith("header:")) all.require(part.substring(7));
        if (auth == Auth.BEARER || auth == Auth.BASIC) all.add("Authorization", "value");
        if (auth == Auth.CUSTOM) all.add(HttpFields.customName(authName), "value");
        if (auth == Auth.API_KEY) all.add(HttpFields.keyHeader(authName), "value");
        for (String name : List.of(rule.timestampHeader(), rule.nonceHeader(), rule.signatureHeader())) {
            if (!name.isEmpty()) all.business(name, "value");
        }
    }

    public RequestMethod action() { return RequestMethod.parse(method); }

    public void checkImpact(boolean write) {
        if (bodyType==BodyType.GRAPHQL) GraphQl.read(body).requireRisk(write);
    }

    public String authDescription() { return auth.description(authName); }

    public boolean requiresTls() {
        return auth != Auth.NONE || signing.algorithm() != SignatureRule.Algorithm.NONE;
    }

    public record Frozen(String method, String target, Map<String, String> headers, byte[] body,
                         SignatureRule.Material material, ResponseRule response, Instant createdAt, boolean opaque, boolean graphQl) {
        public Frozen {
            headers = Map.copyOf(headers);
            body = body.clone();
        }
        @Override public byte[] body() { return body.clone(); }
        public int bodyLength() { return body.length; }
        public java.io.InputStream bodyStream() { return new java.io.ByteArrayInputStream(body); }
        public String contentType() { return headers.getOrDefault("Content-Type",""); }
        @Override public String toString() { return method + " · " + body.length + " 字节"; }
    }

    byte[] renderedBytes(Instant time, String nonce) {
        if (upload != null) return upload.assemble();
        return JsonMessage.utf8(slots.render(body,signing,time,nonce),JsonMessage.REQUEST_BYTES);
    }

    public Frozen freeze(String pathPrefix, Instant time, String nonce, Authorization authorization) {
        String actual = HttpFields.target(pathPrefix + target);
        if (auth == Auth.API_KEY_QUERY) {
            String join = !actual.contains("?") ? "?" : actual.indexOf('?') == actual.length()-1 ? "" : "&";
            actual = HttpFields.target(actual+join+authName+"="+HttpFields.encodeComponent(authorization.checkedKey()));
        }
        String cookie = authorization.cookies().header(actual,time);
        var fields = new HttpFields();
        if (upload != null) fields.add("Content-Type",upload.contentType());
        else if (!body.isEmpty()) {
            String parameter=bodyType==BodyType.SOAP12 && !soapAction.isEmpty() ? "; action=\""+soapAction+"\"" : "";
            fields.add("Content-Type",bodyType.contentType()+parameter);
            if (bodyType==BodyType.SOAP11) fields.add("SOAPAction","\""+soapAction+"\"");
        }
        if (bodyType==BodyType.GRAPHQL && headers.stream().noneMatch(h -> h.name().equalsIgnoreCase("Accept"))) {
            fields.add("Accept",GraphQl.ACCEPT);
        }
        for (Header entry : headers) fields.business(entry.name(), entry.value());
        byte[] bytes = renderedBytes(time,nonce);
        SignatureRule.Material material = upload == null
                ? signing.sign(method, actual, fields, bytes, time, nonce, authorization.signingKey())
                : signing.signUpload(method, actual, fields, bytes, time, nonce, authorization.signingKey());
        if (!signing.timestampHeader().isEmpty()) fields.business(signing.timestampHeader(), material.timestamp());
        if (!signing.nonceHeader().isEmpty()) fields.business(signing.nonceHeader(), material.nonce());
        if (!signing.signatureHeader().isEmpty()) fields.business(signing.signatureHeader(), material.signature());
        if (auth == Auth.API_KEY_QUERY && (signing.parts().contains("target") || signing.parts().contains("query"))) {
            material = material.withoutInput();
        }
        if (!cookie.isEmpty()) fields.add("Cookie",cookie);
        if (auth == Auth.BASIC) fields.add("Authorization",authorization.basicHeader());
        if (auth == Auth.API_KEY) fields.add(HttpFields.keyHeader(authName),authorization.checkedKey());
        if (auth.token()) {
            String token = authorization.token();
            if (token == null || token.isBlank() || token.chars().anyMatch(c -> c <= 32 || c > 126)
                    || token.equalsIgnoreCase("Bearer")) throw new IllegalArgumentException("请只填写 Token 值，不带前缀或空格");
            if (authorization.expiresAt() != null && !time.isBefore(authorization.expiresAt())) {
                throw new IllegalArgumentException("Token 已过期，请手动更新");
            }
            if (auth == Auth.BEARER) fields.add("Authorization", "Bearer " + token);
            else fields.add(authName, token);
        }
        return new Frozen(method, actual, fields.snapshot(), bytes, material, response, time,upload != null,bodyType==BodyType.GRAPHQL);
    }

    @Override public String toString() { return method + " · 请求草稿"; }
}
