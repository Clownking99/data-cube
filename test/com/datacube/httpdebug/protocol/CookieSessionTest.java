package com.datacube.httpdebug.protocol;

import com.datacube.httpdebug.runtime.ApiTransport;
import com.datacube.httpdebug.workspace.RequestAddress;
import com.datacube.httpdebug.workspace.ServiceBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.List;
import static com.datacube.httpdebug.protocol.RequestRecipe.*;
import static org.junit.jupiter.api.Assertions.*;

class CookieSessionTest {
    private static final String SITE = "https://alpha.example:9443/svc";
    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private final CookieSession jar = new CookieSession();

    private CookieSession.Result accept(String... lines) {
        var plan = jar.plan(SITE,"/orders/login?ignored=/x",NOW);
        return jar.apply(plan.received(List.of(lines),NOW),NOW);
    }
    private String header(String target) {
        return jar.plan(SITE,target,NOW).header("/svc"+target,NOW);
    }

    @Test void optInIsLocalToAnExactServiceAndSelectionExpiresOnAnyChange() {
        assertSame(CookieSession.Plan.OFF,jar.plan(SITE,"/orders",NOW));
        assertNull(accept("session=disabled"));
        assertThrows(IllegalArgumentException.class,() -> jar.enable("http://alpha.example:9443/svc"));
        jar.enable(SITE);
        jar.put("SESSION","secret","/",null,NOW);
        var plan = jar.plan(SITE,"/orders",NOW);
        assertTrue(plan.valid(NOW));
        assertEquals("SESSION=secret",plan.header("/svc/orders?a=1",NOW));
        for (String site : List.of("https://alpha.example/svc","https://alpha.example:9443/anything","https://sub.alpha.example:9443/svc")) {
            assertThrows(IllegalArgumentException.class,() -> jar.plan(site,"/orders",NOW));
            assertFalse(plan.covers(site,"/orders"));
        }
        assertThrows(IllegalArgumentException.class,() -> plan.header("/svc/carts",NOW));
        var pending = plan.received(List.of("B=secondSecret; Path=/"),NOW);
        var another = new CookieSession();
        another.enable(SITE);
        another.put("SESSION","secret","/",null,NOW);
        assertNull(another.apply(pending,NOW));
        jar.pause();
        assertFalse(plan.valid(NOW));
        assertSame(CookieSession.Plan.OFF,jar.plan(SITE,"/orders",NOW));
        assertNull(jar.apply(pending,NOW));
        jar.enable(SITE);
        assertEquals("SESSION=secret",header("/orders"));
        jar.reset();
        assertFalse(jar.hasState());
        assertTrue(jar.list(null,NOW).isEmpty());
        assertNull(jar.apply(pending,NOW));
    }

    @Test void pathMatchingIsCaseSensitiveSegmentBoundedAndSortedWithServerDefaultPath() {
        jar.enable(SITE);
        assertEquals(new CookieSession.Result(4,0,0),accept("id=outer; Path=/","id=deeper; Path=/svc/orders/",
                "id=inner; Secure; HttpOnly; SameSite=Strict","session=a==; Domain=.Alpha.Example; Path=/svc/orders"));
        assertEquals("id=deeper; id=inner; session=a==; id=outer",header("/orders/today"));
        assertEquals("id=inner; session=a==; id=outer",header("/orders?ignored=/"));
        assertEquals("id=outer",header("/ordersExtra"));
        assertEquals("id=outer",header("/Orders/x"));
        var list = jar.list("/orders",NOW);
        assertEquals("响应 · Secure · HttpOnly · SameSite=Strict",list.get(2).flags());
        assertFalse(list.get(1).matches());
        assertFalse(list.toString().contains("inner"));
        jar.select(list.get(2).key(),false);
        accept("id=replaced");
        assertEquals("session=a==; id=outer",header("/orders"));
        jar.select(list.get(2).key(),true);
        assertEquals("id=replaced; session=a==; id=outer",header("/orders"));
        jar.remove(list.get(2).key());
        assertEquals("session=a==; id=outer",header("/orders"));
        jar.clear();
        assertTrue(jar.enabled());
        assertTrue(header("/orders").isEmpty());
    }

