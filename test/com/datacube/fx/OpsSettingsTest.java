package com.datacube.fx;

import com.datacube.config.AppSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.nio.file.Files;
import static org.junit.jupiter.api.Assertions.*;

class OpsSettingsTest {
    @TempDir Path dir;

    @Test void noStartupNetworkUntilExplicitOptInAndIntranetOverridesIt() throws Exception {
        var file = dir.resolve("a.properties");
        assertFalse(new AppSettings(file).startupUpdateEnabled());
        assertFalse(Files.exists(file));
        Files.writeString(file,"updates.checkOnStartup=bogus\n");
        var current = new AppSettings(file);
        assertFalse(current.startupUpdateEnabled());
        var old = System.getProperty("datacube.intranet");
        try {
            System.clearProperty("datacube.intranet");
            current.setStartupUpdateEnabled(true);
            assertTrue(new AppSettings(file).startupUpdateEnabled());
            System.setProperty("datacube.intranet","true");
            assertFalse(current.startupUpdateEnabled());
            assertFalse(new AppSettings(file).startupUpdateEnabled());
        } finally {
            if (old == null) System.clearProperty("datacube.intranet");
            else System.setProperty("datacube.intranet",old);
        }
    }
}
