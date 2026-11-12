package com.datacube.config;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProxyBypassTest {

    private static ProxyBypass of(String... patterns) {
        return new ProxyBypass(List.of(patterns));
    }

    @Test
    void loopbackAlwaysBypassedRegardlessOfPatterns() {
        ProxyBypass empty = of();
        assertTrue(empty.bypasses("localhost"));
        assertTrue(empty.bypasses("127.0.0.1"));
        assertTrue(empty.bypasses("127.9.9.9"));
        assertTrue(empty.bypasses("::1"));
        assertTrue(empty.bypasses("0:0:0:0:0:0:0:1"));
        assertTrue(empty.bypasses("[::1]"));
        assertFalse(empty.bypasses("example.com"));
        assertFalse(empty.bypasses("10.0.0.1"));
    }

    @Test
    void nullOrBlankHostBypassedForSafety() {
        assertTrue(of().bypasses(null));
        assertTrue(of().bypasses("  "));
    }

    @Test
    void exactHostMatchCaseInsensitiveAndTrailingDot() {
        ProxyBypass b = of("api.example.com");
        assertTrue(b.bypasses("api.example.com"));
        assertTrue(b.bypasses("API.Example.COM"));
        assertTrue(b.bypasses("api.example.com."));
        assertFalse(b.bypasses("other.example.com"));
        assertFalse(b.bypasses("example.com"));
    }

    @Test
    void suffixWildcardAndLeadingDot() {
        ProxyBypass star = of("*.example.com");
        assertTrue(star.bypasses("api.example.com"));
        assertTrue(star.bypasses("a.b.example.com"));
        assertTrue(star.bypasses("example.com"));
        assertFalse(star.bypasses("notexample.com"));
        assertFalse(star.bypasses("example.com.evil.net"));

        ProxyBypass dot = of(".example.com");
        assertTrue(dot.bypasses("api.example.com"));
        assertTrue(dot.bypasses("example.com"));
        assertFalse(dot.bypasses("example.com.evil.net"));
    }

    @Test
    void localTokenMatchesDotlessHosts() {
        ProxyBypass b = of("<local>");
        assertTrue(b.bypasses("intranet"));
        assertTrue(b.bypasses("SERVER"));
        assertFalse(b.bypasses("intranet.example.com"));
        assertFalse(b.bypasses("10.0.0.1"));
    }

    @Test
    void ipv4LiteralAndCidr() {
        ProxyBypass ip = of("10.0.0.5");
        assertTrue(ip.bypasses("10.0.0.5"));
        assertFalse(ip.bypasses("10.0.0.6"));

        ProxyBypass cidr = of("10.0.0.0/24");
        assertTrue(cidr.bypasses("10.0.0.1"));
        assertTrue(cidr.bypasses("10.0.0.255"));
        assertFalse(cidr.bypasses("10.0.1.1"));
        assertFalse(cidr.bypasses("example.com"));

        ProxyBypass wide = of("192.168.0.0/16");
        assertTrue(wide.bypasses("192.168.5.9"));
        assertFalse(wide.bypasses("192.169.0.1"));
    }

    @Test
    void ipv6LiteralCanonicalizationAndCidr() {
        ProxyBypass ip = of("2001:db8::1");
        assertTrue(ip.bypasses("2001:0db8:0000:0000:0000:0000:0000:0001"));
        assertTrue(ip.bypasses("[2001:db8::1]"));
        assertFalse(ip.bypasses("2001:db8::2"));

        ProxyBypass cidr = of("2001:db8::/32");
        assertTrue(cidr.bypasses("2001:db8:abcd::9"));
        assertFalse(cidr.bypasses("2001:db9::1"));
    }

    @Test
    void cidrDoesNotResolveNamesAndRejectsBadPrefix() {
        ProxyBypass b = of("10.0.0.0/33", "10.0.0.0/abc", "example.com/24");
        assertFalse(b.bypasses("10.0.0.1"));
        assertFalse(b.bypasses("example.com"));
    }

    @Test
    void multiplePatternsAnyMatch() {
        ProxyBypass b = of("*.internal.corp", "10.0.0.0/8", "<local>");
        assertTrue(b.bypasses("host.internal.corp"));
        assertTrue(b.bypasses("10.5.5.5"));
        assertTrue(b.bypasses("wiki"));
        assertFalse(b.bypasses("public.example.com"));
    }
}