package dev.minecraftmetrics;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Logger;

/** Starts and stops everything that is the same on every platform. */
public final class Agent {

    public static final String PERMISSION = "minecraftmetrics.admin";

    private final Platform platform;
    private final Logger log;
    private JvmMetrics jvm;
    private MetricsExporter exporter;
    private Profiler profiler;
    private Watchdog watchdog;
    private CrashDetector crashDetector;
    private LogShipper logShipper;
    private boolean recording;

    public Agent(Platform platform) {
        this.platform = platform;
        this.log = platform.logger();
    }

    public void start(Config config) {
        String service = config.getString("service-name", "minecraft");
        String instance = config.getString("instance", "");
        if (instance.isEmpty()) {
            instance = hostname() + ":" + platform.port();
        }
        startWatchdog(config.section("incidents"));
        startLogs(config.section("loki"), service, instance);
        startMetrics(config.section("metrics"), service, instance);
        startProfiler(config.section("pyroscope"), service, instance);
    }

    /** The main thread must call this every tick, on platforms that have one. */
    public void tick() {
        if (watchdog != null) {
            watchdog.tick();
        }
    }

    private void startWatchdog(Config config) {
        if (config == null || !config.getBoolean("enabled", true)) {
            return;
        }
        if (config.getBoolean("flight-recorder", true)) {
            try {
                FlightRecorder.start();
                recording = true;
            } catch (Exception e) {
                log.info("Incidents will have no flight recording, this Java has no Flight Recorder: " + e);
            }
        }
        Incidents incidents = new Incidents(platform, config.getInt("keep", 10), recording);
        crashDetector = new CrashDetector(platform.dataFolder());
        boolean crashed = false;
        try {
            File crash = crashDetector.check(incidents, platform.serverLog(), platform.appendsToServerLog());
            if (crash != null) {
                crashed = true;
                log.warning("The server did not end normally last time. Details are in " + crash);
            }
        } catch (IOException e) {
            log.warning("Could not check for a crash of the last run: " + e);
        }
        watchdog = new Watchdog(platform, incidents, crashDetector, crashed, config.getInt("freeze-seconds", 5));
        watchdog.start();
    }

    private void startLogs(Config config, String service, String instance) {
        if (config == null || config.getString("url", "").isEmpty()) {
            log.warning("Logs and incidents are not sent to Grafana: set loki.url in config.yml");
            return;
        }
        HttpPush push;
        try {
            push = new HttpPush(config);
        } catch (IOException e) {
            log.warning("Logs are not sent: loki.url is not valid: " + e.getMessage());
            return;
        }
        try {
            logShipper = new LogShipper(platform, push, service, instance, config.getBoolean("server-log", true));
            logShipper.start();
        } catch (IOException e) {
            log.warning("Logs are not sent: " + e);
        }
    }

    private void startMetrics(Config config, String service, String instance) {
        if (config == null || config.getString("url", "").isEmpty()) {
            log.warning("Metrics are off: set metrics.url in config.yml");
            return;
        }
        HttpPush push;
        try {
            push = new HttpPush(config);
        } catch (IOException e) {
            log.warning("Metrics are off: metrics.url is not valid: " + e.getMessage());
            return;
        }
        int interval = Math.max(5, config.getInt("interval-seconds", 15));
        List<String> resource = new ArrayList<String>(Arrays.asList(
                "service.name", service,
                "service.instance.id", instance,
                "minecraft.platform", platform.id(),
                "minecraft.server", platform.serverVersion(),
                "java.version", System.getProperty("java.version")));
        if (platform.minecraftVersion() != null) {
            resource.addAll(Arrays.asList("minecraft.version", platform.minecraftVersion()));
        }
        HeapClasses heapClasses = new HeapClasses(
                config.getInt("heap-classes.count", 50), config.getInt("heap-classes.interval-minutes", 30));
        jvm = new JvmMetrics();
        List<MetricSource> sources = new ArrayList<MetricSource>();
        sources.add(jvm);
        sources.addAll(platform.metrics(config, interval));
        if (watchdog != null) {
            sources.add(watchdog);
        }
        sources.add(heapClasses);
        jvm.start();
        exporter = new MetricsExporter(log, push, resource.toArray(new String[0]), sources, heapClasses);
        exporter.start(interval);
    }

    private void startProfiler(Config config, String service, String instance) {
        if (config == null || config.getString("url", "").isEmpty()) {
            log.warning("Profiling is off: set pyroscope.url in config.yml");
            return;
        }
        Map<String, String> labels = new LinkedHashMap<String, String>();
        labels.put("instance", instance);
        labels.put("minecraft_platform", platform.id());
        if (platform.minecraftVersion() != null) {
            labels.put("minecraft_version", platform.minecraftVersion());
        }
        profiler = new Profiler(log);
        try {
            profiler.start(config, service, labels);
        } catch (Throwable t) { // LinkageError on platforms without a native library, such as Windows
            Throwable cause = t;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            log.warning("Profiling is off, it could not be started: " + cause);
        }
    }

    /**
     * Runs a command of the plugin.
     *
     * @param reply gets each line of the answer, partly later and on another thread
     * @return false if the arguments are wrong
     */
    public boolean command(String[] args, Consumer<String> reply) {
        if (args.length == 1 && args[0].equalsIgnoreCase("dump")) {
            if (watchdog == null) {
                reply.accept("Incidents are off: set incidents.enabled in config.yml");
                return true;
            }
            watchdog.request(folder -> reply.accept(
                    folder != null ? "Saved to " + folder : "Could not be saved, see the log."));
            return true;
        }
        if (args.length != 1 || !args[0].equalsIgnoreCase("heap")) {
            return false;
        }
        if (exporter == null) {
            reply.accept("Metrics are off: set metrics.url in config.yml");
            return true;
        }
        exporter.scanHeap((classes, sent) -> {
            for (HeapClasses.Entry e : classes.subList(0, Math.min(10, classes.size()))) {
                reply.accept(String.format("%,10.1f MB  %,12d  %s", e.bytes / 1048576.0, e.instances, e.name));
            }
            reply.accept(sent ? "Sent to Grafana." : "Could not be sent to Grafana, see the log.");
        });
        return true;
    }

    public void stop() {
        if (watchdog != null) {
            watchdog.stop();
            crashDetector.stoppedNormally();
        }
        if (logShipper != null) {
            logShipper.stop();
        }
        if (recording) {
            try {
                FlightRecorder.stop();
            } catch (Exception e) {
                log.warning("Could not stop the flight recorder: " + e);
            }
        }
        if (exporter != null) {
            exporter.stop();
        }
        if (jvm != null) {
            jvm.stop();
        }
        if (profiler != null) {
            profiler.stop();
        }
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (IOException e) {
            return "localhost";
        }
    }
}
