package com.datacube.httpdebug.workspace;

import com.datacube.httpdebug.protocol.JsonMessage;
import com.datacube.httpdebug.tools.DataCheck;
import com.datacube.spi.model.ConnConfig;
import com.datacube.spi.model.DbType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LookupTemplateTest {
    private static final DataCheck.Lookup PLAN = new DataCheck.Lookup("public","receipts","id","status",DataCheck.Kind.TEXT);
    private final ServiceBinding service = new ServiceBinding("示例现场",ServiceBinding.Environment.TEST,"供应网关",
            "https://example.invalid","","","","db-id","");
    private final ApiWorkspace.Registration binding = new ApiWorkspace.Registration(service,UUID.randomUUID(),Set.of());

    private static ConnConfig target(DbType type, String host, String username) {
        return new ConnConfig("db-id","示例数据库",type,host,1531,"private-db",username,"never-save-secret",Map.of("environment","TEST"));
    }

    @ParameterizedTest @EnumSource(value=DbType.class,names={"POSTGRESQL","ORACLE"})
    void onlyIdentifiersAndLocalScopeSurviveAndChangesRequireManualReview(DbType type) {
        var config = target(type,"target.invalid","private-account");
        String text = LookupTemplate.write(binding,config,PLAN);
        assertEquals(PLAN,LookupTemplate.read(text,binding,config));
        for (String hidden : new String[]{"示例现场","示例数据库","private-db","private-account","target.invalid",
                "never-save-secret","example.invalid","db-id","SELECT","供应网关"}) assertFalse(text.contains(hidden),hidden);
        assertEquals(PLAN,LookupTemplate.read(text,binding,config.withEncryptedPassword("rotated")));
        assertThrows(IllegalArgumentException.class,() -> LookupTemplate.read(text,binding,target(type,"changed.invalid","private-account")));
        assertThrows(IllegalArgumentException.class,() -> LookupTemplate.read(text,binding,target(type,"target.invalid","other")));
        var rebound = new ApiWorkspace.Registration(service,UUID.randomUUID(),Set.of());
        assertThrows(IllegalArgumentException.class,() -> LookupTemplate.read(text,rebound,config));
        for (var invalid : new String[]{text.replace("receipts","x; update y"),text.replace("TEXT","FLOAT"),
                text.replace("datacube-lookup/1","other"),text+"{}",text.repeat(50),
                ((tools.jackson.databind.node.ObjectNode)JsonMessage.parse(text)).put("value","FIXED").toString()}) {
            assertThrows(IllegalArgumentException.class,() -> LookupTemplate.read(invalid,binding,config));
        }
    }

    @Test void invalidParametersAreRejectedBeforeAReadCanBeApproved() {
        assertThrows(IllegalArgumentException.class,() -> DataCheck.validateValue(null,"key*"));
        assertThrows(IllegalArgumentException.class,() -> DataCheck.validateValue(PLAN,"value\nother"));
        var numeric = new DataCheck.Lookup("a","b","c","d",DataCheck.Kind.NUMBER);
        assertThrows(IllegalArgumentException.class,() -> DataCheck.validateValue(numeric,"1e3"));
        assertDoesNotThrow(() -> DataCheck.validateValue(numeric,"123.00"));
    }
}
