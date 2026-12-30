package com.datacube.httpdebug.runtime;

import com.datacube.httpdebug.protocol.JsonMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.ZipFile;

/**
 * Optional offline compatibility check for a linked desktop. The input is a fixed, public
 * JSON-Schema-Test-Suite archive. Read fixtures in place without extracting or executing them.
 */
public final class ApiSchemaSuiteProbe {
    private static final String REVISION="5010d028b8ad1ae1cce4ee85e495730cd38f374a";
    private static final String SHA256="e9014ab4c08b53cea54de8035c6d361cd368776f9d1f4f73be8d06b59ffc4e56";
    private static final String PREFIX="JSON-Schema-Test-Suite-"+REVISION+"/validation/tests/";

    public static void main(String[] args) throws Exception {
        if (args.length!=1) throw new IllegalArgumentException("Expected the pinned test suite ZIP");
        var path=Path.of(args[0]);
        if (!Files.isRegularFile(path) || Files.size(path)>(8L<<20)) throw new IllegalArgumentException("Unexpected archive");
        var digest=MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
        if (!SHA256.equals(HexFormat.of().formatHex(digest))) throw new IllegalArgumentException("Test suite ZIP hash mismatch");

        try (var archive=new ZipFile(path.toFile())) {
            check(archive,7,1036,948);
            check(archive,2020,1402,1237);
        }
    }

    private static void check(ZipFile archive,int draft,int expected,int minimumMatches) throws Exception {
        int matched=0, unsupported=0, incorrect=0;
        for (var member:archive.stream().toList()) {
            String name=member.getName();
            if (!name.startsWith(PREFIX) || !name.substring(PREFIX.length()).matches("[A-Za-z0-9_-]+\\.json")) continue;
            if (member.getSize()<0 || member.getSize()>(2L<<20)) throw new IllegalArgumentException("Unexpected fixture size");
            JsonNode groups;
            try (var data=archive.getInputStream(member)) { groups=JsonMessage.JSON.readTree(data).get("tests"); }
            int index=0;
            for (var group:groups) {
                index++;
                if (!applies(group,draft)) continue;
                var schema=group.get("schema");
                if (draft==7 && schema instanceof ObjectNode object && !object.has("$schema")) {
                    object.put("$schema","http://json-schema.org/draft-07/schema#");
                }
                var tests=group.get("tests");
                JsonContract contract;
                try { contract=JsonContract.compile(schema.toString()); }
                catch (IllegalArgumentException refused) {
                    unsupported+=tests.size();
                    continue;
                }
                int item=0;
                for (var test:tests) {
                    item++;
                    var verdict=contract.validate(JsonMessage.parse(test.get("data").toString())).verdict();
                    var want=test.get("valid").asBoolean() ? ResponsePlan.Verdict.PASS : ResponsePlan.Verdict.FAIL;
                    if (verdict==want) matched++;
                    else {
                        incorrect++;
                        System.err.printf("Draft %d %s group %d item %d expected %s, got %s%n",
                                draft,name.substring(PREFIX.length()),index,item,want,verdict);
                    }
                }
            }
        }
        System.out.printf("Draft %d matched=%d unsupported=%d incorrect=%d%n",draft,matched,unsupported,incorrect);
        if (incorrect!=0 || matched<minimumMatches || matched+unsupported!=expected) {
            throw new AssertionError("Incorrect verdict or regression in coverage");
        }
    }

    // The fixture format uses inclusive ranges, with bare numbers specifying the lower bound.
    private static boolean applies(JsonNode group,int version) {
        for (var tag:group.path("tags")) if ("format-assertion".equals(tag.asString())) return false;
        if (!group.has("compatibility")) return true;
        var terms=group.get("compatibility").asString().split(",");
        for (int i=0;i<terms.length;i++) {
            String term=terms[i];
            if (term.startsWith("=")) {
                if (version==Integer.parseInt(term.substring(1))) return true;
            } else if (term.startsWith("<=")) {
                if (version<=Integer.parseInt(term.substring(2))) return true;
            } else {
                int start=Integer.parseInt(term);
                int end=i+1<terms.length && terms[i+1].startsWith("<=")
                        ? Integer.parseInt(terms[++i].substring(2)) : Integer.MAX_VALUE;
                if (start<=version && version<=end) return true;
            }
        }
        return false;
    }
}
