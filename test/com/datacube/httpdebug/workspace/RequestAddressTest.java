package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.TargetParameters;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class RequestAddressTest {
    @Test void keepsTheRequestTargetByteForByteAndAddsOnlyAnOmittedSlash() {
        String path = "/orders/a%20b?key=%2b&key=a+b&key=&flag&text=%E5%8C%97";
        var address = RequestAddress.parse("HTTPS://Example.invalid:8443"+path);
        assertEquals("https://Example.invalid:8443",address.origin());
        assertEquals(path,address.target());
        assertEquals("/?tag=1",RequestAddress.parse("https://example.invalid?tag=1").target());
        assertEquals("/",RequestAddress.parse("http://[::1]:8080").target());
        assertEquals("/orders?",RequestAddress.parse("http://example.invalid/orders?").target());
        assertEquals("",RequestAddress.parse(path).origin());
        assertEquals(path,RequestAddress.parse(path).target());
        assertFalse(address.toString().contains("Example"));
        assertFalse(address.toString().contains("key="));
    }

    @Test void pathAndQuerySlotsRemainSeparateFromTheAuthority() {
        var a = RequestAddress.parse("https://example.invalid:9443/v1/{id}?tag={name}&tag=%2b");
        assertEquals("/v1/{id}?tag={name}&tag=%2b",a.target());
        assertEquals(2,TargetParameters.fields(a.target()).size());
        assertThrows(IllegalArgumentException.class,() -> new RequestAddress("https://example.invalid/base","/v1"));
        assertThrows(IllegalArgumentException.class,() -> RequestAddress.parse("https://{host}/v1"));
        assertEquals("https://example.invalid",RequestAddress.editingOrigin("https://example.invalid/v1/{id"));
    }

    @ParameterizedTest @ValueSource(strings={
        "//other.invalid/a","file:///a","ftp://example.invalid","http:/v1","https://"," https://example.invalid",
        "https://user:PASS@example.invalid/v1","https://user@example.invalid","https://example.invalid#frag",
        "https://example.invalid/v1#frag","https://example.invalid/v1?x=%0D%0aInjected",
        "https://example.invalid//other.invalid/a","http://example.invalid:0/v1","https://example.invalid:65536",
        "https://example.invalid:/v1","https://example.invalid/a/%2e%2e/admin","https://example.invalid\\@other.invalid/",
        "https://example.invalid?q=%","https://example.invalid/v1?x=a b","https://example.invalid/a;via",
        "http://example.invalid/v1/../a","https://example.invalid/v1?token={key}"
    })
    void rejectsAmbiguousAndDisallowedTargetsBeforeDispatch(String value) {
        var error = assertThrows(IllegalArgumentException.class,() -> RequestAddress.parse(value));
        assertFalse(error.getMessage().contains("PASS"));
        assertFalse(error.getMessage().contains("example.invalid"));
    }
}
