package dev.minecraftmetrics;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** What all proxies send: players, and the state of each server behind the proxy. */
public abstract class ProxyMetrics implements MetricSource {

    private static final long PING_TIMEOUT = 10_000_000_000L;

    private static final class Counts {
        final AtomicLong connects = new AtomicLong();
        final AtomicLong failures = new AtomicLong();
        final AtomicLong kicks = new AtomicLong();
    }

    private static final class Ping {
        final long sent = System.nanoTime();
        volatile Boolean up; // null until answered. Written last
        volatile double millis;
    }

    public final EventCounts events = new EventCounts();
    private final boolean pingBackends;
    private final Map<String, Counts> counts = new ConcurrentHashMap<String, Counts>();

    // Exporter thread only.
    private final Map<String, Ping> running = new HashMap<String, Ping>();
    private final Map<String, Ping> finished = new HashMap<String, Ping>();

    protected ProxyMetrics(Config config) {
        this.pingBackends = config.getBoolean("backend-ping", true);
    }

    protected abstract int maxPlayers();

    protected abstract int plugins();

    /** One number for each player that is online, negative if not known yet. */
    protected abstract Collection<Integer> playerPings();

    /** The number of players on each registered backend. */
    protected abstract Map<String, Integer> backends();

    /** Requests the server list entry of a backend. The callback, on any thread, gets whether it answered. */
    protected abstract void ping(String backend, Consumer<Boolean> callback);

    public final void connected(String backend) {
        counts(backend).connects.incrementAndGet();
    }

    public final void connectFailed(String backend) {
        counts(backend).failures.incrementAndGet();
    }

    public final void kicked(String backend) {
        counts(backend).kicks.incrementAndGet();
    }

    private Counts counts(String backend) {
        return counts.computeIfAbsent(backend, name -> new Counts());
    }

    @Override
    public void collect(MetricBatch out) {
        int players = 0;
        int known = 0;
        long sum = 0;
        int max = 0;
        for (int ping : playerPings()) {
            players++;
            if (ping >= 0) {
                known++;
                sum += ping;
                max = Math.max(max, ping);
            }
        }
        out.gauge("minecraft.players.online", "{player}", players);
        out.gauge("minecraft.players.max", "{player}", maxPlayers());
        out.gauge("minecraft.plugins", "{plugin}", plugins());
        if (known > 0) {
            out.gauge("minecraft.player.ping.average", "ms", (double) sum / known);
            out.gauge("minecraft.player.ping.max", "ms", max);
        }
        events.collect(out);

        // Only registered ones: networks that create servers on demand would otherwise pile up time series.
        Map<String, Integer> backends = backends();
        counts.keySet().retainAll(backends.keySet());
        running.keySet().retainAll(backends.keySet());
        finished.keySet().retainAll(backends.keySet());
        for (Map.Entry<String, Integer> backend : backends.entrySet()) {
            String name = backend.getKey();
            Counts c = counts(name);
            out.gauge("minecraft.backend.players", "{player}", backend.getValue(), "backend", name);
            out.counter("minecraft.backend.connects", "", c.connects.get(), "backend", name);
            out.counter("minecraft.backend.connect_failures", "", c.failures.get(), "backend", name);
            out.counter("minecraft.backend.kicks", "", c.kicks.get(), "backend", name);
            if (pingBackends) {
                collectPing(out, name);
            }
        }
    }

    /** Sends the answer to the ping of the previous push, and starts the next, so nothing here has to wait. */
    private void collectPing(MetricBatch out, String backend) {
        Ping ping = running.get(backend);
        if (ping != null && ping.up == null && System.nanoTime() - ping.sent > PING_TIMEOUT) {
            ping.up = false;
        }
        if (ping == null || ping.up != null) {
            if (ping != null) {
                finished.put(backend, ping);
            }
            Ping next = new Ping();
            running.put(backend, next);
            ping(backend, answered -> {
                if (next.up == null) {
                    next.millis = (System.nanoTime() - next.sent) / 1e6;
                    next.up = answered;
                }
            });
        }
        Ping last = finished.get(backend);
        if (last != null) {
            out.gauge("minecraft.backend.up", "", last.up ? 1 : 0, "backend", backend);
            if (last.up) {
                out.gauge("minecraft.backend.ping", "ms", last.millis, "backend", backend);
            }
        }
    }
}
