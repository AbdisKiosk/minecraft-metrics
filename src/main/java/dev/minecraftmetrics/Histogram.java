package dev.minecraftmetrics;

/** Thread-safe cumulative histogram. A value equal to a bound belongs to that bound's bucket. */
public final class Histogram {

    public static final class Snapshot {
        final double[] bounds;
        final long[] buckets;
        final long count;
        final double sum;

        Snapshot(double[] bounds, long[] buckets, long count, double sum) {
            this.bounds = bounds;
            this.buckets = buckets;
            this.count = count;
            this.sum = sum;
        }
    }

    private final double[] bounds;
    private final long[] buckets;
    private long count;
    private double sum;

    public Histogram(double... bounds) {
        this.bounds = bounds;
        this.buckets = new long[bounds.length + 1];
    }

    public synchronized void record(double value) {
        int i = 0;
        while (i < bounds.length && value > bounds[i]) {
            i++;
        }
        buckets[i]++;
        count++;
        sum += value;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(bounds, buckets.clone(), count, sum);
    }
}
