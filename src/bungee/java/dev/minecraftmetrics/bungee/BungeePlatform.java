package dev.minecraftmetrics.bungee;

import dev.minecraftmetrics.Config;
import dev.minecraftmetrics.MetricSource;
import dev.minecraftmetrics.NettyLoops;
import dev.minecraftmetrics.Platform;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.config.ListenerInfo;
import net.md_5.bungee.api.plugin.Plugin;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

final class BungeePlatform implements Platform {

    private final Plugin plugin;
    private final ProxyServer proxy;
    private final File serverLog;

    BungeePlatform(Plugin plugin) {
        this.plugin = plugin;
        this.proxy = plugin.getProxy();
        // Waterfall and its forks log like Minecraft. BungeeCord itself writes proxy.log.0 and moves it to .1 when full.
        File waterfall = new File("logs", "latest.log");
        File bungee = new File("proxy.log.0");
        this.serverLog = bungee.lastModified() > waterfall.lastModified() ? bungee : waterfall;
    }

    @Override
    public String id() {
        return "bungeecord";
    }

    @Override
    public String minecraftVersion() {
        return null;
    }

    @Override
    public String serverVersion() {
        return proxy.getName() + ' ' + proxy.getVersion();
    }

    @Override
    public int port() {
        for (ListenerInfo listener : proxy.getConfig().getListeners()) {
            SocketAddress address = listener.getSocketAddress();
            if (address instanceof InetSocketAddress) {
                return ((InetSocketAddress) address).getPort();
            }
        }
        return 0;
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
        return serverLog;
    }

    @Override
    public boolean appendsToServerLog() {
        return serverLog.getName().startsWith("proxy.log");
    }

    @Override
    public boolean hasMainThread() {
        return false;
    }

    @Override
    public NettyLoops findNettyLoops() {
        try {
            return NettyLoops.inFieldsOf(proxy);
        } catch (ReflectiveOperationException e) {
            return null; // reported by the caller
        }
    }

    @Override
    public Map<String, ClassLoader> plugins() {
        Map<String, ClassLoader> loaders = new LinkedHashMap<String, ClassLoader>();
        for (Plugin other : proxy.getPluginManager().getPlugins()) {
            loaders.put(other.getDescription().getName(), other.getClass().getClassLoader());
        }
        return loaders;
    }

    @Override
    public List<String> runningTasks() {
        return null;
    }

    @Override
    public List<MetricSource> metrics(Config config, int intervalSeconds) {
        BungeeMetrics metrics = new BungeeMetrics(config, proxy);
        proxy.getPluginManager().registerListener(plugin, metrics);
        return Collections.<MetricSource>singletonList(metrics);
    }
}
