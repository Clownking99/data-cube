package com.datacube.config;

import com.datacube.config.ProxySettings.Mode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProxySettingsTest {

    @Test
    void directDefaultIgnoresHostPort() {
        ProxySettings s = ProxySettings.direct();
        assertEquals(Mode.DIRECT, s.mode());
        assertEquals("", s.host());
        assertEquals(0, s.port());
        assertTrue(s.bypass().isEmpty());
    }

    @Test
    void manualNormalizesHostAndKeepsPort() {
        ProxySettings s = ProxySettings.manual("  Proxy.Example.COM ", 8080, List.of("*.internal"));
        assertEquals(Mode.MANUAL, s.mode());
        assertEquals("proxy.example.com", s.host());
        assertEquals(8080, s.port());
        assertEquals(List.of("*.internal"), s.bypass());
    }

    @Test
    void systemIgnoresHostPort() {
        ProxySettings s = new ProxySettings(Mode.SYSTEM, "ignored", 9999, List.of());
        assertEquals("", s.host());
        assertEquals(0, s.port());
    }

    @Test
    void manualRequiresValidHost() {
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("", 8080, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("   ", 8080, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("http://proxy", 8080, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("user@proxy", 8080, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("proxy/path", 8080, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("pro xy", 8080, List.of()));
    }

    @Test
    void manualRejectsAuthoritiesAndAcceptsHostOnlyIpv6() {
        for(String invalid:List.of("proxy.invalid:8080","proxy?x","proxy#fragment","-proxy","a..b","127.0.0.256","[::1]:8080"))
            assertThrows(IllegalArgumentException.class,()->ProxySettings.manual(invalid,7890,List.of()),invalid);
        assertEquals("::1",ProxySettings.manual("[::1]",7890,List.of()).host());
        assertEquals("2001:db8::1",ProxySettings.manual("2001:db8::1",7890,List.of()).host());
    }

    @Test
    void manualRequiresValidPort() {
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("127.0.0.1", 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("127.0.0.1", -1, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("127.0.0.1", 65536, List.of()));
        assertEquals(65535, ProxySettings.manual("127.0.0.1", 65535, List.of()).port());
        assertEquals(1, ProxySettings.manual("127.0.0.1", 1, List.of()).port());
    }

    @Test
    void bypassIsImmutableCopyAndValidated() {
        List<String> mutable = new ArrayList<>(List.of("a.com"));
        ProxySettings s = ProxySettings.manual("127.0.0.1", 7890, mutable);
        mutable.add("b.com");
        assertEquals(List.of("a.com"), s.bypass());
        assertThrows(UnsupportedOperationException.class, () -> s.bypass().add("c.com"));

        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("127.0.0.1", 7890, List.of("  ")));
        assertThrows(IllegalArgumentException.class,
                () -> ProxySettings.manual("127.0.0.1", 7890, List.of("x".repeat(254))));
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i <= ProxySettings.MAX_BYPASS_ENTRIES; i++) tooMany.add("h" + i + ".com");
        assertThrows(IllegalArgumentException.class, () -> ProxySettings.manual("127.0.0.1", 7890, tooMany));
    }

    @Test
    void nullModeRejectedAndNullBypassBecomesEmpty() {
        assertThrows(IllegalArgumentException.class, () -> new ProxySettings(null, "", 0, List.of()));
        assertTrue(new ProxySettings(Mode.DIRECT, "", 0, null).bypass().isEmpty());
    }

    @Test
    void toStringDoesNotLeakBeyondLocalProxyAddress() {
        String s = ProxySettings.manual("127.0.0.1", 7890, List.of("a.com", "b.com")).toString();
        assertTrue(s.contains("MANUAL"));
        assertTrue(s.contains("bypass=2"));
    }
}