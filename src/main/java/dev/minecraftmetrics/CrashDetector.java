package dev.minecraftmetrics;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * Notices after a restart that the server crashed. A file marks the server as running, and is removed when it stops
 * normally. Its modification time is the last sign of life.
 */
final class CrashDetector {

    private static final int LOG_LINES = 300;

    private final File running;
    private final File started; // kept after stopping, to tell new crash reports from old ones

    CrashDetector(File dataFolder) {
        this.running = new File(dataFolder, "server-running");
        this.started = new File(dataFolder, "last-start");
    }

    /** @return the incident folder, or null if the last run ended well */
    File check(Incidents incidents, File serverLog, boolean sameLog) throws IOException {
        long lastStart = started.lastModified(); // 0 the first time
        long lastSign = running.lastModified();
        List<File> reports = new ArrayList<File>();
        if (lastStart > 0) {
            addNewer(reports, new File("crash-reports"), ".*\\.txt", lastStart);
            addNewer(reports, new File("."), "hs_err_pid\\d+\\.(log|jfr)", lastStart);
        }
        File incident = null;
        if (lastSign > 0 || !reports.isEmpty()) {
            StringBuilder reason = new StringBuilder(lastSign > 0
                    ? "The server did not shut down normally. Last sign of life: " + new Date(lastSign)
                    : "The server crashed, but still shut down in an orderly way");
            if (reports.isEmpty()) {
                reason.append("\n\nThere is no crash report, so it was probably killed from outside: by Linux because the"
                        + " machine\nor container ran out of memory (compare process_memory_usage_bytes with the limit),"
                        + " by the\nhosting panel, or by a power failure.");
            } else {
                reason.append("\n\nCrash reports:");
                for (File report : reports) {
                    reason.append("\n  ").append(report.getPath()).append(": ").append(headline(report));
                }
            }
            incident = incidents.writeCrash(reason.toString(), reports, sameLog
                    ? tail(new FileInputStream(serverLog), LOG_LINES) : lastLogLines(serverLog));
        }
        touch(started);
        touch(running);
        return incident;
    }

    void alive() {
        running.setLastModified(System.currentTimeMillis());
    }

    void stoppedNormally() {
        running.delete();
    }

    private static void touch(File file) throws IOException {
        Files.write(file.toPath(), new byte[0]);
        file.setLastModified(System.currentTimeMillis());
    }

    private static void addNewer(List<File> out, File folder, String pattern, long since) {
        File[] files = folder.listFiles((dir, name) -> name.matches(pattern));
        if (files != null) {
            for (File file : files) {
                if (file.lastModified() > since) {
                    out.add(file);
                }
            }
        }
    }

    /** "Description: Exception in server tick loop" or "#  SIGSEGV (0xb) at pc=...". */
    private static String headline(File report) throws IOException {
        if (report.getName().endsWith(".jfr")) {
            return "flight recording of the minutes before";
        }
        for (String line : tail(new FileInputStream(report), Integer.MAX_VALUE)) {
            if (line.startsWith("Description:") || line.matches("#\\s+(SIG|EXCEPTION|Internal Error|Out of Memory"
                    + "|There is insufficient memory|fatal error).*")) {
                return line.replaceFirst("^(Description:|#)\\s*", "");
            }
        }
        return "";
    }

    /** The server has already packed the log of the last run into the newest .gz file. */
    private static List<String> lastLogLines(File serverLog) throws IOException {
        File newest = null;
        File[] files = serverLog.getParentFile().listFiles((dir, name) -> name.endsWith(".log.gz")
                && !name.startsWith("debug"));
        if (files != null) {
            for (File file : files) {
                if (newest == null || file.lastModified() > newest.lastModified()) {
                    newest = file;
                }
            }
        }
        return newest == null ? Collections.<String>emptyList()
                : tail(new GZIPInputStream(new FileInputStream(newest)), LOG_LINES);
    }

    private static List<String> tail(InputStream in, int lines) throws IOException {
        ArrayDeque<String> last = new ArrayDeque<String>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                last.add(line);
                if (last.size() > lines) {
                    last.remove();
                }
            }
        }
        return new ArrayList<String>(last);
    }
}
