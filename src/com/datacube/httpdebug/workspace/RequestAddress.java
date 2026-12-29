package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.HttpFields;
import com.datacube.httpdebug.protocol.FlowValue;
import com.datacube.httpdebug.protocol.VariableReferences;
import com.datacube.httpdebug.protocol.TargetParameters;

import java.util.Locale;

/**
 * Splits an address bar into the user-selected origin and the exact origin-form target.
 * No network, guessing, percent decoding, normalization of the path, or second source of authority.
 */
public record RequestAddress(String origin, String target) {
    public static final int MAX_LENGTH = 10240;
    public RequestAddress {
        if (origin == null || target == null) throw new IllegalArgumentException("请输入请求地址");
        if (!origin.isEmpty()) {
            var service = temporary(origin);
            if (!service.prefix().isEmpty() || !origin.equals(service.baseUrl())) {
                throw new IllegalArgumentException("完整 URL 中的服务地址无效");
            }
        }
        if (VariableReferences.present(target)) VariableReferences.target(target,key -> FlowValue.string("x"));
        else if (TargetParameters.present(target)) TargetParameters.fields(target);
        else HttpFields.target(target);
    }

    /** Both an unbound path for offline inspection and a complete URL are allowed in a quick draft. */
    public static RequestAddress parse(String address) {
        if (address == null || address.isEmpty()) return new RequestAddress("","/");
        if (address.length() > MAX_LENGTH) throw new IllegalArgumentException("请求地址过长");
        if (address.startsWith("/")) return new RequestAddress("",address);
        String origin = editingOrigin(address);
        if (origin.isEmpty()) {
            throw new IllegalArgumentException("请填完整的 HTTP(S) URL，或填写以 / 开头的相对路径");
        }
        String path = address.substring(origin.length());
        return new RequestAddress(origin,path.startsWith("/") ? path : "/"+path);
    }

    /** May be incomplete while typing. Never use this value as a dispatch target. */
    public static String editingOrigin(String address) {
        if (address == null || !(address.regionMatches(true,0,"https://",0,8)
                || address.regionMatches(true,0,"http://",0,7))) return "";
        int first = address.indexOf("://")+3;
        int end = first;
        while (end < address.length() && address.charAt(end) != '/' && address.charAt(end) != '?') end++;
        return address.substring(0,first).toLowerCase(Locale.ROOT)+address.substring(first,end);
    }

    public static ServiceBinding temporary(String baseUrl) {
        return new ServiceBinding("临时",ServiceBinding.Environment.TEST,"本页",baseUrl,"","","","","");
    }

    @Override public String toString() { return "本页请求地址"; }
}
