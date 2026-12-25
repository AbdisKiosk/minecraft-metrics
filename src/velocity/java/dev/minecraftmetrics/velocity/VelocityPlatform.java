package dev.minecraftmetrics.velocity;

import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.minecraftmetrics.Config;
import dev.minecraftmetrics.MetricSource;
import dev.minecraftmetrics.NettyLoops;
import dev.minecraftmetrics.Platform;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

final class VelocityPlatform implements Platform {

    private final Object plugin;
    private final ProxyServer proxy;
    private final Logger logger;
    private final File dataFolder;

    VelocityPlatform(Object plugin, ProxyServer proxy, org.slf4j.Logger logger, File dataFolder) {
        this.plugin = plugin;
        this.proxy = proxy;
        this.logger = forwardTo(logger);
        this.dataFolder = dataFolder;
    }

    /** Velocity uses another logging library than the other platforms. */
    private static Logger forwardTo(org.slf4j.Logger target) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                int level = record.getLevel().intValue();
                if (level >= Level.SEVERE.intValue()) {
                    target.error(record.getMessage(), record.getThrown());
                } else if (level >= Level.WARNING.intValue()) {
                    target.warn(record.getMessage(), record.getThrown());
                } else {
                    target.info(record.getMessage(), record.getThrown());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }

    @Override
    public String id() {
        return "velocity";
    }

    @Override
    public String minecraftVersion() {
        return null;
    }

    @Override
    public String serverVersion() {
        return proxy.getVersion().getName() + ' ' + proxy.getVersion().getVersion();
    }

    @Override
    public int port() {
        return proxy.getBoundAddress().getPort();
    }

    @Override
    public Logger logger() {
        return logger;
    }

    @Override
    public File dataFolder() {
        return dataFolder;
    }

    @Override
    public File serverLog() {
        return new File("logs", "latest.log");
    }

    @Override
    public boolean appendsToServerLog() {
        return false;
    }

    @Override
    public boolean hasMainThread() {
        return false;
    }

    /** They are in Velocity's ConnectionManager. */
    @Override
    public NettyLoops findNettyLoops() {
        try {
            for (Object manager : NettyLoops.fieldValues(proxy,
                    type -> type.getName().startsWith("com.velocitypowered.proxy.network."))) {
                NettyLoops loops = NettyLoops.inFieldsOf(manager);
                if (loops != null) {
                    return loops;
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // reported by the caller
        }
        return null;
    }

    @Override
    public Map<String, ClassLoader> plugins() {
        Map<String, ClassLoader> loaders = new LinkedHashMap<>();
        for (PluginContainer other : proxy.getPluginManager().getPlugins()) {
            other.getInstance().ifPresent(instance -> loaders.put(
                    other.getDescription().getName().orElse(other.getDescription().getId()),
                    instance.getClass().getClassLoader()));
        }
        return loaders;
    }

    @Override
    public List<String> runningTasks() {
        return null;
    }

    @Override
    public List<MetricSource> metrics(Config config, int intervalSeconds) {
        VelocityMetrics metrics = new VelocityMetrics(config, proxy);
        proxy.getEventManager().register(plugin, metrics);
        return List.of(metrics);
    }
}
