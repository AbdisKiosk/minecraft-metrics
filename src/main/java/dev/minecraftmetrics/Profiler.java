package dev.minecraftmetrics;

import io.pyroscope.http.Format;
import io.pyroscope.javaagent.EventType;
import io.pyroscope.javaagent.PyroscopeAgent;
import io.pyroscope.javaagent.api.Logger.Level;

import java.net.MalformedURLException;
import java.net.URL;
import java.time.Duration;
import java.util.Map;
import java.util.logging.Logger;

/** Runs Grafana's Pyroscope agent (async-profiler) inside the server. */
final class Profiler {

    private final Logger log;
    private String host;
    private boolean started;
    private volatile String lastError;
    private volatile Thread uploader;

    // Uploader thread only.
    private boolean attempted;
    private boolean attemptFailed;
    private boolean uploadsFailing;

    Profiler(Logger log) {
        this.log = log;
    }

    void start(Config config, String serviceName, Map<String, String> labels)
            throws MalformedURLException {
        if (PyroscopeAgent.isStarted()) {
            log.info("Pyroscope is already running through -javaagent, leaving it alone");
            return;
        }
        host = new URL(config.getString("url", "")).getHost();
        String allocation = config.getString("allocation", "");
        String lock = config.getString("lock", "");
        boolean java8 = System.getProperty("java.specification.version").startsWith("1.");
        boolean live = config.getBoolean("live-heap", true) && !allocation.isEmpty() && !java8;

        if (tryStart(config, serviceName, labels, allocation, lock, live)) {
            return;
        }
        // Allocation profiling on Java 8 needs JVM debug symbols, which many builds lack.
        if (!allocation.isEmpty()) {
            String reason = lastError;
            if (tryStart(config, serviceName, labels, "", lock, false)) {
                log.warning("Allocation profiling is not available on this JVM, continuing without it: " + reason);
                return;
            }
        }
        log.warning("Profiling is off, it could not be started: " + lastError);
    }

    private boolean tryStart(Config config, String serviceName, Map<String, String> labels,
                             String allocation, String lock, boolean live) {
        lastError = null;
        io.pyroscope.javaagent.config.Config.Builder builder = new io.pyroscope.javaagent.config.Config.Builder()
                .setApplicationName(serviceName)
                .setLabels(labels)
                .setServerAddress(config.getString("url", ""))
                .setFormat(Format.JFR)
                .setProfilingEvent(EventType.fromId(config.getString("event", "itimer")))
                .setProfilingAlloc(allocation)
                .setProfilingLock(lock)
                .setAllocLive(live)
                // The native library prints straight to the console, by default a warning on every upload on Java 8.
                .setAPLogLevel("error")
                .setUploadInterval(Duration.ofSeconds(Math.max(1, config.getInt("upload-interval-seconds", 15))));
        if (!config.getString("username", "").isEmpty()) {
            builder.setBasicAuthUser(config.getString("username", ""));
            builder.setBasicAuthPassword(config.getString("password", ""));
        }
        if (!config.getString("tenant-id", "").isEmpty()) {
            builder.setTenantID(config.getString("tenant-id", ""));
        }
        PyroscopeAgent.start(new PyroscopeAgent.Options.Builder(builder.build()).setLogger(this::agentLog).build());
        // The agent reports start failures only through its logger.
        started = lastError == null && PyroscopeAgent.isStarted();
        if (started) {
            log.info("Profiling to " + host); // not the whole url, it could hold a password
        } else if (PyroscopeAgent.isStarted()) { // stopping an agent that is not running logs an error
            PyroscopeAgent.stop();
        }
        return started;
    }

    /** The agent reports everything it does only here, so its messages also tell whether uploads work. */
    private void agentLog(Level level, String message, Object... args) {
        if (message.equals("Uploading started")) {
            uploader = Thread.currentThread();
        } else if (message.startsWith("Upload attempt")) {
            if (attempted && !attemptFailed && uploadsFailing) {
                uploadsFailing = false;
                log.info("Pyroscope: uploading works again");
            }
            attempted = true;
            attemptFailed = false;
        }
        // The lower levels are noise, and one of them prints the whole config including the password.
        if (level != Level.ERROR && level != Level.WARN) {
            return;
        }
        String text = args == null || args.length == 0 ? message : String.format(message, args);
        if (message.startsWith("Error uploading") || message.startsWith("Gave up uploading")) {
            // Every attempt fails while the backend is down. Log only the first one.
            attemptFailed = true;
            if (!uploadsFailing && started) {
                uploadsFailing = true;
                log.warning("Pyroscope (will keep trying): " + text);
            }
            return;
        }
        if (level == Level.ERROR) {
            lastError = text;
        }
        if (started) {
            log.warning("Pyroscope: " + text);
        }
    }

    void stop() {
        if (!started) {
            return;
        }
        started = false;
        Thread thread = uploader;
        PyroscopeAgent.stop();
        if (thread == null) {
            return;
        }
        // An upload to a hanging backend can outlive the plugin. It then fails on the plugin's closed jar, harmlessly.
        thread.setUncaughtExceptionHandler((t, e) -> { });
        try {
            thread.join(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
