package com.datacube.httpdebug.protocol;

import java.util.Arrays;
import java.util.List;

/** Deliberately closed list. The portable template, login and production protocols remain narrower. */
public enum RequestMethod {
    POST, GET, PUT, PATCH, DELETE, HEAD, OPTIONS;

    public static final List<String> NAMES = Arrays.stream(values()).map(Enum::name).toList();

    public static RequestMethod parse(String value) {
        if (value == null || !NAMES.contains(value)) throw new IllegalArgumentException("请选择支持的 HTTP 方法");
        return valueOf(value);
    }

    public boolean allowsBody() { return this == POST || this == PUT || this == PATCH; }
    public boolean requiresWrite() { return this == PUT || this == PATCH || this == DELETE; }
    public boolean metadata() { return this == HEAD || this == OPTIONS; }
    public boolean portable() { return this == POST || this == GET; }
}
