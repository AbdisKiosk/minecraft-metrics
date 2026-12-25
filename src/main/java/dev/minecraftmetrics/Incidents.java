package dev.minecraftmetrics;

import java.io.File;
import java.io.IOException;
import java.lang.management.LockInfo;
import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Writes everything needed to debug a problem to plugins/MinecraftMetrics/incidents. */
final class Incidents {

    static final String FOLDER = "incidents";
    private static final int SNAPSHOTS = 3;
    private static final int MAX_REPORT = 2 * 1024 * 1024;

    private final Logger log;
    private final Platform platform;
    private final PluginFinder plugins;
    private final File folder;
    private final int keep;
    private final boolean recording;

    Incidents(Platform platform, int keep, boolean recording) {
        this.log = platform.logger();
        this.platform = platform;
        this.plugins = new PluginFinder(platform);
        this.folder = new File(platform.dataFolder(), FOLDER);
        this.keep = Math.max(1, keep);
        this.recording = recording;
    }

    /**
     * Takes about two seconds.
     *
     * @param threadIds the threads the problem is about, may be empty
     * @return the new folder
     */
    File write(String kind, String reason, long... threadIds) throws IOException, InterruptedException {
        File incident = create(kind);
        for (int i = 1; i <= SNAPSHOTS; i++) {
            ThreadInfo[] threads = ManagementFactory.getThreadMXBean().dumpAllThreads(true, false);
            StringBuilder out = new StringBuilder();
            for (ThreadInfo thread : threads) {
                describe(out, thread);
            }
            write(incident, "threads-" + i + ".txt", out);
            if (i == 1) {
                write(incident, "summary.txt", summary(reason, threads, threadIds));
            }
            if (i < SNAPSHOTS) {
                Thread.sleep(1000);
            }
        }
        if (recording) {
            try {
                FlightRecorder.dump(new File(incident, "recording.jfr"));
            } catch (Exception e) {
                log.warning("Could not save the flight recording: " + e);
            }
        }
        deleteOld();
        return incident;
    }

    private File create(String kind) throws IOException {
        File incident = new File(folder, new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss").format(new Date()) + '_' + kind);
        Files.createDirectories(incident.toPath());
        return incident;
    }

    /** For a crash of the previous run, noticed after the restart. */
    File writeCrash(String reason, List<File> reports, List<String> lastLogLines) throws IOException {
        File incident = create("crash");
        for (File report : reports) {
            Path copy = new File(incident, report.getName()).toPath();
            if (report.getName().endsWith(".jfr") || report.length() <= MAX_REPORT) {
                Files.copy(report.toPath(), copy, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Files.write(copy, Arrays.copyOf(Files.readAllBytes(report.toPath()), MAX_REPORT));
            }
        }
        StringBuilder out = new StringBuilder(now()).append("  ").append(reason).append("\n\nLast lines of the log:\n");
        for (String line : lastLogLines) {
            out.append(line).append('\n');
        }
        write(incident, "summary.txt", out);
        deleteOld();
        return incident;
    }

    /** Adds a line, and what these threads are doing now, to an earlier incident. */
    void append(File incident, String line, long... threadIds) {
        StringBuilder out = new StringBuilder(now()).append("  ").append(line).append('\n');
        if (threadIds.length > 0) {
            out.append('\n');
            describeWithOwners(out, ManagementFactory.getThreadMXBean().dumpAllThreads(true, false), threadIds);
        }
        try {
            Files.write(new File(incident, "summary.txt").toPath(), out.toString()
                    .getBytes(StandardCharsets.UTF_8), StandardOpenOption.APPEND, StandardOpenOption.CREATE);
        } catch (IOException e) {
            log.log(Level.WARNING, "Could not write to " + incident, e);
        }
    }

    private static String now() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
    }

    private static void write(File incident, String name, CharSequence text) throws IOException {
        Files.write(new File(incident, name).toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
    }

    private StringBuilder summary(String reason, ThreadInfo[] threads, long[] threadIds) {
        StringBuilder out = new StringBuilder();
        out.append(now()).append("  ").append(reason).append("\n\n");
        describeWithOwners(out, threads, threadIds);
        List<String> tasks = platform.runningTasks();
        if (tasks != null) {
            out.append("Async plugin tasks running:\n");
            for (String task : tasks) {
                out.append("  ").append(task).append('\n');
            }
        }
        return out.append("\nThe threads-*.txt files show every thread, one second apart. Open recording.jfr with JDK"
                + " Mission Control\nor \"jfr summary\" to see the minutes before.\n\n");
    }

    private void describeWithOwners(StringBuilder out, ThreadInfo[] threads, long[] threadIds) {
        Set<Long> seen = new HashSet<Long>();
        for (long id : threadIds) {
            // Follow the locks: the cause is usually in the thread at the end of the chain.
            ThreadInfo thread = find(threads, id);
            for (int depth = 0; thread != null && seen.add(thread.getThreadId()); depth++) {
                out.append(depth == 0 ? "" : "It waits for this thread:\n");
                String plugin = plugins.find(thread.getStackTrace());
                if (plugin != null) {
                    out.append("Plugin: ").append(plugin).append('\n');
                }
                describe(out, thread);
                thread = find(threads, thread.getLockOwnerId());
            }
        }
    }

    private static ThreadInfo find(ThreadInfo[] threads, long id) {
        for (ThreadInfo thread : threads) {
            if (thread.getThreadId() == id) {
                return thread;
            }
        }
        return null;
    }

    /** Like a normal Java thread dump. ThreadInfo#toString stops after 8 frames. */
    static void describe(StringBuilder out, ThreadInfo thread) {
        out.append('"').append(thread.getThreadName()).append("\" #").append(thread.getThreadId()).append(' ')
                .append(thread.getThreadState()).append(thread.isInNative() ? " (in native)" : "").append('\n');
        LockInfo waitingFor = thread.getLockInfo();
        if (waitingFor != null) {
            out.append("    waiting for ").append(waitingFor);
            if (thread.getLockOwnerName() != null) {
                out.append(" held by \"").append(thread.getLockOwnerName()).append("\" #")
                        .append(thread.getLockOwnerId());
            }
            out.append('\n');
        }
        StackTraceElement[] stack = thread.getStackTrace();
        for (int i = 0; i < stack.length; i++) {
            out.append("    at ").append(stack[i]).append('\n');
            for (MonitorInfo monitor : thread.getLockedMonitors()) {
                if (monitor.getLockedStackDepth() == i) {
                    out.append("    - holds ").append(monitor).append('\n');
                }
            }
        }
        out.append('\n');
    }

    private void deleteOld() {
        File[] incidents = folder.listFiles((dir, name) -> name.matches("\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d_[a-z-]+"));
        if (incidents == null) {
            return;
        }
        Arrays.sort(incidents); // the names start with the date
        for (int i = 0; i < incidents.length - keep; i++) {
            File[] files = incidents[i].listFiles();
            if (files != null) {
                for (File file : files) {
                    file.delete();
                }
            }
            incidents[i].delete();
        }
    }
}
