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

    public static String compare(SignatureRule.Material actual, String expected, String signature) {
        if (expected == null || expected.isEmpty()) {
            return "仅本机计算，缺少预期输入";
        }
        return JsonMessage.difference(expected, actual.input())
                .map(difference -> "签名输入不同 · " + difference.describe())
                .orElseGet(() -> actual.signature().isEmpty() ? "输入逐字节相符，签名输出未核实"
                        : signature == null || signature.isBlank() ? "输入逐字节相符，缺少预期输出"
                        : signature.equals(actual.signature()) ? "与该对照样例一致" : "签名输入一致，输出不同");
    }
}
