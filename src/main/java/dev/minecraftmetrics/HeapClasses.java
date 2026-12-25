package dev.minecraftmetrics;

import javax.management.JMException;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the heap consists of: objects and bytes per class, like "jmap -histo".
 *
 * The JVM stands still while it counts (roughly 25 to 200 ms per GB), so this must not run often.
 * Exporter thread only.
 */
final class HeapClasses implements MetricSource {

    static final class Entry {
        final String name;
        long instances;
        long bytes;

        Entry(String name) {
            this.name = name;
        }
    }

    // "   1:         10790         558920  [B (java.base@21.0.13)", the module only since Java 9
    private static final Pattern LINE = Pattern.compile("\\s*\\d+:\\s+(\\d+)\\s+(\\d+)\\s+(\\S+).*");
    // Names generated at runtime are different after every restart, which would create endless time series.
    private static final Pattern GENERATED = Pattern.compile(
            "(\\$\\$Lambda|GeneratedMethodAccessor|GeneratedConstructorAccessor|\\$Proxy|LambdaForm\\$[A-Z]+)[$/\\d].*|[/+]0x.*");
    private static final String PRIMITIVES = "BbyteCcharDdoubleFfloatIintJlongSshortZboolean";

    private final int limit;
    private final long intervalNanos;
    private long lastScan;
    private double scanSeconds;
    private List<Entry> top;

    /** @param intervalMinutes 0 = only when asked to */
    HeapClasses(int limit, int intervalMinutes) {
        this.limit = limit;
        this.intervalNanos = intervalMinutes * 60_000_000_000L;
    }

    List<Entry> top() {
        return top;
    }

    void scan() throws JMException {
        long start = System.nanoTime();
        // "-all" also counts garbage. Without it the JVM first does a full collection, a much longer pause.
        String histogram = (String) ManagementFactory.getPlatformMBeanServer().invoke(
                new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
                new Object[]{new String[]{"-all"}}, new String[]{String[].class.getName()});
        lastScan = System.nanoTime();
        scanSeconds = (lastScan - start) / 1e9;
        top = parse(histogram, limit);
    }

    /** Scans if it is time to, and otherwise sends the last scan again so that graphs have no gaps. */
    @Override
    public void collect(MetricBatch out) throws JMException {
        if (intervalNanos > 0 && (top == null || System.nanoTime() - lastScan >= intervalNanos)) {
            scan();
        }
        if (top == null) {
            return;
        }
        for (Entry entry : top) {
            out.gauge("jvm.heap.class.used", "By", entry.bytes, "class", entry.name);
            out.gauge("jvm.heap.class.instances", "{object}", entry.instances, "class", entry.name);
        }
        out.gauge("jvm.heap.class.scan.duration", "s", scanSeconds);
    }

    /** @return the classes using the most bytes, largest first, then "(other)" with the sum of all others */
    static List<Entry> parse(String histogram, int limit) {
        Map<String, Entry> byName = new HashMap<String, Entry>();
        for (String line : histogram.split("\n")) {
            Matcher matcher = LINE.matcher(line);
            if (matcher.matches()) {
                String name = readableName(matcher.group(3));
                Entry entry = byName.get(name);
                if (entry == null) {
                    entry = new Entry(name);
                    byName.put(name, entry);
                }
                entry.instances += Long.parseLong(matcher.group(1));
                entry.bytes += Long.parseLong(matcher.group(2));
            }
        }
        List<Entry> sorted = new ArrayList<Entry>(byName.values());
        sorted.sort((a, b) -> Long.compare(b.bytes, a.bytes));
        if (sorted.size() <= limit) {
            return sorted;
        }
        List<Entry> top = new ArrayList<Entry>(sorted.subList(0, limit));
        Entry other = new Entry("(other)");
        for (Entry entry : sorted.subList(limit, sorted.size())) {
            other.instances += entry.instances;
            other.bytes += entry.bytes;
        }
        top.add(other);
        return top;
    }

    /** "[[Ljava.lang.String;" becomes "java.lang.String[][]" and "[B" becomes "byte[]". */
    private static String readableName(String name) {
        int dimensions = 0;
        while (name.charAt(dimensions) == '[') {
            dimensions++;
        }
        if (dimensions > 0) {
            char type = name.charAt(dimensions);
            if (type == 'L') {
                name = name.substring(dimensions + 1, name.length() - 1);
            } else {
                Matcher primitive = Pattern.compile(type + "([a-z]+)").matcher(PRIMITIVES);
                name = primitive.find() ? primitive.group(1) : name.substring(dimensions);
            }
        }
        StringBuilder out = new StringBuilder(GENERATED.matcher(name).replaceFirst("$1"));
        for (int i = 0; i < dimensions; i++) {
            out.append("[]");
        }
        return out.toString();
    }
}
