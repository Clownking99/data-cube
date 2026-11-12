package com.datacube.config;

import com.datacube.config.ProxySettings.Mode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AppSettingsProxyTest {

    @TempDir
    Path tempDir;

    private Path file() {
        return tempDir.resolve("settings.properties");
    }

    @Test
    void defaultsToDirectWhenAbsent() {
        AppSettings settings = new AppSettings(file());
        assertEquals(Mode.DIRECT, settings.getProxySettings().mode());
    }

    @Test
    void manualRoundTripsThroughDisk() {
        AppSettings settings = new AppSettings(file());
        settings.setProxySettings(ProxySettings.manual("127.0.0.1", 7890,
                List.of("*.internal.corp", "10.0.0.0/8", "<local>")));

        AppSettings reloaded = new AppSettings(file());
        ProxySettings p = reloaded.getProxySettings();
        assertEquals(Mode.MANUAL, p.mode());
        assertEquals("127.0.0.1", p.host());
        assertEquals(7890, p.port());
        assertEquals(List.of("*.internal.corp", "10.0.0.0/8", "<local>"), p.bypass());
    }

    @Test
    void systemRoundTrips() {
        AppSettings settings = new AppSettings(file());
        settings.setProxySettings(ProxySettings.system(List.of("localhost")));
        AppSettings reloaded = new AppSettings(file());
        assertEquals(Mode.SYSTEM, reloaded.getProxySettings().mode());
        assertEquals(List.of("localhost"), reloaded.getProxySettings().bypass());
    }

    @Test
    void unknownModeDegradesToDirect() throws Exception {
        Files.writeString(file(), "net.proxy.mode=BOGUS\n");
        AppSettings settings = new AppSettings(file());
        assertEquals(Mode.DIRECT, settings.getProxySettings().mode());
    }

    @Test
    void manualWithInvalidHostOrPortDegradesToDirect() throws Exception {
        Files.writeString(file(), "net.proxy.mode=MANUAL\nnet.proxy.host=http://bad\nnet.proxy.port=7890\n");
        assertEquals(Mode.DIRECT, new AppSettings(file()).getProxySettings().mode());

        Files.writeString(file(), "net.proxy.mode=MANUAL\nnet.proxy.host=127.0.0.1\nnet.proxy.port=0\n");
        assertEquals(Mode.DIRECT, new AppSettings(file()).getProxySettings().mode());
    }

    @Test
    void corruptFileDoesNotBlockStartup() throws Exception {
        Files.writeString(file(), "net.proxy.mode=MANUAL\nnet.proxy.port=notanumber\nnet.proxy.bypass=a.com\n");
        AppSettings settings = new AppSettings(file());
        assertEquals(Mode.DIRECT, settings.getProxySettings().mode());
        assertEquals(List.of("a.com"), settings.getProxySettings().bypass());
    }

    @Test
    void bypassAcceptsCommaSeparatorAndFiltersInvalid() throws Exception {
        Files.writeString(file(), "net.proxy.mode=DIRECT\nnet.proxy.bypass=a.com, b.com ,, \n");
        assertEquals(List.of("a.com", "b.com"), new AppSettings(file()).getProxySettings().bypass());
    }

    @Test
    void changeAutoPersists() throws Exception {
        AppSettings settings = new AppSettings(file());
        settings.setProxySettings(ProxySettings.manual("proxy.local", 3128, List.of()));
        assertTrue(Files.exists(file()));
        String content = Files.readString(file());
        assertTrue(content.contains("net.proxy.mode=MANUAL"));
        assertTrue(content.contains("net.proxy.host=proxy.local"));
        assertTrue(content.contains("net.proxy.port=3128"));
    }

    @Test
    void otherSettingsUnaffectedByProxyAddition() {
        AppSettings settings = new AppSettings(file());
        settings.setProxySettings(ProxySettings.manual("127.0.0.1", 7890, List.of()));
        settings.setMaxResultRows(500);
        AppSettings reloaded = new AppSettings(file());
        assertEquals(500, reloaded.getMaxResultRows());
        assertEquals(Mode.MANUAL, reloaded.getProxySettings().mode());
    }
}