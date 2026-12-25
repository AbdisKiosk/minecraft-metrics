package dev.minecraftmetrics;

import org.yaml.snakeyaml.Yaml;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.Map;

/** The settings in config.yml. A value of the wrong type counts as missing, as in Bukkit. */
public final class Config {

    private final Map<?, ?> values;

    /** @param values nested maps */
    public Config(Map<?, ?> values) {
        this.values = values;
    }

    /** For platforms that do not read config.yml themselves. Creates it the first time. */
    public static Config load(File folder) throws IOException {
        File file = new File(folder, "config.yml");
        if (!file.exists()) {
            Files.createDirectories(folder.toPath());
            try (InputStream in = defaultFile().openStream()) {
                Files.copy(in, file.toPath());
            }
        }
        try (Reader in = new InputStreamReader(Files.newInputStream(file.toPath()), StandardCharsets.UTF_8)) {
            Object root = new Yaml().load(in);
            if (root != null && !(root instanceof Map)) {
                throw new IOException("it has no settings");
            }
            return new Config(root == null ? Collections.emptyMap() : (Map<?, ?>) root);
        } catch (RuntimeException e) { // YAMLException
            throw new IOException(e.getMessage(), e);
        }
    }

    private static URL defaultFile() {
        ClassLoader loader = Config.class.getClassLoader();
        // getResource would prefer a config.yml of the server itself.
        URL own = loader instanceof URLClassLoader ? ((URLClassLoader) loader).findResource("config.yml") : null;
        return own != null ? own : loader.getResource("config.yml");
    }

    /** @return the settings below this key, empty if there are none, or null if it is a single value such as "false" */
    public Config section(String key) {
        Object value = values.get(key);
        if (value == null) {
            return new Config(Collections.emptyMap());
        }
        return value instanceof Map ? new Config((Map<?, ?>) value) : null;
    }

    public String getString(String path, String fallback) {
        Object value = get(path);
        return value != null ? value.toString() : fallback;
    }

    public int getInt(String path, int fallback) {
        Object value = get(path);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    public boolean getBoolean(String path, boolean fallback) {
        Object value = get(path);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    private Object get(String path) {
        Object value = values;
        for (String key : path.split("\\.")) {
            value = value instanceof Map ? ((Map<?, ?>) value).get(key) : null;
        }
        return value;
    }
}
