package dev.minecraftmetrics;

/** Adds metrics to every push. Called on the exporter thread. */
public interface MetricSource {
    void collect(MetricBatch out) throws Exception;
}
