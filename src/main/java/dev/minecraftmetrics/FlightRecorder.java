package dev.minecraftmetrics;

import javax.management.JMException;
import javax.management.ObjectName;
import java.io.File;
import java.lang.management.ManagementFactory;

/** Java's built-in "black box": always keeps the last minutes, and writes them to a file when asked. Java 11+. */
final class FlightRecorder {

    private static final String NAME = "MinecraftMetrics";

    private FlightRecorder() {
    }

    static void start() throws JMException {
        command("jfrStart", "name=" + NAME, "settings=default", "maxage=5m", "maxsize=40m");
    }

    static void dump(File file) throws JMException {
        command("jfrDump", "name=" + NAME, "filename=\"" + file.getAbsolutePath() + '"');
    }

    static void stop() throws JMException {
        command("jfrStop", "name=" + NAME);
    }

    private static void command(String name, String... arguments) throws JMException {
        ManagementFactory.getPlatformMBeanServer().invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"),
                name, new Object[]{arguments}, new String[]{String[].class.getName()});
    }
}
