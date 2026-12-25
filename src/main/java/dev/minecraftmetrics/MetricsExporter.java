package dev.minecraftmetrics;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Pushes metrics from its own thread, so a slow or dead backend never affects the game. */
final class MetricsExporter implements Runnable {

    private final Logger log;
    private final HttpPush push;
    private final String[] resource;
    private final List<MetricSource> sources;
    private final HeapClasses heapClasses;
    private final long startMillis = System.currentTimeMillis();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "MinecraftMetrics exporter");
        thread.setDaemon(true);
        return thread;
    });
    private Boolean healthy; // null until the first attempt

    /** @param heapClasses also in the sources */
    MetricsExporter(Logger log, HttpPush push, String[] resource, List<MetricSource> sources, HeapClasses heapClasses) {
        this.log = log;
        this.push = push;
        this.resource = resource;
        this.sources = sources;
        this.heapClasses = heapClasses;
    }

    void start(int intervalSeconds) {
        executor.scheduleAtFixedRate(this, intervalSeconds, intervalSeconds, TimeUnit.SECONDS);
    }

    /** Scans the heap now and sends the result. The callback runs on the exporter thread. */
    void scanHeap(BiConsumer<List<HeapClasses.Entry>, Boolean> callback) {
        executor.execute(() -> {
            try {
                heapClasses.scan();
                run();
                callback.accept(heapClasses.top(), Boolean.TRUE.equals(healthy));
            } catch (Exception e) {
                log.log(Level.WARNING, "Could not scan the heap", e);
            }
        });
    }

    void stop() {
        executor.shutdownNow();
    }

    @Override
    public void run() {
        try {
            MetricBatch batch = new MetricBatch(startMillis, System.currentTimeMillis());
            for (MetricSource source : sources) {
                source.collect(batch);
            }
            push.send(batch.toJson(resource));
            if (!Boolean.TRUE.equals(healthy)) {
                log.info("Sending metrics to " + push.host());
            }
            healthy = true;
        } catch (IOException e) {
            // Log only when it starts failing. Counters are cumulative, so missed pushes lose no totals.
            if (!Boolean.FALSE.equals(healthy) && !executor.isShutdown()) {
                log.warning("Could not send metrics to " + push.host() + " (will keep trying): " + e);
            }
            healthy = false;
        } catch (Throwable t) { // an escaping exception would silently cancel the schedule
            if (!Boolean.FALSE.equals(healthy)) {
                log.log(Level.WARNING, "Could not collect metrics", t);
            }
            healthy = false;
        }
    }
}
