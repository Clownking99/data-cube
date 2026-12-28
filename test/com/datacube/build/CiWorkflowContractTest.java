package com.datacube.build;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CiWorkflowContractTest {

    @Test
    void verificationWorkflowGatesPullRequestsMainWindowsLinuxAndRedis() throws IOException {
        String workflow = workflow("verify.yml");

        assertAll(
                () -> assertTrue(workflow.contains("pull_request:")),
                () -> assertTrue(workflow.contains("branches: [main]")),
                () -> assertTrue(workflow.contains("workflow_call:")),
                () -> assertTrue(workflow.contains("ubuntu-latest")),
                () -> assertTrue(workflow.contains("windows-latest")),
                () -> assertTrue(workflow.contains("actions/setup-java@v5")),
                () -> assertTrue(workflow.contains("java-version: '25'")),
                () -> assertTrue(workflow.contains("gradle/actions/setup-gradle@v6")),
                () -> assertTrue(workflow.contains("gradle/actions/wrapper-validation@v6")),
                () -> assertTrue(workflow.contains("clean :buildSrc:test test"),
                        "verification must run icon-generator tests as well as application tests"),
                () -> assertTrue(workflow.contains("RedisLiveIntegrationTest")),
                () -> assertTrue(workflow.contains("redis:7.4-alpine")),
                () -> assertTrue(workflow.contains("scripts/verification/Test-ReleaseDefender.ps1")),
                () -> assertTrue(workflow.contains("jlink"))
        );
    }

    @Test
    void finalWindowsFilesMustPassDefenderBeforeTagOrPublication() throws IOException {
        String release = workflow("release.yml");
        int zip = release.indexOf("Compress-Archive");
        int setup = release.indexOf("Copy-Item");
        int scan = release.indexOf("- name: Scan release files with Microsoft Defender");
        int tag = release.indexOf("- name: Create tag");
        int publish = release.indexOf("- name: Publish release");
        int recheck = release.indexOf("Assert-ReleaseDigests");
        assertTrue(zip >= 0 && setup >= 0 && scan > Math.max(zip, setup) && tag > scan
                && tag < release.indexOf("git tag -a") && publish > tag && recheck > publish
                && recheck < release.indexOf("gh release "));
        String gate = release.substring(scan, tag);
        assertAll(
                () -> assertTrue(gate.contains("id: defender")),
                () -> assertTrue(gate.contains("Invoke-ReleaseDefender -Tag")),
                () -> assertTrue(gate.contains("timeout-minutes:")),
                () -> assertFalse(gate.contains("continue-on-error")),
                () -> assertFalse(gate.contains("if:")),
                () -> assertTrue(release.contains("dry_run:")),
                () -> assertTrue(release.contains("steps.defender.outputs.setup")),
                () -> assertTrue(release.contains("steps.defender.outputs.portable"))
        );
        for (int step : new int[] {tag, publish}) {
            String condition = release.substring(step).lines().skip(1).findFirst().orElseThrow().trim();
            assertTrue(condition.startsWith("if: ${{ !inputs.dry_run && steps.defender.outcome == 'success'"));
            assertFalse(condition.contains("||"));
        }
    }

    @Test
    void releaseWaitsForVerificationAndRetestsBeforePackaging() throws IOException {
        String workflow = workflow("release.yml");

        assertAll(
                () -> assertTrue(workflow.contains("uses: ./.github/workflows/verify.yml")),
                () -> assertTrue(workflow.contains("needs: verify")),
                () -> assertTrue(workflow.contains("actions/checkout@v6")),
                () -> assertTrue(workflow.contains("actions/setup-java@v5")),
                () -> assertTrue(workflow.contains("gradle/actions/setup-gradle@v6")),
                () -> assertTrue(workflow.contains("clean :buildSrc:test test"),
                        "release must gate packaging on icon-generator and application tests"),
                () -> assertTrue(workflow.contains("jpackageImage")),
                () -> assertTrue(workflow.contains("jpackage -PinstallerType=exe")),
                () -> assertTrue(workflow.contains("gh release"))
        );
    }

    @Test
    void manualReleaseHandlesRepositoryWithoutExistingVersionTag() throws IOException {
        String workflow = workflow("release.yml");

        assertAll(
                () -> assertTrue(workflow.contains("head -1 || true")),
                () -> assertTrue(workflow.contains("NEXT=\"v3.0.0\""))
        );
    }

    private static String workflow(String name) throws IOException {
        Path path = Path.of(System.getProperty("user.dir"), ".github", "workflows", name);
        assertTrue(Files.exists(path), "missing workflow: " + path);
        return Files.readString(path);
    }
}
