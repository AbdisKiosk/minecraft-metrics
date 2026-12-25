package dev.minecraftmetrics;

import com.sun.management.GarbageCollectionNotificationInfo;

import javax.management.ListenerNotFoundException;
import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import java.io.File;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ClassLoadingMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Heap, garbage collection, thread and process metrics, named after the OpenTelemetry JVM conventions. */
final class JvmMetrics implements NotificationListener, MetricSource {

    private final Map<String, Histogram> gcDurations = new ConcurrentHashMap<String, Histogram>();
    private final AtomicLong gcFreedBytes = new AtomicLong();

    void start() {
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc instanceof NotificationEmitter) {
                ((NotificationEmitter) gc).addNotificationListener(this, null, null);
            }
        }
    }

    /** Must be called on disable, otherwise the JVM keeps the plugin's class loader alive. */
    void stop() {
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc instanceof NotificationEmitter) {
                try {
                    ((NotificationEmitter) gc).removeNotificationListener(this);
                } catch (ListenerNotFoundException ignored) {
                    // never registered
                }
            }
        }
    }

    @Override
    public void handleNotification(Notification notification, Object handback) {
        if (!GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(notification.getType())) {
            return;
        }
        GarbageCollectionNotificationInfo info =
                GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData());
        String key = info.getGcName() + '\n' + info.getGcAction() + '\n' + info.getGcCause();
        Histogram histogram = gcDurations.get(key);
        if (histogram == null) {
            // Notifications arrive on a single JVM service thread, so there is no race here.
            histogram = new Histogram(0.001, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10);
            gcDurations.put(key, histogram);
        }
        histogram.record(info.getGcInfo().getDuration() / 1000.0);
        long freed = total(info.getGcInfo().getMemoryUsageBeforeGc()) - total(info.getGcInfo().getMemoryUsageAfterGc());
        gcFreedBytes.addAndGet(Math.max(0, freed));
    }

    private static long total(Map<String, MemoryUsage> pools) {
        long bytes = 0;
        for (MemoryUsage usage : pools.values()) {
            bytes += usage.getUsed();
        }
        return bytes;
    }

    @Override
    public void collect(MetricBatch out) {
        memory(out);
        threads(out);
        process(out);
        machine(out);
        out.counter("jvm.gc.freed", "By", gcFreedBytes.get());
        for (Map.Entry<String, Histogram> e : gcDurations.entrySet()) {
            String[] key = e.getKey().split("\n", 3);
            out.histogram("jvm.gc.duration", "s", e.getValue().snapshot(),
                    "jvm.gc.name", key[0], "jvm.gc.action", key[1], "jvm.gc.cause", key[2]);
        }
    }

    private static void memory(MetricBatch out) {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage usage = pool.getUsage();
            if (usage == null) {
                continue; // pool no longer valid
            }
            String[] attributes = {
                    "jvm.memory.type", pool.getType() == MemoryType.HEAP ? "heap" : "non_heap",
                    "jvm.memory.pool.name", pool.getName()};
            out.gauge("jvm.memory.used", "By", usage.getUsed(), attributes);
            out.gauge("jvm.memory.committed", "By", usage.getCommitted(), attributes);
            if (usage.getMax() >= 0) {
                out.gauge("jvm.memory.limit", "By", usage.getMax(), attributes);
            }
            MemoryUsage afterGc = pool.getCollectionUsage();
            if (afterGc != null) {
                out.gauge("jvm.memory.used_after_last_gc", "By", afterGc.getUsed(), attributes);
            }
        }
        // Pool limits do not add up to -Xmx (G1 reports it only for the old generation), so send the total too.
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        out.gauge("jvm.heap.used", "By", heap.getUsed());
        out.gauge("jvm.heap.committed", "By", heap.getCommitted());
        if (heap.getMax() >= 0) {
            out.gauge("jvm.heap.limit", "By", heap.getMax());
        }
        for (BufferPoolMXBean pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            out.gauge("jvm.buffer.memory.used", "By", pool.getMemoryUsed(), "jvm.buffer.pool.name", pool.getName());
            out.gauge("jvm.buffer.count", "{buffer}", pool.getCount(), "jvm.buffer.pool.name", pool.getName());
        }
    }

    private static void threads(MetricBatch out) {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        out.gauge("jvm.thread.daemon", "{thread}", threads.getDaemonThreadCount());
        out.gauge("jvm.thread.peak", "{thread}", threads.getPeakThreadCount());
        out.counter("jvm.thread.started", "{thread}", threads.getTotalStartedThreadCount());
        Map<Thread.State, Integer> states = new EnumMap<Thread.State, Integer>(Thread.State.class);
        for (Thread.State state : Thread.State.values()) {
            states.put(state, 0);
        }
        for (ThreadInfo info : threads.getThreadInfo(threads.getAllThreadIds())) {
            if (info != null) { // null when the thread ended in the meantime
                states.put(info.getThreadState(), states.get(info.getThreadState()) + 1);
            }
        }
        for (Map.Entry<Thread.State, Integer> e : states.entrySet()) {
            out.gauge("jvm.thread.count", "{thread}", e.getValue(), "jvm.thread.state", e.getKey().name().toLowerCase());
        }
    }

    private static void machine(MetricBatch out) {
        File disk = new File(".");
        out.gauge("system.disk.available", "By", disk.getUsableSpace());
        out.gauge("system.disk.limit", "By", disk.getTotalSpace());
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os.getSystemLoadAverage() >= 0) { // negative on Windows
            out.gauge("system.load_average", "", os.getSystemLoadAverage());
        }
        if (os instanceof com.sun.management.OperatingSystemMXBean) {
            com.sun.management.OperatingSystemMXBean sun = (com.sun.management.OperatingSystemMXBean) os;
            if (sun.getSystemCpuLoad() >= 0) {
                out.gauge("system.cpu.utilization", "1", sun.getSystemCpuLoad());
            }
            Memory memory = Memory.read(new File("/"), sun.getTotalPhysicalMemorySize(), sun.getFreePhysicalMemorySize());
            out.gauge("system.memory.limit", "By", memory.limit);
            out.gauge("system.memory.available", "By", memory.available);
        }
    }

    private static void process(MetricBatch out) {
        ClassLoadingMXBean classes = ManagementFactory.getClassLoadingMXBean();
        out.gauge("jvm.class.count", "{class}", classes.getLoadedClassCount());
        out.gauge("process.uptime", "s", ManagementFactory.getRuntimeMXBean().getUptime() / 1000.0);
        out.gauge("jvm.cpu.count", "{cpu}", Runtime.getRuntime().availableProcessors());

        // Everything Java uses. Linux kills the process over this, not over the heap.
        long resident = Memory.kilobytes(new File("/proc/self/status"), "VmRSS:");
        if (resident >= 0) {
            out.gauge("process.memory.usage", "By", resident);
        }

        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean) {
            double load = ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuLoad();
            if (load >= 0) { // share of the whole machine
                out.gauge("jvm.cpu.recent_utilization", "1", load);
            }
            long cpuNanos = ((com.sun.management.OperatingSystemMXBean) os).getProcessCpuTime();
            if (cpuNanos >= 0) {
                out.counter("jvm.cpu.time", "s", cpuNanos / 1e9);
            }
        }
        if (os instanceof com.sun.management.UnixOperatingSystemMXBean) {
            com.sun.management.UnixOperatingSystemMXBean unix = (com.sun.management.UnixOperatingSystemMXBean) os;
            out.gauge("process.open_file_descriptors", "{file}", unix.getOpenFileDescriptorCount());
        }
    }
}
