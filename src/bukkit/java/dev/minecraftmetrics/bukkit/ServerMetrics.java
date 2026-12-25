package dev.minecraftmetrics.bukkit;

import dev.minecraftmetrics.Histogram;
import dev.minecraftmetrics.MetricBatch;
import dev.minecraftmetrics.MetricSource;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Minecraft metrics. Bukkit may only be used on the main thread, so {@link #run} (called every tick) takes samples
 * there and {@link #collect} hands the latest sample to the exporter thread.
 */
final class ServerMetrics implements Runnable, MetricSource {

    private static final class WorldSample {
        String name;
        int players;
        int chunks;
        int tileEntities = -1;
        final Map<String, Integer> entities = new HashMap<String, Integer>();
    }

    private static final class Sample {
        int players;
        int maxPlayers;
        int plugins;
        int pingCount;
        long pingSum;
        int pingMax;
        final List<WorldSample> worlds = new ArrayList<WorldSample>();
    }

    private final boolean entityTypes;
    private final int samplePeriodTicks;
    private final TickTimes tickTimes;
    private final Method chunkCount = method(World.class, "getChunkCount"); // Paper
    private final Method tileEntityCount = method(World.class, "getTileEntityCount"); // Paper
    private final Method pingMethod = method(Player.class, "getPing"); // 1.17+
    private final Histogram tickDuration = new Histogram(
            0.001, 0.0025, 0.005, 0.01, 0.015, 0.02, 0.03, 0.04, 0.05, 0.075, 0.1, 0.25, 0.5, 1, 2.5, 5, 10);

    private long[] previousTickTimes = new long[TickTimes.WINDOW];
    private volatile long ticks;
    private volatile long lastTickNanos = System.nanoTime();
    private volatile Sample sample;

    // Exporter thread only.
    private long previousTicks;
    private long previousNanos = System.nanoTime();

    ServerMetrics(boolean entityTypes, int intervalSeconds) {
        this.entityTypes = entityTypes;
        this.samplePeriodTicks = intervalSeconds * 20;
        this.tickTimes = TickTimes.find(Bukkit.getServer());
    }

    boolean hasTickTimes() {
        return tickTimes != null;
    }

    @Override
    public void run() {
        long tick = ticks + 1;
        ticks = tick;
        lastTickNanos = System.nanoTime();
        // The buffer holds exactly WINDOW ticks, so reading it this often counts every tick once.
        if (tickTimes != null && tick % TickTimes.WINDOW == 0) {
            recordTickTimes();
        }
        if (tick % samplePeriodTicks == 1) {
            sample = takeSample();
        }
    }

    private void recordTickTimes() {
        try {
            long[] nanos = tickTimes.read().clone();
            for (int i = 0; i < nanos.length; i++) {
                // Unchanged = no new tick there: 1.21.2+ pauses an empty server but keeps running the scheduler.
                if (nanos[i] != previousTickTimes[i]) {
                    tickDuration.record(nanos[i] / 1e9);
                }
            }
            previousTickTimes = nanos;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Could not read tick times", e);
        }
    }

    private Sample takeSample() {
        Sample s = new Sample();
        s.maxPlayers = Bukkit.getMaxPlayers();
        s.plugins = Bukkit.getPluginManager().getPlugins().length;
        for (Player player : Bukkit.getOnlinePlayers()) {
            s.players++;
            int ping = ping(player);
            if (ping >= 0) {
                s.pingCount++;
                s.pingSum += ping;
                s.pingMax = Math.max(s.pingMax, ping);
            }
        }
        for (World world : Bukkit.getWorlds()) {
            WorldSample w = new WorldSample();
            w.name = world.getName();
            w.players = world.getPlayers().size();
            Integer chunks = callInt(chunkCount, world);
            w.chunks = chunks != null ? chunks : world.getLoadedChunks().length;
            Integer tiles = callInt(tileEntityCount, world);
            w.tileEntities = tiles != null ? tiles : -1;
            for (Entity entity : world.getEntities()) {
                String type = entityTypes ? entity.getType().name() : "";
                Integer n = w.entities.get(type);
                w.entities.put(type, n == null ? 1 : n + 1);
            }
            s.worlds.add(w);
        }
        return s;
    }

    /** @return -1 if unknown */
    private int ping(Player player) {
        Integer ping = callInt(pingMethod, player);
        if (ping != null) {
            return ping;
        }
        try { // before 1.17 it is only a field of the internal player object
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            return handle.getClass().getField("ping").getInt(handle);
        } catch (ReflectiveOperationException e) {
            return -1;
        }
    }

    @Override
    public void collect(MetricBatch out) {
        long now = System.nanoTime();
        long tickCount = ticks;
        out.counter("minecraft.ticks", "{tick}", tickCount);
        out.gauge("minecraft.tps", "", (tickCount - previousTicks) * 1e9 / (now - previousNanos));
        previousTicks = tickCount;
        previousNanos = now;
        // Keeps growing while the main thread hangs, which no main-thread metric could show.
        out.gauge("minecraft.time_since_last_tick", "s", Math.max(0, now - lastTickNanos) / 1e9);
        if (tickTimes != null) {
            out.histogram("minecraft.tick.duration", "s", tickDuration.snapshot());
        }

        Sample s = sample;
        if (s == null) {
            return;
        }
        out.gauge("minecraft.players.online", "{player}", s.players);
        out.gauge("minecraft.players.max", "{player}", s.maxPlayers);
        out.gauge("minecraft.plugins", "{plugin}", s.plugins);
        if (s.pingCount > 0) {
            out.gauge("minecraft.player.ping.average", "ms", (double) s.pingSum / s.pingCount);
            out.gauge("minecraft.player.ping.max", "ms", s.pingMax);
        }
        for (WorldSample w : s.worlds) {
            out.gauge("minecraft.world.players", "{player}", w.players, "world", w.name);
            out.gauge("minecraft.world.chunks", "{chunk}", w.chunks, "world", w.name);
            if (w.tileEntities >= 0) {
                out.gauge("minecraft.world.tile_entities", "{entity}", w.tileEntities, "world", w.name);
            }
            for (Map.Entry<String, Integer> e : w.entities.entrySet()) {
                if (entityTypes) {
                    out.gauge("minecraft.world.entities", "{entity}", e.getValue(), "world", w.name, "type", e.getKey());
                } else {
                    out.gauge("minecraft.world.entities", "{entity}", e.getValue(), "world", w.name);
                }
            }
        }
    }

    private static Method method(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static Integer callInt(Method method, Object target) {
        if (method == null) {
            return null;
        }
        try {
            return ((Number) method.invoke(target)).intValue();
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }
}
