package dev.minecraftmetrics;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class MetricBatchTest {

    private static JsonArray metrics(MetricBatch batch) {
        return JsonParser.parseString(batch.toJson("service.name", "a")).getAsJsonObject()
                .getAsJsonArray("resourceMetrics").get(0).getAsJsonObject()
                .getAsJsonArray("scopeMetrics").get(0).getAsJsonObject()
                .getAsJsonArray("metrics");
    }

    @Test
    public void groupsPointsAndEscapesNames() {
        String world = "my \"odd\" \\ world\n\u00e6";
        MetricBatch batch = new MetricBatch(1, 2);
        batch.gauge("m", "By", 1.5, "world", world);
        batch.gauge("m", "By", 2, "world", "b");
        batch.gauge("skipped", "", Double.NaN);

        JsonArray metrics = metrics(batch);
        assertEquals(1, metrics.size());
        JsonArray points = metrics.get(0).getAsJsonObject().getAsJsonObject("gauge").getAsJsonArray("dataPoints");
        assertEquals(2, points.size());
        JsonObject first = points.get(0).getAsJsonObject();
        assertEquals("2000000", first.get("timeUnixNano").getAsString());
        assertEquals(world, first.getAsJsonArray("attributes").get(0).getAsJsonObject()
                .getAsJsonObject("value").get("stringValue").getAsString());
    }

    @Test
    public void histogramBucketsIncludeTheirUpperBound() {
        Histogram histogram = new Histogram(1, 2);
        for (double value : new double[]{0.5, 1, 1.5, 9}) {
            histogram.record(value);
        }
        MetricBatch batch = new MetricBatch(1, 2);
        batch.histogram("h", "s", histogram.snapshot());

        JsonObject point = metrics(batch).get(0).getAsJsonObject().getAsJsonObject("histogram")
                .getAsJsonArray("dataPoints").get(0).getAsJsonObject();
        assertEquals("[\"2\",\"1\",\"1\"]", point.getAsJsonArray("bucketCounts").toString());
        assertEquals("4", point.get("count").getAsString());
        assertEquals(12.0, point.get("sum").getAsDouble(), 0);
    }
}
