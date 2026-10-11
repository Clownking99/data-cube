package com.datacube.agent.protocol;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static com.datacube.agent.protocol.ProtocolException.Code.*;

class StrictBoundariesTest {
    static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    @ParameterizedTest @ValueSource(strings = {"{\"a\":1,\"a\":2}","{\"a\":1,\"\\u0061\":2}","{}{}","{} true","[1,]","NaN","/*x*/{}","{a:1}","{\"a\":\"\\uD800\"}","{\"\\uDC00\":1}"})
    void strictSyntaxAndEscapedUnicodeCannotBeAccepted(String value) {
        var failure = assertThrows(ProtocolException.class,() -> StrictJson.parse(bytes(value),2048));
        assertNull(failure.getCause()); assertEquals(0,failure.getSuppressed().length);
        assertFalse(failure.toString().contains(value));
    }
    @ParameterizedTest @ValueSource(strings = {"c080","eda080","f4908080","e99b","80"})
    void malformedUtf8IsRejectedBeforeJson(String hex) {
        var failure = assertThrows(ProtocolException.class,() -> StrictJson.parse(HexFormat.of().parseHex(hex),32)); assertEquals(UTF8,failure.code());
    }
    @Test void largeIntegerAndDecimalRemainExactAndValuesAreImmutable() {
        String raw = "{\"n\":1234567890123456789012345678901234567890,\"d\":1.2300000000000000000000001,\"u\":\"雪😀\"}";
        var value = StrictJson.parse(bytes(raw),4096); var node = value.node();
        assertEquals(new BigInteger("1234567890123456789012345678901234567890"),node.get("n").bigIntegerValue());
        assertEquals(new BigDecimal("1.2300000000000000000000001"),node.get("d").decimalValue());
        byte[] encoded = value.utf8(4096); assertEquals(value,StrictJson.parse(encoded,4096)); Arrays.fill(encoded,(byte)0);
        assertEquals("雪😀",value.node().get("u").asString()); assertFalse(value.toString().contains("雪"));
    }
    @Test void jsonDepthStringNumberAndRawByteLimitsApplyAtBoundaries() {
        assertDoesNotThrow(() -> StrictJson.parse(bytes("[".repeat(32)+"0"+"]".repeat(32)),4096));
        assertThrows(ProtocolException.class,() -> StrictJson.parse(bytes("[".repeat(33)+"0"+"]".repeat(33)),4096));
        assertDoesNotThrow(() -> StrictJson.parse(bytes("1".repeat(128)),1024));
        assertThrows(ProtocolException.class,() -> StrictJson.parse(bytes("1".repeat(129)),1024));
        assertThrows(ProtocolException.class,() -> StrictJson.parse(bytes("\""+"x".repeat(262145)+"\""),1_048_576));
        var body = bytes("{\"雪\":1}"); assertDoesNotThrow(() -> StrictJson.parse(body,body.length));
        assertEquals(LIMIT,assertThrows(ProtocolException.class,() -> StrictJson.parse(body,body.length-1)).code());
        var value = StrictJson.parse(body,body.length); byte[] normalized = value.utf8(128);
        assertArrayEquals(normalized,value.utf8(normalized.length));
        assertEquals(LIMIT,assertThrows(ProtocolException.class,() -> value.utf8(normalized.length-1)).code());
    }
    @ParameterizedTest @ValueSource(strings = {"\n","\r\n","\r"})
    void rawLineEventAndTotalBudgetsIncludeEverySeparatorByte(String separator) {
        byte[] raw = bytes(":x"+separator+separator); int line = 2+separator.length();
        for (int split = 0; split <= raw.length; split++) {
            var exact = new SseDecoder(line,raw.length,raw.length,(a,b) -> fail("Comment is not a data event"));
            exact.accept(raw,0,split); exact.accept(raw,split,raw.length-split); exact.finish(); assertEquals(raw.length,exact.bytesReceived());
        }
        for (int which = 0; which < 3; which++) {
            var limited = new SseDecoder(line-(which==0?1:0),raw.length-(which==1?1:0),raw.length-(which==2?1:0),(a,b) -> {});
            assertEquals(LIMIT,assertThrows(ProtocolException.class,() -> { limited.accept(raw,0,raw.length); limited.finish(); }).code());
        }
        byte[] twice = bytes(":x"+separator+separator+":x"+separator+separator);
        var reset = new SseDecoder(line,raw.length,twice.length,(a,b) -> {});
        for (int i=0;i<twice.length;i++) reset.accept(twice,i,1);
        reset.finish(); assertEquals(twice.length,reset.bytesReceived());
    }
    @ParameterizedTest @ValueSource(strings = {"\n","\r\n","\r"})
    void arbitraryFragmentsMultilineDataCommentsAndInitialBomAreSupported(String separator) {
        byte[] raw = bytes("\uFEFF:雪"+separator+"ignored: field"+separator+"retry: 1"+separator+"id: ignored"+separator+"event: message"+separator+"data: 一"+separator+"data: 二"+separator+separator);
        for (int split=0;split<=raw.length;split++) {
            var events = new ArrayList<String>(); var decoder = new SseDecoder(raw.length,raw.length,raw.length,(a,b) -> events.add(a+"="+b));
            decoder.accept(raw,0,split); decoder.accept(raw,split,raw.length-split); decoder.finish(); assertEquals(List.of("message=一\n二"),events);
        }
        var events = new ArrayList<String>(); var decoder = new SseDecoder(raw.length,raw.length,raw.length,(a,b)->events.add(b));
        for(int i=0;i<raw.length;i++)decoder.accept(raw,i,1);decoder.finish();assertEquals(List.of("一\n二"),events);
    }
    @Test void framingRejectsUnclosedEventMiddleBomAndBrokenUtf8AndCannotResumeAfterFailure() {
        for(String raw:List.of("data: x","data: x\n",":comment\n","event: message\n")) {
            var d=new SseDecoder(256,256,256,(a,b)->{});byte[] b=bytes(raw);d.accept(b,0,b.length);
            assertEquals(INCOMPLETE,assertThrows(ProtocolException.class,d::finish).code());
        }
        var mid=new SseDecoder(256,256,256,(a,b)->{});byte[] raw=bytes(":ok\n\n\uFEFFdata: x\n\n");
        assertEquals(UNSUPPORTED,assertThrows(ProtocolException.class,()->mid.accept(raw,0,raw.length)).code());
        assertEquals(STATE,assertThrows(ProtocolException.class,()->mid.accept(new byte[0],0,0)).code());
        var bad=new SseDecoder(256,256,256,(a,b)->{});byte[] malformed={':',(byte)0xc0,(byte)0x80,'\n','\n'};
        assertEquals(UTF8,assertThrows(ProtocolException.class,()->bad.accept(malformed,0,malformed.length)).code());
    }
}
