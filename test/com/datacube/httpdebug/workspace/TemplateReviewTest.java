package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.RequestRecipe;
import com.datacube.httpdebug.protocol.SignatureRule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TemplateReviewTest {
    @TempDir Path dir;

    @Test void reviewExplainsTheExactOrderAndLocalImpactWithoutCopyingSitesOrPermissions() throws Exception {
        var book = new ApiWorkspace(dir.resolve("workspace.json"));
        var old = ApiTemplate.sample();
        var sibling = new ApiTemplate(old.group(),"另一个接口","4",old.risk(),"GET","/other",List.of(),
                List.of("x-TENANT-id"),"",RequestRecipe.Auth.NONE,"",SignatureRule.none(),RequestRecipe.ResponseRule.NONE);
        book.add(sibling);
        var registration = book.register(new ServiceBinding("生产客户",ServiceBinding.Environment.PRODUCTION,
                "供应服务","https://private.invalid","","","","",""),null);
        var active = book.allowQuery(registration,old,true);
        var signing = new SignatureRule(SignatureRule.Algorithm.HMAC_SHA256,
                List.of("path","method","header:X-Site-Id","timestamp","nonce","body-sha256"),
                SignatureRule.Unit.MILLIS,SignatureRule.Separator.CRLF,SignatureRule.Output.BASE64,
                SignatureRule.KeyFormat.HEX,"X-Time","X-Nonce","X-Api-Sign");
        var next = new ApiTemplate(old.group(),old.name(),"2.2",old.risk(),"POST","/next",
                List.of("arg","arg"),List.of("X-Site-Id"),"{\"orderNo\":\"INTEGER\"}",
                RequestRecipe.Auth.CUSTOM,"X-Access-Token",signing,new RequestRecipe.ResponseRule("/error","0"));
        var state = book.snapshot();
        String summary = TemplateReview.describe(state,old,next);
        for (var field : List.of("v2.1 → v2.2","/next","签名项 #1   method  →  path","签名项 #2   path  →  method",
                "SECONDS  →  MILLIS","LF  →  CRLF","HEX  →  BASE64","UTF8  →  HEX","X-Time","X-Api-Sign",
                "/orderNo TEXT","/orderNo INTEGER","Query #2","X-Access-Token","/error","合成输入","合成输出",
                "对照版本  1 个现场已核准","当前版本  0 个现场已核准","另一个接口")) {
            assertTrue(summary.contains(field),field+" in "+summary);
        }
        assertFalse(summary.contains("生产客户"));
        assertFalse(summary.contains("private.invalid"));
        assertFalse(TemplateFile.write(next).contains("另一个接口"));
        assertThrows(IllegalArgumentException.class,() -> TemplateReview.describe(state,sibling,next));
        book.addReviewed(next,state);
        assertTrue(book.isCurrent(active));
        assertTrue(active.permits(old));
        assertFalse(active.permits(next));
        assertEquals(3,book.snapshot().templates().size());
    }

    @Test void staleReviewsCannotWriteAfterTheRegistryChangedOrWasReloaded() throws IOException {
        var book = new ApiWorkspace(dir.resolve("reg.json"));
        var before = book.snapshot();
        book.reload();
        var old = ApiTemplate.sample();
        var copy = new ApiTemplate(old.group(),old.name(),"3",old.risk(),old.method(),old.path(),old.queryNames(),
                old.headerNames(),old.bodySchema(),old.auth(),old.authName(),old.signing(),old.response());
        assertThrows(IllegalArgumentException.class,() -> book.addReviewed(copy,before));
        assertEquals(List.of(old),book.snapshot().templates());
        assertTrue(TemplateReview.describe(book.snapshot(),old,copy).contains("协议内容无变化"));
        assertTrue(TemplateReview.describe(book.snapshot(),null,copy).contains("新增接口"));
    }
}
