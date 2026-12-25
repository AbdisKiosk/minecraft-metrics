package dev.minecraftmetrics;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Notices when any part of the server stops working, and saves the evidence while it is still happening.
 *
 * Runs on its own thread. {@link #tick} is called by the main thread every tick, if there is one.
 */
final class Watchdog implements Runnable, MetricSource {

    private static final String[] KINDS = {
            "main-thread-stuck", "netty-stuck", "deadlock", "thread-blocked", "thread-busy", "process-paused", "crash"};
    private static final long SECOND = 1_000_000_000L;
    private static final double BUSY = 0.9; // of one CPU core
    private static final int BUSY_SECONDS = 30;
    private static final int CPU_EVERY_SECONDS = 5;
    private static final long SAME_KIND_PAUSE = 600 * SECOND;
    private static final long SAME_INCIDENT = 60 * SECOND;
    private static final int MAX_THREAD_NAMES = 60;
    private static final int NETTY_SEARCH_SECONDS = 60; // after starting, before warning that it is not there

    /** A small task given to a Netty thread. */
    private final class Heartbeat implements Runnable {
        final long sent = System.nanoTime();
        volatile boolean answered;

        @Override
        public void run() {
            long delay = System.nanoTime() - sent;
            answered = true;
            synchronized (Watchdog.this) {
                maxNetworkDelay = Math.max(maxNetworkDelay, delay);
            }
        }
    }

    private static final class Blocked {
        long count;
        long since;
    }

    private final Logger log;
    private final Incidents incidents;
    private final CrashDetector crashDetector;
    private final Platform platform;
    private final PluginFinder plugins;
    private final long limit;
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final Thread thread = new Thread(this, "MinecraftMetrics watchdog");

    private volatile boolean running = true;
    private volatile NettyLoops netty; // null until found
    private boolean crashed; // exporter thread only, after the constructor
    private volatile Consumer<File> requested;
    private volatile long lastTick; // 0 until the first tick, as starting may take long
    private volatile long mainThreadId;
    private long maxNetworkDelay; // guarded by this
    private final Map<String, Long> counts = new ConcurrentHashMap<String, Long>();
    private final Map<String, Double> cpuSeconds = new ConcurrentHashMap<String, Double>();

    // Watchdog thread only.
    private final Map<Thread, Heartbeat> heartbeats = new HashMap<Thread, Heartbeat>();
    private final Map<Long, Blocked> blocked = new HashMap<Long, Blocked>();
    private final Map<Long, Long> cpuNanos = new HashMap<Long, Long>();
    private final Map<Long, Integer> busySeconds = new HashMap<Long, Integer>();
    private final Set<Long> deadlocked = new HashSet<Long>();
    private final Map<String, Long> started = new HashMap<String, Long>(); // problems going on now
    private final Map<String, Long> lastWritten = new HashMap<String, Long>();
    private long cpuCheckedAt = System.nanoTime();
    private int nettySearches;
    private File lastFolder;
    private boolean failed;
    private long lastFolderAt;

    Watchdog(Platform platform, Incidents incidents, CrashDetector crashDetector, boolean crashed, int freezeSeconds) {
        this.platform = platform;
        this.log = platform.logger();
        this.plugins = new PluginFinder(platform);
        this.incidents = incidents;
        this.crashDetector = crashDetector;
        this.crashed = crashed;
        this.limit = Math.max(2, freezeSeconds) * SECOND;
        for (String kind : KINDS) {
            if (platform.hasMainThread() || !kind.equals("main-thread-stuck")) {
                counts.put(kind, 0L);
            }
        }
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    void stop() {
        running = false;
        thread.interrupt();
        try {
            thread.join(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    void tick() {
        mainThreadId = Thread.currentThread().getId();
        lastTick = System.nanoTime();
    }

    /** Saves the state of the server now, even if nothing is wrong. The callback gets null if that failed. */
    void request(Consumer<File> callback) {
        requested = callback;
    }

    @Override
    public void collect(MetricBatch out) {
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            out.counter("minecraft.incidents", "", e.getValue(), "kind", e.getKey());
        }
        if (crashed) { // only now, because Prometheus cannot see an increase in the very first value
            crashed = false;
            counts.merge("crash", 1L, Long::sum);
        }
        for (Map.Entry<String, Double> e : cpuSeconds.entrySet()) {
            out.counter("jvm.thread.cpu.time", "s", e.getValue(), "thread", e.getKey());
        }
        if (netty != null) {
            synchronized (this) {
                out.gauge("minecraft.network.delay.max", "s", maxNetworkDelay / 1e9);
                maxNetworkDelay = 0;
            }
        }
    }

    @Override
    public void run() {
        for (int second = 0; running; second++) {
            try {
                long before = System.nanoTime();
                Thread.sleep(1000);
                long overslept = System.nanoTime() - before - SECOND;
                if (overslept > limit) {
                    // Everything stood still, this thread too. The others get a second to catch up.
                    report("process-paused", String.format("The whole process stood still for %.1f s: a long garbage"
                            + " collection, or the machine was suspended or overloaded", overslept / 1e9));
                    clear("process-paused");
                    continue;
                }
                checkDeadlock();
                checkMainThread();
                checkNetty();
                checkBlocked();
                if (second % CPU_EVERY_SECONDS == 0) {
                    crashDetector.alive();
                    checkCpu();
                }
                Consumer<File> callback = requested;
                if (callback != null) {
                    requested = null;
                    File folder = null;
                    try {
                        folder = platform.hasMainThread()
                                ? incidents.write("requested", "Requested with a command", mainThreadId)
                                : incidents.write("requested", "Requested with a command");
                    } finally {
                        callback.accept(folder);
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) { // keep watching
                if (running && !failed) { // once, it could happen every second
                    failed = true;
                    log.log(Level.WARNING, "Watchdog check failed", t);
                }
            }
        }
    }

    private void checkMainThread() throws Exception {
        long last = lastTick;
        long waited = System.nanoTime() - last;
        if (last != 0 && waited > limit) {
            report("main-thread-stuck", "The main thread has not ticked for " + waited / SECOND + " s", mainThreadId);
        } else {
            clear("main-thread-stuck");
        }
    }

    /** With "late-bind" a server opens its port, and starts using Netty, only after it has finished starting. */
    private void findNetty() {
        netty = platform.findNettyLoops();
        boolean serverStarted = lastTick != 0 || !platform.hasMainThread();
        if (netty == null && serverStarted && ++nettySearches == NETTY_SEARCH_SECONDS) {
            log.warning("Could not find this server's network threads, not watching them");
        }
    }

    private void checkNetty() throws Exception {
        if (netty == null) {
            findNetty();
        }
        if (netty == null) {
            return;
        }
        Thread stuck = null;
        for (Thread candidate : allThreads()) {
            Heartbeat heartbeat = heartbeats.get(candidate);
            if (heartbeat != null && !heartbeat.answered) {
                if (System.nanoTime() - heartbeat.sent > limit) {
                    stuck = candidate;
                    synchronized (this) {
                        maxNetworkDelay = Math.max(maxNetworkDelay, System.nanoTime() - heartbeat.sent);
                    }
                }
                continue;
            }
            Executor executor = netty.executorOf(candidate);
            if (executor != null) {
                heartbeat = new Heartbeat();
                heartbeats.put(candidate, heartbeat);
                executor.execute(heartbeat);
            }
        }
        heartbeats.keySet().removeIf(t -> !t.isAlive());
        if (stuck != null) {
            report("netty-stuck", "Network thread \"" + stuck.getName() + "\" does not respond. Its players time out",
                    stuck.getId());
        } else {
            clear("netty-stuck");
        }
    }

    private static Thread[] allThreads() {
        ThreadGroup root = Thread.currentThread().getThreadGroup();
        while (root.getParent() != null) {
            root = root.getParent();
        }
        Thread[] all = new Thread[root.activeCount() + 50];
        Thread[] found = new Thread[root.enumerate(all)];
        System.arraycopy(all, 0, found, 0, found.length);
        return found;
    }

    private void checkDeadlock() throws Exception {
        long[] ids = threads.findDeadlockedThreads();
        if (ids == null) {
            deadlocked.clear();
            clear("deadlock");
            return;
        }
        boolean added = false;
        for (long id : ids) {
            added |= deadlocked.add(id);
        }
        if (added) {
            started.remove("deadlock"); // a second one is news
            report("deadlock", ids.length + " threads wait for each other and will never continue", ids);
        }
    }

    private void checkBlocked() throws Exception {
        long now = System.nanoTime();
        ThreadInfo worst = null;
        long worstSince = now;
        Map<Long, Blocked> still = new HashMap<Long, Blocked>();
        for (ThreadInfo info : threads.getThreadInfo(threads.getAllThreadIds())) {
            if (info == null || info.getThreadState() != Thread.State.BLOCKED
                    || deadlocked.contains(info.getThreadId())) {
                continue;
            }
            Blocked entry = blocked.get(info.getThreadId());
            if (entry == null || entry.count != info.getBlockedCount()) { // the count goes up with every new wait
                entry = new Blocked();
                entry.count = info.getBlockedCount();
                entry.since = now;
            }
            still.put(info.getThreadId(), entry);
            if (now - entry.since > limit && entry.since < worstSince) {
                worst = info;
                worstSince = entry.since;
            }
        }
        blocked.clear();
        blocked.putAll(still);
        if (worst != null) {
            report("thread-blocked", "Thread \"" + worst.getThreadName() + "\" has waited over " + limit / SECOND
                    + " s for a lock held by \"" + worst.getLockOwnerName() + '"', worst.getThreadId());
        } else {
            clear("thread-blocked");
        }
    }

    private void checkCpu() throws Exception {
        long now = System.nanoTime();
        long elapsed = now - cpuCheckedAt;
        cpuCheckedAt = now;
        ThreadInfo busiest = null;
        Map<Long, Long> current = new HashMap<Long, Long>();
        for (ThreadInfo info : threads.getThreadInfo(threads.getAllThreadIds())) {
            long nanos = info == null ? -1 : threads.getThreadCpuTime(info.getThreadId());
            if (nanos < 0) {
                continue; // ended, or not supported
            }
            long id = info.getThreadId();
            current.put(id, nanos);
            Long previous = cpuNanos.get(id);
            long used = nanos - (previous == null ? 0 : previous);
            String name = groupName(info.getThreadName());
            if (!cpuSeconds.containsKey(name) && cpuSeconds.size() >= MAX_THREAD_NAMES) {
                name = "(other)";
            }
            cpuSeconds.merge(name, used / 1e9, Double::sum);
            if (previous != null && used > BUSY * elapsed) {
                int seconds = busySeconds.merge(id, CPU_EVERY_SECONDS, Integer::sum);
                if (seconds >= BUSY_SECONDS) {
                    busiest = info;
                }
            } else {
                busySeconds.remove(id);
            }
        }
        cpuNanos.clear();
        cpuNanos.putAll(current);
        busySeconds.keySet().retainAll(current.keySet());
        if (busiest != null) {
            report("thread-busy", "Thread \"" + busiest.getThreadName() + "\" has used a full CPU core for over "
                    + BUSY_SECONDS + " s", busiest.getThreadId());
        } else {
            clear("thread-busy");
        }
    }

    /** "Netty Epoll Server IO #3" and "#4" are one group, otherwise every new thread would add a time series. */
    static String groupName(String name) {
        return name.replaceAll("[0-9a-fA-F]{8}-[0-9a-fA-F-]{27}|\\d+", "*");
    }

    /** Called every second while the problem lasts, but does something only the first time. */
    private void report(String kind, String reason, long... threadIds) throws Exception {
        long now = System.nanoTime();
        if (started.containsKey(kind)) {
            return;
        }
        started.put(kind, now);
        counts.merge(kind, 1L, Long::sum);
        String plugin = threadIds.length == 0 ? null : culprit(threadIds[0]);
        if (plugin != null) {
            reason += ". Likely plugin: " + plugin;
        }
        if (lastFolder != null && now - lastFolderAt < SAME_INCIDENT) {
            // Most likely another effect of the same problem.
            log.warning(reason + ". See " + lastFolder);
            incidents.append(lastFolder, reason, threadIds);
            return;
        }
        Long last = lastWritten.get(kind);
        if (last != null && now - last < SAME_KIND_PAUSE) {
            log.warning(reason + ". Not saved again, see " + lastFolder);
            return;
        }
        lastWritten.put(kind, now);
        log.warning(reason + ". Saving details...");
        lastFolder = incidents.write(kind, reason, threadIds);
        lastFolderAt = System.nanoTime();
        log.warning("Details are in " + lastFolder);
    }

    /** The plugin code in this thread, or in the thread it is waiting for. */
    private String culprit(long threadId) {
        String found = null;
        for (int depth = 0; depth < 5 && threadId > 0; depth++) {
            ThreadInfo info = threads.getThreadInfo(threadId, Integer.MAX_VALUE);
            if (info == null) {
                break;
            }
            String plugin = plugins.find(info.getStackTrace());
            found = plugin != null ? plugin : found;
            threadId = info.getLockOwnerId();
        }
        return found;
    }

    private void clear(String kind) {
        Long since = started.remove(kind);
        if (since != null && !kind.equals("process-paused")) {
            String text = "Over: " + kind + ", " + (System.nanoTime() - since) / SECOND + " s after it was noticed";
            log.info(text);
            if (lastFolder != null) {
                incidents.append(lastFolder, text);
            }
        }
    }
}