    @Test void maxAgeOverridesExpiresAndPastDatesRemoveOnlyTheMatchingPath() {
        jar.enable(SITE);
        accept("id=permanent; Path=/","id=temporary; Max-Age=60; Expires=Thu, 01 Jan 1970 00:00:00 GMT",
                "v=one; Expires=Fri, 01 Jan 2027 00:00:00 GMT","w=two; Expires=Fri, 01-Jan-2027 00:00:00 GMT");
        assertEquals(4,jar.list("/orders",NOW).size());
        assertEquals(Instant.parse("2027-01-01T00:00:00Z"),jar.list("/orders",NOW).get(3).until());
        var before = jar.plan(SITE,"/orders",NOW);
        assertTrue(before.valid(NOW.plusSeconds(59)));
        assertFalse(before.valid(NOW.plusSeconds(60)));
        assertThrows(IllegalArgumentException.class,() -> before.header("/svc/orders",NOW.plusSeconds(60)));
        assertEquals(new CookieSession.Result(0,3,0),accept("id=; Max-Age=0; Expires=Fri, 01 Jan 2027 00:00:00 GMT",
                "v=x; Max-Age=-1","w=x; Expires=Thu, 01 Jan 1970 00:00:00 GMT"));
        assertEquals("id=permanent",header("/orders"));
        jar.put("short","value","/",NOW.plusSeconds(1),NOW);
        assertEquals(1,jar.plan(SITE,"/orders",NOW.plusSeconds(1)).count());
    }

    @ParameterizedTest @ValueSource(strings={"a=b; Domain=example","a=b; Domain=alpha.example.","a=b; Domain=other.example",
            "a=b; Secure; Partitioned","a=b; SameSite=None","a=b; Max-Age=not-a-number","a=b; Expires=bad",
            "a=b; Path=relative","a=b; Path=/; path=/svc","a=b; Path=/svc?x=1","a=b; Domain=alpha.example; Domain=other",
            "a=b,c=d","a=no space","a=some\r\nSet-Cookie: second=bad","bad name=value","bad","=none",
            "__Host-id=1; Secure","__Host-id=1; Path=/","__Host-id=1; Domain=alpha.example; Secure; Path=/",
            "__Secure-id=1","__Http-id=1; Secure","a=b; Path=/\u0000"})
    void malformedOrCrossServiceSetCookieDoesNotDiscardOtherEntries(String line) {
        jar.enable(SITE);
        assertEquals(new CookieSession.Result(1,0,1),accept(line,"__Host-id=ok; Secure; Path=/; HttpOnly; SameSite=None"));
        assertEquals("__Host-id=ok",header("/test"));
    }

    @Test void invalidManualValuesSizesAndCountsAreRefusedWithoutHeaderTruncation() {
        jar.enable(SITE);
        for (String value : List.of("one; cookie=another","line\nbreak","空","\"unterminated","\\","v".repeat(4095))) {
            assertThrows(IllegalArgumentException.class,() -> jar.put("c",value,"/",null,NOW));
        }
        for (int i=0;i<32;i++) jar.put("n"+i,"x","/",null,NOW);
        assertThrows(IllegalArgumentException.class,() -> jar.put("extra","x","/",null,NOW));
        assertEquals(new CookieSession.Result(0,0,1),accept("another=x"));
        assertEquals(new CookieSession.Result(1,1,0),accept("n0=; Path=/; Max-Age=0","updated=x"));
        jar.clear();
        jar.put("s","a".repeat(4094),"/",null,NOW);
        jar.put("t","b".repeat(4094),"/",null,NOW);
        assertThrows(IllegalArgumentException.class,() -> jar.plan(SITE,"/test",NOW));
    }

    @Test void cookieHeaderIsReservedAndCannotEscapeThroughPreflightOrInsecureDispatch() {
        jar.enable(SITE);
        jar.put("id","privateVALUE","/",null,NOW);
        var plan = jar.plan(SITE,"/orders/today",NOW);
        var auth = Authorization.EMPTY.withCookies(plan);
        var r = new RequestRecipe("GET","/orders/today","",List.of(),Auth.NONE,"",SignatureRule.none(),ResponseRule.NONE);
        var f = r.freeze("/svc",NOW,"",auth);
        assertEquals("id=privateVALUE",f.headers().get("Cookie"));
        var preview = RequestInspection.create(r,f,null);
        assertTrue(preview.overview().contains("Cookie  1"));
        for (var text : List.of(auth.toString(),f.toString(),preview.render(true),plan.toString(),jar.list("/",NOW).toString())) {
            assertFalse(text.contains("privateVALUE"));
        }
        assertThrows(IllegalArgumentException.class,() -> new Header("Cookie","custom"));
        for (var site : List.of(RequestAddress.temporary("http://alpha.example:9443/svc"),RequestAddress.temporary("https://other.example/svc"),
                new ServiceBinding("demo",ServiceBinding.Environment.PRODUCTION,"svc",SITE,"","","","",""))) {
            assertThrows(IllegalArgumentException.class,() -> new ApiTransport.Ticket(site,ServiceBinding.Risk.QUERY,r,auth,true,null,()->true));
        }
    }
}
