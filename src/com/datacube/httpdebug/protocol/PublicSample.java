package com.datacube.httpdebug.protocol;

import java.time.Instant;
import java.util.List;

/** Public interoperability fixture. Neither the fixed clock nor its demonstration key is used for dispatch. */
public final class PublicSample {
    public static final Instant CLOCK = Instant.parse("2026-12-18T02:23:45.123Z");
    public static final String NONCE = "demo-8f20";
    public static final String PATH = "/gateway/v1/outbound/query";
    public static final String BODY = "{\n  \"orderNo\": \"OUT-0268\",\n  \"warehouse\": \"中心库\",\n  \"includeLines\": false\n}";
    public static final String EXPECTED_INPUT = "POST\n/gateway/v1/outbound/query\neast-01\n1797560625\ndemo-8f20\n"
            + "864c6551f104b17965be9810d80546b7bdf4a095527247f5c25d21261027bdac";
    public static final String EXPECTED_SIGNATURE = "9b455c05c5696148caa7c7b67a788d9ee823ab079477b76868ed69030572017d";
    private static final String PUBLIC_KEY = "DataCube-public-fixture-only-2026";

    private PublicSample() {}

    public static RequestRecipe request(SignatureRule rule) {
        return new RequestRecipe("POST", PATH, BODY, List.of(new RequestRecipe.Header("X-Tenant-Id", "east-01")),
                RequestRecipe.Auth.BEARER, "", rule, new RequestRecipe.ResponseRule("/code", "\"OK\""));
    }

    public static SignatureRule.Material compute(SignatureRule rule) {
        return request(rule).freeze("", CLOCK, NONCE, new RequestRecipe.Authorization("example", PUBLIC_KEY, null)).material();
    }

    /** Only this closed vocabulary may leave the inspector. Byte values and sample contents stay local. */
    public enum Result {
        MISSING_INPUT("仅本机计算，缺少预期输入"),
        DIFFERENT_INPUT("签名输入不同"),
        TIME_UNIT("签名原文仅时间戳单位不同"),
        UNCHECKED("输入逐字节相符，签名输出未核实"),
        MISSING_OUTPUT("输入逐字节相符，缺少预期输出"),
        MATCH("与该对照样例一致"),
        DIFFERENT_OUTPUT("签名输入一致，输出不同");

        private final String label;
        Result(String label) { this.label = label; }
        public String label() { return label; }
    }

    public record Comparison(Result result, JsonMessage.Difference difference) {
        public String describe() {
            return result.label() + (difference == null ? "" : " · "+difference.describe());
        }
    }

    public static Comparison assess(SignatureRule.Material actual,String expected,String signature,String otherTimestamp) {
        if (expected == null || expected.isEmpty()) return new Comparison(Result.MISSING_INPUT,null);
        var difference = JsonMessage.difference(expected,actual.input());
        if (difference.isPresent()) {
            boolean time = otherTimestamp != null && actual.matchesOtherTimestamp(expected,otherTimestamp);
            return new Comparison(time ? Result.TIME_UNIT : Result.DIFFERENT_INPUT,difference.get());
        }
        return new Comparison(actual.signature().isEmpty() ? Result.UNCHECKED
                : signature == null || signature.isBlank() ? Result.MISSING_OUTPUT
                : signature.equals(actual.signature()) ? Result.MATCH : Result.DIFFERENT_OUTPUT,null);
    }

    public static String compare(SignatureRule.Material actual, String expected, String signature) {
        return assess(actual,expected,signature,null).describe();
    }
}
