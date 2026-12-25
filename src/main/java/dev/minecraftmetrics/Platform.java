package dev.minecraftmetrics;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Everything the rest of the plugin needs to know about the software it runs in.
 *
 * Only the implementations, in their own source sets, may use classes of that software. All methods except
 * {@link #metrics} may be called from any thread.
 */
public interface Platform {

    /** "bukkit", "bungeecord" or "velocity", sent as minecraft_platform. */
    String id();

    /** @return the Minecraft version, or null on proxies, as those support many at once */
    String minecraftVersion();

    /** Name and version of the server software. */
    String serverVersion();

    int port();

    Logger logger();

    File dataFolder();

    /** The file that the console is logged to. */
    File serverLog();

    /** Whether the server log goes on after a restart. Otherwise the server starts a new one and packs the old one. */
    boolean appendsToServerLog();

    /** Whether {@link Agent#tick} is called. Proxies have no main thread. */
    boolean hasMainThread();

    /** Asked again until it is found, as some servers open their port long after loading plugins. @return null if not found */
    NettyLoops findNettyLoops();

    /** The loaded plugins by name, with the class loader of each. */
    Map<String, ClassLoader> plugins();

    /** One line per plugin task that is running now, or null if this platform cannot tell. */
    List<String> runningTasks();

    /** Called once while starting, if metrics are on. */
    List<MetricSource> metrics(Config config, int intervalSeconds);
}
