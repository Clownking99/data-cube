package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.PublicSample;
import com.datacube.httpdebug.protocol.RequestRecipe.Business;
import com.datacube.httpdebug.tools.DataCheck;
import com.datacube.httpdebug.tools.LogTimeline;
import com.datacube.httpdebug.tools.ReleaseCheck;
import com.datacube.httpdebug.workspace.ServiceBinding.Environment;
import com.datacube.httpdebug.workspace.ServiceBinding.Risk;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static com.datacube.httpdebug.runtime.ExchangeResult.State;
import static org.junit.jupiter.api.Assertions.*;

class HandoffBriefTest {
    private static final Instant START = Instant.parse("2026-12-18T02:25:03.260Z");
    private static final String CODE = "a263773646f8";
    private static final String PRIVATE = "private-body-marker";
    private static ExchangeResult result(State state,int status,Business business,boolean sent,boolean released) {
        var snapshot = new ExchangeResult.Snapshot("POST","/private",PRIVATE,PRIVATE,START,"","",
                PRIVATE,7,12,PRIVATE,ReleaseCheck.Peer.UNKNOWN,PRIVATE);
        return new ExchangeResult(START,20_000,status,state,sent,released,business,sent ? snapshot : null,PRIVATE,PRIVATE,7);
    }
    private static String original() {
        return result(State.TIMEOUT,0,Business.UNKNOWN,true,true).handoff(Environment.TEST,Risk.WRITE,CODE);
    }
    private static String append(int n,String text) { return "\n\n补充观察 "+n+" · 人工关联\n"+text; }

    @Test void shippedTextReproducesTheTimedOutReceiptAndItsLogCountsWithoutAReplayOrRawId() throws Exception {
        Path examples = Path.of("docs/product/intranet-toolbox/examples");
        var range = LogTimeline.Window.around(START,20_000,"60","Asia/Shanghai");
        var log = LogTimeline.find(examples.resolve("sample-log.txt"),"trial-W2",range);
        String raw = Files.readString(examples.resolve("practice-handoff.txt"));
        assertEquals(original()+append(1,log.counts().summary()),raw.replace("\r\n","\n").stripTrailing());
        var report = HandoffBrief.read(raw);
        assertEquals(CODE,report.templateCode());
        assertEquals(Risk.WRITE,report.risk());
        assertTrue(report.dispatched());
        assertTrue(report.next().contains("禁止直接重发"));
        assertEquals(List.of(log.counts().summary()),report.observations());
        assertFalse(raw.contains("trial-W2"));
        assertFalse(raw.contains(PRIVATE));
        assertEquals(START,report.started());
        assertEquals(20_000,report.millis());
    }

    @Test void producerAndReaderAgreeOnStatusReleaseAndRiskWithoutUsingResponseContent() {
        for (int code : List.of(200,204,302,401,403,409,502)) {
            for (Risk risk : Risk.values()) for (var env : Environment.values()) {
                for (Business verdict : code<300 ? Business.values() : new Business[]{Business.UNKNOWN}) {
                    var source = result(State.RESPONSE,code,verdict,true,false);
                    var text = source.handoff(env,risk,CODE);
                    var brief = HandoffBrief.read(text.replace("\n","\r\n")+"\r\n");
                    assertEquals(env,brief.environment());
                    assertEquals(risk,brief.risk());
                    assertEquals(source.summary(),brief.result());
                    assertTrue(brief.result().contains("后台未完全释放"));
                    assertFalse(text.contains(PRIVATE));
                    assertEquals(risk!=Risk.QUERY && verdict!=Business.ACCEPTED,brief.next().contains("禁止直接重发"));
                }
            }
        }
        for (State state : State.values()) {
            if (state==State.RESPONSE) continue;
            var text = result(state,0,Business.UNKNOWN,false,true).handoff(Environment.TEST,Risk.UNKNOWN,null);
            if (state==State.METADATA) {
                assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(text),
                        "An undispatched request cannot have received headers");
                continue;
            }
            var brief = HandoffBrief.read(text);
            assertFalse(brief.dispatched());
            assertEquals("临时请求",brief.templateCode());
            assertEquals("核对本地配置",brief.next());
            assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(text+append(1,HandoffBrief.sampleNote(PublicSample.Result.MATCH))));
        }
    }

    @Test void allFourObservationSourcesKeepTheirOwnScopeAndNeverOverrideAnUnknownOutcome() {
        var window = LogTimeline.Window.around(START,20_000,"0","+08:00");
        var notes = List.of(HandoffBrief.queryNote("123456789abc",START.plusSeconds(31),200,Business.ACCEPTED),
                HandoffBrief.sampleNote(PublicSample.Result.UNCHECKED),
                new LogTimeline.Counts(window,0,0,3).summary(),
                "只读核对  "+START+"\n"+DataCheck.Cache.INVISIBLE.summary(),
                "只读核对  "+START+"\n"+new DataCheck.Rows(DbType.ORACLE,0,false,false).summary(),
                "只读核对  "+START+"\n"+new DataCheck.Rows(DbType.POSTGRESQL,20,true,true).summary(),
                HandoffBrief.sampleNote(PublicSample.Result.DIFFERENT_OUTPUT),
                HandoffBrief.queryNote("123456789abc",START.plusSeconds(62),403,Business.UNKNOWN));
        StringBuilder text = new StringBuilder(original());
        for (int i=0;i<notes.size();i++) text.append(append(i+1,notes.get(i)));
        var read = HandoffBrief.read(text.toString());
        assertEquals(notes,read.observations());
        assertTrue(read.result().contains("业务结果未知"));
        assertTrue(read.next().contains("禁止直接重发"));
        assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(text+append(9,notes.getFirst())));
        assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(text.toString().replace("观察 6","观察 3")));
    }

    @Test void neverInterpretsExtraInstructionsArbitraryFieldsOrInconsistentEvidence() {
        var text = original();
        var unrelated = LogTimeline.Window.around(START.plusSeconds(120),20_000,"60","UTC");
        for (String invalid : List.of(text+"\n"+PRIVATE,text.replace("禁止直接重发","立即重发"),
                text.replace("等待超时",PRIVATE),text.replace("20000 ms","99999999 ms"),
                text.replace("20000 ms","-1 ms"),text.replace(CODE,PRIVATE),
                text.replace("业务结果未知","业务通过"),text.replace("可能写入","查询"),
                text.replace("POST","未派发"),text.replace("2026-12-18","2026-13-80"),
                text.replace(" · 业务"," · \u202e业务"),text.replace("等待超时","HTTP 500 · 已收到响应 · 业务通过"),
                text+append(1,"只读核对  "+START+"\n"+PRIVATE),
                text+append(1,new LogTimeline.Counts(unrelated,1,0,0).summary()),
                text+append(1,HandoffBrief.queryNote(CODE,START,401,Business.ACCEPTED)),
                text+append(1,HandoffBrief.sampleNote(PublicSample.Result.MATCH)+" "+PRIVATE),
                "x".repeat(HandoffBrief.LIMIT+1))) {
            var e = assertThrows(IllegalArgumentException.class,() -> HandoffBrief.read(invalid));
            assertFalse(e.getMessage().contains(PRIVATE));
        }
    }
}
