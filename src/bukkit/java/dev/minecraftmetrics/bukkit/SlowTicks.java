package dev.minecraftmetrics.bukkit;

import dev.minecraftmetrics.LogShipper;
import dev.minecraftmetrics.MetricBatch;
import dev.minecraftmetrics.MetricSource;
import dev.minecraftmetrics.Platform;
import dev.minecraftmetrics.PluginFinder;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Finds out what a single slow tick spent its time on, which disappears in the average of a normal profile.
 *
 * Looks at the main thread only while a tick is already taking long, so it costs nothing on a healthy server.
 */
final class SlowTicks implements Runnable, MetricSource {

    private static final long MILLI = 1_000_000L;
    private static final int CHECK_MILLIS = 20;
    private static final long SAMPLE_AFTER = 100 * MILLI; // a normal tick takes 50
    private static final int MAX_SAMPLES = 1000;
    private static final long WRITE_PAUSE = 60_000 * MILLI;
    private static final int IGNORED_TICKS = 200; // the first seconds after starting are always slow
    private static final long MAX_FILE = 1024 * 1024;

    /** One method in the merged stacks. */
    private static final class Node {
        final Map<String, Node> children = new LinkedHashMap<String, Node>();
        int samples;
    }

    private final Logger log;
    private final PluginFinder finder;
    private final File file;
    private final long limit;
    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private final Thread thread = new Thread(this, "MinecraftMetrics slow ticks");

    private volatile boolean running = true;
    private volatile long tickCount;
    private volatile long lastTick;
    private volatile long slowTook; // of the latest slow tick, 0 = none since the last check
    private volatile long mainThreadId;
    private volatile long slowTicks;

    SlowTicks(Platform platform, int limitMillis) {
        this.log = platform.logger();
        this.finder = new PluginFinder(platform);
        this.file = new File(platform.dataFolder(), LogShipper.SLOW_TICKS_FILE);
        this.limit = Math.max(150, limitMillis) * MILLI;
        thread.setDaemon(true);
    }

    void start() {
        thread.start();
    }

    void stop() {
        running = false;
        thread.interrupt();
    }

    /** Main thread, every tick. */
    void tick() {
        mainThreadId = Thread.currentThread().getId();
        long now = System.nanoTime();
        if (now - lastTick >= limit && tickCount > IGNORED_TICKS) {
            slowTicks++;
            slowTook = now - lastTick;
        }
        lastTick = now;
        tickCount++; // written last: the other thread reads it first
    }

    @Override
    public void collect(MetricBatch out) {
        out.counter("minecraft.slow_ticks", "", slowTicks);
    }

    @Override
    public void run() {
        List<StackTraceElement[]> samples = new ArrayList<StackTraceElement[]>();
        long samplesOfTick = 0;
        long paused = 0;
        long lastWritten = System.nanoTime() - WRITE_PAUSE;
        while (running) {
            try {
                long before = System.nanoTime();
                Thread.sleep(CHECK_MILLIS);
                long now = System.nanoTime();
                long tick = tickCount;
                if (tick != samplesOfTick) {
                    // Several ticks may have passed since: after a slow one the server hurries to catch up.
                    long took = slowTook;
                    slowTook = 0;
                    if (took > 0 && now - lastWritten >= WRITE_PAUSE) {
                        lastWritten = now;
                        write(took, paused, samples);
                    }
                    samples.clear();
                    samplesOfTick = tick;
                    paused = 0;
                    continue;
                }
                // This thread only sleeps, so if it wakes up far too late, nothing could run.
                long late = now - before - CHECK_MILLIS * MILLI;
                paused += late > 30 * MILLI ? late : 0;
                if (tick > IGNORED_TICKS && now - lastTick > SAMPLE_AFTER && samples.size() < MAX_SAMPLES) {
                    ThreadInfo main = threads.getThreadInfo(mainThreadId, Integer.MAX_VALUE);
                    if (main != null) {
                        samples.add(main.getStackTrace());
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                log.log(Level.WARNING, "Could not save a slow tick", e);
            }
        }
    }

    private void write(long took, long paused, List<StackTraceElement[]> samples) throws IOException {
        Map<String, Integer> plugins = new LinkedHashMap<String, Integer>();
        Map<String, String> known = new HashMap<String, String>();
        for (StackTraceElement[] stack : samples) {
            String plugin = finder.find(stack, known);
            if (plugin != null) {
                plugins.merge(plugin, 1, Integer::sum);
            }
        }
        StringBuilder title = new StringBuilder("Slow tick: ").append(took / MILLI).append(" ms");
        if (paused > 0) {
            title.append(", of which the whole server stood still for about ").append(paused / MILLI)
                    .append(" ms (garbage collection or an overloaded machine)");
        }
        String separator = ". Plugins: ";
        for (Map.Entry<String, Integer> e : plugins.entrySet()) {
            title.append(separator).append(e.getKey()).append(' ')
                    .append(100 * e.getValue() / samples.size()).append('%');
            separator = ", ";
        }
        log.warning(title + ". See " + file);
        String text = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date()) + "  " + title + '\n'
                + tree(samples) + '\n';
        boolean restart = file.length() > MAX_FILE;
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE,
                restart ? StandardOpenOption.TRUNCATE_EXISTING : StandardOpenOption.APPEND, StandardOpenOption.WRITE);
    }

    /** Merges the stacks into a call tree with percentages. Calls in a straight line are not indented further. */
    static String tree(List<StackTraceElement[]> samples) {
        Node root = new Node();
        for (StackTraceElement[] stack : samples) {
            root.samples++;
            Node node = root;
            for (int i = stack.length - 1; i >= 0; i--) {
                String name = stack[i].getClassName() + '.' + stack[i].getMethodName();
                Node child = node.children.get(name);
                if (child == null) {
                    child = new Node();
                    node.children.put(name, child);
                }
                child.samples++;
                node = child;
            }
        }
        StringBuilder out = new StringBuilder();
        append(out, root, root.samples, 0);
        return out.toString();
    }

    private static void append(StringBuilder out, Node node, int total, int depth) {
        List<Map.Entry<String, Node>> children = new ArrayList<Map.Entry<String, Node>>(node.children.entrySet());
        children.removeIf(e -> e.getValue().samples * 20 < total); // under 5%
        children.sort((a, b) -> b.getValue().samples - a.getValue().samples);
        depth += children.size() > 1 ? 1 : 0;
        for (Map.Entry<String, Node> child : children) {
            out.append(String.format("%4d%% ", 100 * child.getValue().samples / total));
            for (int i = 0; i < depth; i++) {
                out.append("  ");
            }
            out.append(child.getKey()).append('\n');
            append(out, child.getValue(), total, depth);
        }
    }
}
