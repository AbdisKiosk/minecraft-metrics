package dev.minecraftmetrics;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends text to Grafana Loki: the server log, slow ticks and incidents.
 *
 * It follows the files on disk and remembers how far it got, so nothing is lost while Loki is down, and what an
 * earlier run could not send (because the server crashed) is sent after the restart.
 */
public final class LogShipper implements Runnable {

    static final String SENT_FILE = "sent.properties";
    public static final String SLOW_TICKS_FILE = "slow-ticks.txt";

    private static final int MAX_READ = 512 * 1024;
    private static final int MAX_ENTRY = 60_000; // characters, Loki refuses entries over 256 KB
    // Survives /reload, but not a restart, when the server starts a new log file.
    private static final String LOG_POSITION = "minecraftmetrics.log.position";
    private static final Pattern LEVEL = Pattern.compile("^.{0,80}?\\b(INFO|WARN|WARNING|ERROR|FATAL|SEVERE)\\b");

    // "[12:00:00 INFO]: ..." or on BungeeCord "12:00:00 [INFO] ..."
    private static final Pattern ENTRY = Pattern.compile("\\[|\\d\\d:\\d\\d:\\d\\d ");

    private final Logger log;
    private final HttpPush push;
    private final String service;
    private final String instance;
    private final File serverLog; // null = do not send
    private final File serverLogSent; // null = the log starts again with every restart
    private final File dataFolder;
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "MinecraftMetrics log shipper");
        thread.setDaemon(true);
        return thread;
    });
    private Boolean healthy; // null until the first attempt
    private long lastNanos;

    LogShipper(Platform platform, HttpPush push, String service, String instance, boolean sendServerLog)
            throws IOException {
        this.log = platform.logger();
        this.push = push;
        this.service = service;
        this.instance = instance;
        this.dataFolder = platform.dataFolder();
        this.serverLog = sendServerLog ? platform.serverLog() : null;
        this.serverLogSent = sendServerLog && platform.appendsToServerLog()
                ? new File(dataFolder, "server-log-" + SENT_FILE) : null;
        if (serverLogSent != null && !serverLogSent.exists()) {
            // The first time, do not send the log of all earlier runs as if it were new.
            setLogPosition(serverLog.length());
        }
    }

    void start() {
        executor.scheduleWithFixedDelay(this, 1, 2, TimeUnit.SECONDS);
    }

    /** Sends what is left, but does not hold up the shutdown for long. */
    void stop() {
        executor.execute(this);
        executor.shutdown();
        try {
            if (!executor.awaitTermination(2, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void run() {
        try {
            sendIncidents(); // first, they matter most
            sendFollowed(new File(dataFolder, SLOW_TICKS_FILE), new File(dataFolder, "slow-ticks-" + SENT_FILE));
            sendServerLog();
            if (Boolean.FALSE.equals(healthy)) {
                log.info("Sending logs to " + push.host() + " works again");
            }
            healthy = true;
        } catch (Exception e) {
            if (!Boolean.FALSE.equals(healthy) && !executor.isShutdown()) {
                log.warning("Could not send logs to " + push.host() + " (will keep trying): " + e);
            }
            healthy = false;
        }
    }

    private void sendServerLog() throws IOException {
        if (serverLog == null) {
            return;
        }
        while (true) {
            long position = logPosition();
            if (position > serverLog.length()) {
                position = 0; // the server started a new file
            }
            String text = read(serverLog, position, true);
            if (text.isEmpty()) {
                return;
            }
            Map<String, List<String>> byLevel = new LinkedHashMap<String, List<String>>();
            for (String entry : logEntries(text)) {
                Matcher matcher = LEVEL.matcher(entry);
                String level = matcher.find() ? matcher.group(1).toLowerCase().replace("warning", "warn") : "info";
                List<String> entries = byLevel.get(level);
                if (entries == null) {
                    entries = new ArrayList<String>();
                    byLevel.put(level, entries);
                }
                entries.add(entry);
            }
            send("server-log", "level", byLevel);
            setLogPosition(position + text.getBytes(StandardCharsets.UTF_8).length);
        }
    }

    private long logPosition() throws IOException {
        return serverLogSent == null ? Long.getLong(LOG_POSITION, 0)
                : Long.parseLong(load(serverLogSent).getProperty(serverLog.getName(), "0"));
    }

    private void setLogPosition(long position) throws IOException {
        if (serverLogSent == null) {
            System.setProperty(LOG_POSITION, Long.toString(position));
            return;
        }
        Properties sent = new Properties();
        sent.setProperty(serverLog.getName(), Long.toString(position));
        store(sent, serverLogSent);
    }

    /** A stack trace belongs to the line before it. */
    static List<String> logEntries(String text) {
        List<String> entries = new ArrayList<String>();
        for (String line : text.split("\r?\n")) {
            int last = entries.size() - 1;
            if (last >= 0 && !ENTRY.matcher(line).lookingAt() && entries.get(last).length() + line.length() < MAX_ENTRY) {
                entries.set(last, entries.get(last) + '\n' + line);
            } else if (!line.isEmpty()) {
                entries.add(line);
            }
        }
        return entries;
    }

    private void sendIncidents() throws IOException {
        File[] incidents = new File(dataFolder, Incidents.FOLDER).listFiles(File::isDirectory);
        if (incidents == null) {
            return;
        }
        Arrays.sort(incidents);
        for (File incident : incidents) {
            File[] files = incident.listFiles((dir, name) -> name.endsWith(".txt") || name.endsWith(".log"));
            if (files == null) {
                continue;
            }
            Arrays.sort(files); // "summary.txt" is the first Incidents writes, "threads" follow seconds later
            File sent = new File(incident, SENT_FILE);
            for (File file : files) {
                sendFollowed(file, sent);
            }
        }
    }

    /** Sends what was added to a file since last time. */
    private void sendFollowed(File file, File sentFile) throws IOException {
        Properties sent = load(sentFile);
        long position = Long.parseLong(sent.getProperty(file.getName(), "0"));
        if (position > file.length()) {
            position = 0;
        }
        while (position < file.length()) {
            String text = read(file, position, false);
            if (text.isEmpty()) {
                return;
            }
            boolean slowTick = file.getName().equals(SLOW_TICKS_FILE);
            String folder = file.getParentFile().getName();
            // The name of the incident is in every entry, so that searching for it finds all of them.
            String heading = slowTick ? "" : folder + "  " + file.getName() + ": \n";
            String[] parts = file.getName().startsWith("threads-") || slowTick
                    ? text.split("\n\n+") : new String[]{text}; // one entry per thread
            List<String> entries = new ArrayList<String>();
            for (String part : parts) {
                for (int i = 0; i < part.length(); i += MAX_ENTRY) {
                    entries.add(heading + part.substring(i, Math.min(part.length(), i + MAX_ENTRY)));
                }
            }
            Map<String, List<String>> byKind = new LinkedHashMap<String, List<String>>();
            byKind.put(slowTick ? "slow-tick" : folder.replaceFirst("^[\\d_-]+", ""), entries);
            send(slowTick ? "slow-tick" : file.getName().equals("summary.txt") ? "incident" : "incident-details",
                    "kind", byKind);
            position += text.getBytes(StandardCharsets.UTF_8).length;
            sent.setProperty(file.getName(), Long.toString(position));
            store(sent, sentFile);
        }
    }

    private static void store(Properties sent, File file) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            sent.store(out, "How much of each file has been sent to Loki");
        }
    }

    private static Properties load(File file) throws IOException {
        Properties properties = new Properties();
        if (file.exists()) {
            try (InputStream in = new FileInputStream(file)) {
                properties.load(in);
            }
        }
        return properties;
    }

    /** Reads complete lines only, as the last one may still be being written. */
    private static String read(File file, long position, boolean keepUnfinished) throws IOException {
        if (!file.exists()) {
            return "";
        }
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            byte[] bytes = new byte[(int) Math.min(MAX_READ, Math.max(0, in.length() - position))];
            in.seek(position);
            in.readFully(bytes);
            int end = bytes.length;
            while (end > 0 && bytes[end - 1] != '\n') {
                end--;
            }
            if (end == 0 && (!keepUnfinished || bytes.length == MAX_READ)) {
                end = bytes.length;
            }
            // ISO-8859-1 maps bytes one to one, so it shows whether decoding as UTF-8 would change the length.
            String text = new String(bytes, 0, end, StandardCharsets.UTF_8);
            return text.getBytes(StandardCharsets.UTF_8).length == end
                    ? text : new String(bytes, 0, end, StandardCharsets.US_ASCII).replace('\uFFFD', '?');
        }
    }

    private void send(String source, String label, Map<String, List<String>> entriesByLabel) throws IOException {
        StringBuilder json = new StringBuilder("{\"streams\":[");
        String separator = "";
        for (Map.Entry<String, List<String>> e : entriesByLabel.entrySet()) {
            json.append(separator).append("{\"stream\":{\"service_name\":").append(MetricBatch.quote(service))
                    .append(",\"instance\":").append(MetricBatch.quote(instance))
                    .append(",\"source\":").append(MetricBatch.quote(source))
                    .append(",\"").append(label).append("\":").append(MetricBatch.quote(e.getKey()))
                    .append("},\"values\":[");
            separator = "";
            for (String entry : e.getValue()) {
                // Unique and increasing, so that Loki keeps the order.
                lastNanos = Math.max(lastNanos + 1, System.currentTimeMillis() * 1_000_000);
                json.append(separator).append("[\"").append(lastNanos).append("\",")
                        .append(MetricBatch.quote(entry)).append(']');
                separator = ",";
            }
            json.append("]}");
            separator = ",";
        }
        try {
            push.send(json.append("]}").toString());
        } catch (HttpPush.RejectedException e) {
            // Skip it, otherwise it would hold up everything after it forever.
            log.warning("Loki refused some text, it is skipped: " + e.getMessage());
        }
    }
}
