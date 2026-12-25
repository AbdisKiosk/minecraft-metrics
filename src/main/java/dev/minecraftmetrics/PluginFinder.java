package dev.minecraftmetrics;

import java.net.URLClassLoader;
import java.util.HashMap;
import java.util.Map;

/** Tells which plugin code belongs to. */
public final class PluginFinder {

    private final Platform platform;

    public PluginFinder(Platform platform) {
        this.platform = platform;
    }

    /** @return the plugin whose code is nearest to the top of the stack, or null */
    String find(StackTraceElement[] stack) {
        return find(stack, new HashMap<String, String>());
    }

    /** @param known the results so far by class name, as looking in every jar is slow */
    public String find(StackTraceElement[] stack, Map<String, String> known) {
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (!known.containsKey(name)) {
                known.put(name, find(name));
            }
            if (known.get(name) != null) {
                return known.get(name);
            }
        }
        return null;
    }

    private String find(String className) {
        String resource = className.replace('.', '/') + ".class";
        for (Map.Entry<String, ClassLoader> plugin : platform.plugins().entrySet()) {
            ClassLoader loader = plugin.getValue();
            if (loader instanceof URLClassLoader && ((URLClassLoader) loader).findResource(resource) != null) {
                return plugin.getKey();
            }
        }
        return null;
    }
}
