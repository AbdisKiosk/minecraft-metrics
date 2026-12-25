package dev.minecraftmetrics;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds one OTLP/JSON metrics request. Data points of the same metric are grouped, as OTLP requires.
 */
public final class MetricBatch {

    private static final class Metric {
        final String head;
        final String tail;
        final StringBuilder points = new StringBuilder();

        Metric(String head, String tail) {
            this.head = head;
            this.tail = tail;
        }
    }

    private final Map<String, Metric> metrics = new LinkedHashMap<String, Metric>();
    private final String startNanos;
    private final String nowNanos;

    MetricBatch(long startMillis, long nowMillis) {
        this.startNanos = startMillis + "000000";
        this.nowNanos = nowMillis + "000000";
    }

    /** @param attributes alternating keys and values */
    public void gauge(String name, String unit, double value, String... attributes) {
        number(name, unit, "\"gauge\":{", value, attributes);
    }

    /** A cumulative total that only ever goes up. */
    public void counter(String name, String unit, double value, String... attributes) {
        number(name, unit, "\"sum\":{\"aggregationTemporality\":2,\"isMonotonic\":true,", value, attributes);
    }

    private void number(String name, String unit, String kind, double value, String... attributes) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return; // not representable in JSON
        }
        point(name, unit, kind, attributes).append(",\"asDouble\":").append(value).append('}');
    }

    public void histogram(String name, String unit, Histogram.Snapshot h, String... attributes) {
        StringBuilder out = point(name, unit, "\"histogram\":{\"aggregationTemporality\":2,", attributes);
        out.append(",\"count\":\"").append(h.count).append("\",\"sum\":").append(h.sum).append(",\"bucketCounts\":[");
        for (int i = 0; i < h.buckets.length; i++) {
            out.append(i == 0 ? "\"" : ",\"").append(h.buckets[i]).append('"');
        }
        out.append("],\"explicitBounds\":[");
        for (int i = 0; i < h.bounds.length; i++) {
            out.append(i == 0 ? "" : ",").append(h.bounds[i]);
        }
        out.append("]}");
    }

    private StringBuilder point(String name, String unit, String kind, String... attributes) {
        Metric metric = metrics.get(name);
        if (metric == null) {
            metric = new Metric("{\"name\":" + quote(name) + ",\"unit\":" + quote(unit) + "," + kind + "\"dataPoints\":[",
                    "]}}");
            metrics.put(name, metric);
        } else {
            metric.points.append(',');
        }
        return metric.points.append("{\"startTimeUnixNano\":\"").append(startNanos)
                .append("\",\"timeUnixNano\":\"").append(nowNanos)
                .append("\",\"attributes\":").append(attributes(attributes));
    }

    String toJson(String... resourceAttributes) {
        StringBuilder out = new StringBuilder(16384);
        out.append("{\"resourceMetrics\":[{\"resource\":{\"attributes\":").append(attributes(resourceAttributes))
                .append("},\"scopeMetrics\":[{\"scope\":{\"name\":\"minecraft-metrics\"},\"metrics\":[");
        boolean first = true;
        for (Metric metric : metrics.values()) {
            out.append(first ? "" : ",").append(metric.head).append(metric.points).append(metric.tail);
            first = false;
        }
        return out.append("]}]}]}").toString();
    }

    private static String attributes(String... pairs) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < pairs.length; i += 2) {
            out.append(i == 0 ? "" : ",").append("{\"key\":").append(quote(pairs[i]))
                    .append(",\"value\":{\"stringValue\":").append(quote(pairs[i + 1])).append("}}");
        }
        return out.append(']').toString();
    }

    static String quote(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.append('"').toString();
    }
}
