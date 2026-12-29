package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.FlowValue;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.datacube.httpdebug.workspace.ServiceBinding.Environment.*;
import static com.datacube.httpdebug.workspace.VariableStore.*;
import static org.junit.jupiter.api.Assertions.*;

class VariableStoreTest {
    private final VariableStore store = new VariableStore();
    private final ServiceBinding service = new ServiceBinding("Demo",TEST,"API","https://site.invalid/v1","","","","","");
    private final Scope direct = new Scope(service,null);
    private final Item one = new Item("order",FlowValue.string("privateOrder"));
    private final Item two = new Item("line",FlowValue.string("123"));
    private static Scope registered(ServiceBinding service) {
        return new Scope(service,new ApiWorkspace.Registration(service,UUID.randomUUID(),Set.of()));
    }

    @Test void manualValuesStayTypedAndOnlyReplaceAnExplicitlyApprovedSnapshot() {
        var items=readManual("{\"order\":\"123\",\"qty\":1.500,\"active\":true,\"empty\":\"\"}");
        assertTrue(store.list(direct).isEmpty());
        store.put(direct,items,List.of());
        var use=store.begin(direct);
        assertEquals("\"123\"",use.resolve("order").literal());
        assertEquals("1.500",use.resolve("qty").literal());
        assertEquals("true",use.resolve("active").literal());
        assertEquals("",use.resolve("empty").text());
        var before=store.list(direct);
        var replacement=readManual("{\"order\":\"124\",\"newField\":1}");
        assertThrows(IllegalArgumentException.class,()->store.put(direct,replacement,List.of()));
        assertEquals(before,store.list(direct));
        assertTrue(use.current());
        store.put(direct,replacement,before);
        assertFalse(use.current());
        assertThrows(IllegalArgumentException.class,()->store.put(direct,replacement,before));
        assertEquals("124",store.begin(direct).resolve("order").text());
    }

    @Test void manualValuesRejectCredentialMaterialNestedInputsAndInvalidFields() {
        for (var json:List.of("[]","{}","{\"name\":null}","{\"user\":{\"code\":1}}","{\"sid\":\"excluded\"}",
                "{\"token\":\"excluded\"}","{\"key\":\"excluded\"}","{\"orderId\":\"Bearer excluded\"}",
                "{\"id\":\"{{value}}\"}","{\"order\":1,\"order\":2}","{\"a\":\"bad\\nvalue\"}",
                "{\"name\":\""+"测".repeat(400)+"\"}","{\"line\":[1]}")) {
            var error=assertThrows(IllegalArgumentException.class,() -> readManual(json));
            assertFalse(error.getMessage().contains("excluded"));
        }
        StringJoiner fields=new StringJoiner(",","{","}");
        for (int i=0;i<MAX;i++) fields.add("\"key"+i+"\":0");
        assertEquals(MAX,readManual(fields.toString()).size());
        fields.add("\"extra\":0");
        assertThrows(IllegalArgumentException.class,() -> readManual(fields.toString()));
    }

    @Test void scopeIncludesWorkbenchRegistrationRevisionAndServiceAndNeverProduction() {
        var original = registered(service);
        var newer = registered(service);
        store.put(original,List.of(one),List.of());
        assertEquals(List.of(one),store.list(original));
        assertTrue(new VariableStore().list(original).isEmpty());
        for (var other : List.of(newer,direct,new Scope(RequestAddress.temporary("https://site.invalid"),null),
                new Scope(new ServiceBinding("Demo",STAGING,"API",service.baseUrl(),"","","","",""),null))) {
            assertThrows(IllegalArgumentException.class,() -> store.begin(other).resolve("order"));
        }
        var use = store.begin(original);
        use.resolve("order");
        store.retain(List.of(newer.registration()));
        assertFalse(use.current());
        assertTrue(store.list(original).isEmpty());
        assertThrows(IllegalArgumentException.class,() -> new Scope(
                new ServiceBinding("Demo",PRODUCTION,"API",service.baseUrl(),"","","","",""),null));
        assertFalse(one.toString().contains("privateOrder"));
    }

    @Test void changedBindingsInvalidateOnlyTheirConsumersEvenWhenRestoredToTheSameText() {
        store.put(direct,List.of(one),List.of());
        var first = store.begin(direct);
        assertEquals("privateOrder",first.resolve("order").text());
        store.put(direct,List.of(two),List.of());
        assertTrue(first.current());
        var previous = store.list(direct);
        store.put(direct,List.of(one),previous);
        assertFalse(first.current());
        assertThrows(IllegalArgumentException.class,() -> store.remove(direct,previous.getFirst()));
        assertThrows(IllegalArgumentException.class,() -> store.put(direct,List.of(one,two),previous));
        var next = store.begin(direct);
        for (int i=0;i<64;i++) next.resolve("order");
        assertThrows(IllegalArgumentException.class,() -> next.resolve("line"));
        assertEquals(List.of("order"),next.names());
        store.clear(direct);
        assertFalse(next.current());
        assertThrows(IllegalArgumentException.class,() -> store.put(direct,List.of(one),previous));
    }

    @Test void clearAllUsesTheApprovedInventoryIncludingChangesWithIdenticalCounts() {
        var other = registered(service);
        store.put(direct,List.of(one),List.of());
        store.put(other,List.of(two),List.of());
        var first = store.inventory();
        assertEquals(2,first.count());
        var consumer = store.begin(direct);
        consumer.resolve("order");
        store.put(other,List.of(two),store.list(other));
        assertThrows(IllegalArgumentException.class,() -> store.clearAll(first));
        assertTrue(consumer.current());
        store.clearAll(store.inventory());
        assertFalse(consumer.current());
        assertTrue(store.list(other).isEmpty());
        assertEquals(0,store.inventory().count());
    }

    @Test void closingWorkbenchInvalidatesRetainedReviewsAndLateWrites() {
        store.put(direct,List.of(one),List.of());
        var review = store.begin(direct);
        review.resolve("order");
        store.close();
        assertTrue(store.list(direct).isEmpty());
        assertFalse(review.current());
        assertThrows(IllegalStateException.class,() -> store.put(direct,List.of(one),List.of()));
    }

    @Test void duplicateOrOverflowingBatchDoesNotSaveAPrefix() {
        assertThrows(IllegalArgumentException.class,() -> store.put(direct,List.of(one,one),List.of()));
        assertTrue(store.list(direct).isEmpty());
        for (int i=0;i<MAX-1;i++) store.put(direct,List.of(new Item("v"+i,two.value())),List.of());
        assertThrows(IllegalArgumentException.class,() -> store.put(direct,List.of(one,two),List.of()));
        assertEquals(MAX-1,store.list(direct).size());
        assertThrows(IllegalArgumentException.class,() -> store.begin(direct).resolve(one.name()));
    }
}
