package com.datacube.fx;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.runtime.ExchangeResult;
import com.datacube.httpdebug.runtime.ExchangeResult.State;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import org.fxmisc.richtext.CodeArea;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static com.datacube.fx.FxUiTestSupport.call;
import static org.junit.jupiter.api.Assertions.*;

class ApiResponseViewerTest {
    private static final class Panel extends OpsPage {
        final TextArea raw = OpsUi.view("raw","",6), headers = OpsUi.view("headers","",6);
        final TextArea sent = OpsUi.view("sent","",6), handoff = OpsUi.view("handoff","",6);
        final TabPane tabs = OpsUi.tabs("views",OpsUi.tab("正文",null),OpsUi.tab("头",headers),
                OpsUi.tab("快照",sent),OpsUi.tab("交接",handoff));
        final ApiResponseViewer viewer = new ApiResponseViewer(this,tabs,raw,headers,sent,handoff);
        Panel() {
            super("test-viewer");
            setCenter(new VBox(viewer.format(),viewer.search(),viewer.searchBar(),tabs));
            new Scene(this,710,510);
            applyCss();
            layout();
        }
        TextField filter() { return (TextField) lookup("#api-response-filter"); }
        String count() { return ((Label) lookup("#api-response-count")).getText(); }
        void key(KeyCode code,boolean shift) {
            filter().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED,"","",code,shift,false,false,false));
        }
        @Override void dispose() { viewer.clear(); }
    }

    private static ExchangeResult response(String text,State state,int size) {
        return new ExchangeResult(Instant.EPOCH,8,200,state,true,true,RequestRecipe.Business.UNKNOWN,null,"",text,size);
    }

    private static ExchangeResult json(String text) {
        return response(text,State.RESPONSE,text.getBytes(StandardCharsets.UTF_8).length);
    }

    @Test void distinguishesEmptyResponsesFromIncompleteReadsWithoutPuttingHintsInThePayload() throws Exception {
        var p = call(Panel::new);
        call(() -> {
            try {
                for (var state : new State[]{State.TRANSPORT,State.CANCELLED,State.TIMEOUT,State.HEADERS,
                        State.METADATA,State.FORMAT,State.LIMIT,State.ENCODING}) {
                    var result = response("",state,0);
                    p.viewer.display(result,false);
                    assertTrue(p.raw.getText().isEmpty());
                    assertTrue(p.viewer.format().isDisabled());
                    String prompt = p.raw.getPromptText();
                    switch (state) {
                        case FORMAT, METADATA -> assertTrue(prompt.contains("没有正文"),prompt);
                        case HEADERS -> assertTrue(prompt.contains("未读取"),prompt);
                        case LIMIT -> assertTrue(prompt.contains("超出"),prompt);
                        case ENCODING -> assertTrue(prompt.contains("编码"),prompt);
                        default -> {
                            assertTrue(prompt.contains("读取中断"),prompt);
                            assertFalse(result.displaySummary().contains("0 字节"));
                        }
                    }
                }
                p.viewer.display(json("{\"ok\":true}"),false);
                assertEquals("",p.raw.getPromptText());
                p.viewer.display(json("{\"private\":true}"),true);
                assertTrue(p.raw.getText().isEmpty());
                assertTrue(p.raw.getPromptText().contains("不再显示"));
                p.viewer.clear();
                assertTrue(p.raw.getPromptText().contains("发送后"));
                return null;
            } finally { p.finalizeOnFx(); }
        });
    }

    @Test void searchesNonOverlappingValuesInTheSelectedViewAndResetsWithTheReceipt() throws Exception {
        var p = call(Panel::new);
        try {
            call(() -> {
                p.viewer.display(json("\"aaaaa\""),false);
                p.viewer.find();
                p.filter().setText("aa");
                assertEquals("1 / 2",p.count());
                assertEquals(1,p.raw.getSelection().getStart());
                p.key(KeyCode.ENTER,true);
                assertEquals(3,p.raw.getSelection().getStart());
                assertEquals("2 / 2",p.count());
                p.key(KeyCode.ENTER,false);
                assertEquals(1,p.raw.getSelection().getStart());
                p.headers.setText("aa");
                p.tabs.getSelectionModel().select(1);
                assertEquals("1 / 1",p.count());
                assertFalse(p.viewer.format().isManaged());
                p.tabs.getSelectionModel().select(2);
                assertEquals("未找到",p.count());
                p.sent.setText("xx aa 123");
                assertEquals("1 / 1",p.count());
                return null;
            });
            call(() -> {
                assertEquals("aa",p.sent.getSelectedText());
                p.tabs.getSelectionModel().select(3);
                assertEquals("未找到",p.count());
                p.tabs.getSelectionModel().selectFirst();
                assertTrue(p.viewer.format().isManaged());
                p.key(KeyCode.ESCAPE,false);
                assertFalse(p.viewer.searchBar().isVisible());
                assertEquals("",p.filter().getText());
                p.viewer.find();
                p.filter().setText("aa");
                p.viewer.display(json("{}"),false);
                assertEquals("",p.count());
                assertTrue(p.filter().getText().isEmpty());
                assertFalse(p.viewer.searchBar().isManaged());
                return null;
            });
        } finally { call(() -> { p.finalizeOnFx(); return null; }); }
    }

    @Test void syntaxViewPreservesEscapesAndNumericSpellingAndIsDiscardedForStaleData() throws Exception {
        call(() -> {
            var p = new Panel();
            try {
                String text = "{\"field\\\"name\":\"hello\\\"世界\",\"amount\":-1.20e-10,\"result\":[true,null]}";
                p.viewer.display(json(text),false);
                p.viewer.format().fire();
                assertFalse(p.raw.isManaged());
                var code = (CodeArea)p.lookup("#api-json-code");
                assertEquals(JsonMessage.format(text,true),code.getText());
                assertTrue(code.getStyleOfChar(code.getText().indexOf("name")).contains("json-key"));
                assertTrue(code.getStyleOfChar(code.getText().indexOf("世界")).contains("json-string"));
                assertTrue(code.getStyleOfChar(code.getText().indexOf("-10")).contains("json-number"));
                assertTrue(code.getStyleOfChar(code.getText().indexOf("true")).contains("json-literal"));
                p.viewer.find();
                p.filter().setText("世界");
                assertEquals("世界",p.viewer.selectedBody());
                p.key(KeyCode.ESCAPE,false);
                p.viewer.original();
                assertEquals("",code.getText());
                assertTrue(p.raw.isManaged());
                assertEquals(text,p.raw.getText());
                p.viewer.format().fire();
                p.viewer.display(json(text),true);
                assertNull(p.lookup("#api-json-code"));
                assertTrue(p.raw.getText().isEmpty());
                assertTrue(p.viewer.format().isDisabled());
                return null;
            } finally { p.finalizeOnFx(); }
        });
    }

    @Test void bigViewsAvoidStyledParagraphsAndIncompleteOrOversizedResultsStayRaw() throws Exception {
        call(() -> {
            var p = new Panel();
            try {
                String lines = "["+"1,".repeat(1100)+"2]";
                p.viewer.display(json(lines),false);
                p.viewer.format().fire();
                assertNull(p.lookup("#api-json-code"));
                TextArea plain = (TextArea)p.lookup("#api-json-plain");
                assertFalse(plain.isEditable());
                assertEquals(JsonMessage.format(lines,true),plain.getText());
                p.viewer.find();
                p.filter().setText("2");
                assertEquals("2",p.viewer.selectedBody());
                p.viewer.original();
                assertEquals(lines,p.raw.getText());
                assertTrue(plain.getText().isEmpty());
                for (var state : new State[]{State.LIMIT,State.INVALID_JSON,State.ENCODING,State.FORMAT}) {
                    p.viewer.display(response("{}",state,2),false);
                    assertTrue(p.viewer.format().isDisabled());
                    assertEquals("{}",p.raw.getText());
                }
                p.viewer.display(response("partial"+JsonMessage.PREVIEW_SUFFIX,State.RESPONSE,
                        JsonMessage.DISPLAY_BYTES+1),false);
                assertTrue(p.viewer.format().isDisabled());
                p.viewer.find();
                assertFalse(p.lookup("#api-response-pointer").isManaged());
                p.raw.selectAll();
                assertThrows(IllegalArgumentException.class,p.viewer::selectedBody);
                p.raw.selectRange(0,7);
                assertEquals("partial",p.viewer.selectedBody());
                return null;
            } finally { p.finalizeOnFx(); }
        });
    }
}
