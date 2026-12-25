package dev.minecraftmetrics;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ConfigTest {

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void createsTheDefaultFile() throws IOException {
        Config config = Config.load(new File(folder.getRoot(), "new"));
        assertEquals("minecraft", config.getString("service-name", ""));
        assertEquals("", config.section("metrics").getString("url", "x"));
        assertEquals(50, config.section("metrics").getInt("heap-classes.count", 0));
    }

    @Test
    public void readsValuesLikeBukkit() throws IOException {
        Files.write(new File(folder.getRoot(), "config.yml").toPath(),
                "instance: 12\nloki: false\nmetrics:\n  password: 34\n  interval-seconds: x\n  entity-types: 'no'\n".getBytes());
        Config config = Config.load(folder.getRoot());
        assertEquals("12", config.getString("instance", ""));
        assertNull(config.section("loki"));
        assertTrue(config.section("incidents").getBoolean("enabled", true));
        assertEquals("34", config.section("metrics").getString("password", ""));
        assertEquals(15, config.section("metrics").getInt("interval-seconds", 15));
        assertFalse(config.section("metrics").getBoolean("entity-types", false));
    }
}
