package dev.minecraftmetrics;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Memory of the machine, or of the container if that has less.
 *
 * Linux shows a container the memory of the whole machine in /proc/meminfo. Its own limit is in the cgroup files, which
 * have other names in version 1 and 2. A limit can also be on a parent group, so all of them are checked.
 */
final class Memory {

    final long limit;
    final long available;

    private Memory(long limit, long available) {
        this.limit = limit;
        this.available = available;
    }

    /**
     * @param root         "/", except in tests
     * @param javaLimit    what Java reports. Newer versions already know about containers, Java 8 often does not
     * @param javaFree     used if this is not Linux
     */
    static Memory read(File root, long javaLimit, long javaFree) {
        // Java's own "free" excludes the disk cache on Linux, so it always looks as if memory has run out.
        long machineFree = kilobytes(new File(root, "proc/meminfo"), "MemAvailable:");
        Memory memory = new Memory(javaLimit, machineFree >= 0 ? machineFree : javaFree);
        for (String line : lines(new File(root, "proc/self/cgroup"))) { // "0::/path" or "9:memory:/path"
            String[] parts = line.split(":", 3);
            if (parts.length < 3) {
                continue;
            }
            boolean v2 = parts[1].isEmpty();
            if (!v2 && !("," + parts[1] + ",").contains(",memory,")) {
                continue;
            }
            File top = new File(root, v2 ? "sys/fs/cgroup" : "sys/fs/cgroup/memory");
            // Inside a container the path can be the one outside it. Then only the top folder exists here.
            for (File path = new File(parts[2]); path != null; path = path.getParentFile()) {
                memory = memory.within(new File(top, path.getPath()), v2);
            }
        }
        return memory;
    }

    private Memory within(File group, boolean v2) {
        long groupLimit = number(new File(group, v2 ? "memory.max" : "memory.limit_in_bytes"));
        long used = number(new File(group, v2 ? "memory.current" : "memory.usage_in_bytes"));
        if (groupLimit <= 0 || used < 0) {
            return this; // no limit here
        }
        // The disk cache counts as used, but is given up when something else needs the memory.
        String prefix = v2 ? "" : "total_";
        for (String line : lines(new File(group, "memory.stat"))) {
            if (line.startsWith(prefix + "active_file ") || line.startsWith(prefix + "inactive_file ")) {
                used -= Long.parseLong(line.substring(line.indexOf(' ') + 1).trim());
            }
        }
        long left = Math.max(0, groupLimit - Math.max(0, used));
        return new Memory(Math.min(limit, groupLimit), Math.min(available, left));
    }

    /** @return the bytes on this line of a Linux status file, -1 if there is none */
    static long kilobytes(File file, String key) {
        for (String line : lines(file)) {
            if (line.startsWith(key)) {
                return Long.parseLong(line.replaceAll("\\D", "")) * 1024;
            }
        }
        return -1;
    }

    /** @return -1 if there is no such file, or it says "max" */
    private static long number(File file) {
        for (String line : lines(file)) {
            return line.matches("\\d{1,19}") ? Long.parseLong(line) : -1;
        }
        return -1;
    }

    private static Iterable<String> lines(File file) {
        try {
            return Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException e) { // not Linux, or not this cgroup version
            return java.util.Collections.<String>emptyList();
        }
    }
}
