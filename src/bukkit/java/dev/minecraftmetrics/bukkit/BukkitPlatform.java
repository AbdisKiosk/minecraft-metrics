package dev.minecraftmetrics.bukkit;

import dev.minecraftmetrics.Config;
import dev.minecraftmetrics.MetricSource;
import dev.minecraftmetrics.NettyLoops;
import dev.minecraftmetrics.Platform;
import org.bukkit.Server;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitWorker;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

final class BukkitPlatform implements Platform {

    private static final File SERVER_LOG = new File("logs", "latest.log");

    private final Plugin plugin;
    private final Server server;
    SlowTicks slowTicks; // null = off

    BukkitPlatform(Plugin plugin) {
        this.plugin = plugin;
        this.server = plugin.getServer();
    }

    @Override
    public String id() {
        return "bukkit";
    }

    @Override
    public String minecraftVersion() {
        return server.getBukkitVersion();
    }

    @Override
    public String serverVersion() {
        return server.getVersion();
    }

    @Override
    public int port() {
        return server.getPort();
    }

    @Override
    public Logger logger() {
        return plugin.getLogger();
    }

    @Override
    public File dataFolder() {
        return plugin.getDataFolder();
    }

    @Override
    public File serverLog() {
        return SERVER_LOG;
    }

    @Override
    public boolean appendsToServerLog() {
        return false;
    }

    @Override
    public boolean hasMainThread() {
        return true;
    }

    /**
     * MinecraftServer has a "server connection" object holding a list with the open server sockets, whose names differ
     * per version, so they are found by their types instead.
     */
    @Override
    public NettyLoops findNettyLoops() {
        try {
            ClassLoader loader = server.getClass().getClassLoader();
            Class<?> futureType = Class.forName("io.netty.channel.ChannelFuture", false, loader);
            Object minecraftServer = server.getClass().getMethod("getServer").invoke(server);
            for (Object candidate : NettyLoops.fieldValues(minecraftServer,
                    type -> type.getName().startsWith("net.minecraft."))) {
                for (Object list : NettyLoops.fieldValues(candidate, type -> type.getName().startsWith("java.util."))) {
                    if (!(list instanceof List) || ((List<?>) list).isEmpty()) {
                        continue;
                    }
                    Object future = ((List<?>) list).get(0);
                    if (futureType.isInstance(future)) {
                        Object channel = futureType.getMethod("channel").invoke(future);
                        Object loop = Class.forName("io.netty.channel.Channel", false, loader)
                                .getMethod("eventLoop").invoke(channel);
                        Object group = Class.forName("io.netty.channel.EventLoop", false, loader)
                                .getMethod("parent").invoke(loop);
                        return NettyLoops.of(Collections.singletonList(group));
                    }
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // reported as unavailable by the caller
        } catch (RuntimeException ignored) {
            // e.g. the list changed at the same moment
        }
        return null;
    }

    @Override
    public Map<String, ClassLoader> plugins() {
        Map<String, ClassLoader> loaders = new LinkedHashMap<String, ClassLoader>();
        for (Plugin other : server.getPluginManager().getPlugins()) {
            loaders.put(other.getName(), other.getClass().getClassLoader());
        }
        return loaders;
    }

    @Override
    public List<String> runningTasks() {
        List<String> tasks = new ArrayList<String>();
        for (BukkitWorker worker : server.getScheduler().getActiveWorkers()) {
            tasks.add(worker.getOwner().getName() + ", task " + worker.getTaskId() + ", thread \""
                    + worker.getThread().getName() + '"');
        }
        return tasks;
    }

    @Override
    public List<MetricSource> metrics(Config config, int intervalSeconds) {
        ServerMetrics metrics = new ServerMetrics(config.getBoolean("entity-types", true), intervalSeconds);
        if (!metrics.hasTickTimes()) {
            logger().warning("This server does not expose tick durations, sending TPS only");
        }
        EventMetrics events = new EventMetrics();
        server.getPluginManager().registerEvents(events, plugin);
        server.getScheduler().scheduleSyncRepeatingTask(plugin, metrics, 1L, 1L);
        List<MetricSource> sources = new ArrayList<MetricSource>(Arrays.asList(metrics, events.counts));
        if (slowTicks != null) {
            sources.add(slowTicks);
        }
        return sources;
    }
}
