package dev.minecraftmetrics;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;

public class MemoryTest {

    private static final long GB = 1L << 30;

    @Rule
    public final TemporaryFolder root = new TemporaryFolder();

    private void file(String path, String text) throws IOException {
        File file = new File(root.getRoot(), path);
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private void check(long javaLimit, long limit, long available) {
        Memory memory = Memory.read(root.getRoot(), javaLimit, 5);
        assertEquals(limit, memory.limit);
        assertEquals(available, memory.available);
    }

    @Test
    public void withoutContainerIsTheMachine() throws IOException {
        check(64 * GB, 64 * GB, 5);
        file("proc/meminfo", "MemTotal: 67108864 kB\nMemAvailable:   31457280 kB\n");
        file("proc/self/cgroup", "0::/user.slice/x\n");
        file("sys/fs/cgroup/user.slice/x/memory.max", "max\n");
        file("sys/fs/cgroup/user.slice/x/memory.current", "1000\n");
        check(64 * GB, 64 * GB, 30 * GB);
    }

    @Test
    public void containerWithCgroup2() throws IOException {
        file("proc/meminfo", "MemAvailable:   31457280 kB\n");
        file("proc/self/cgroup", "0::/\n");
        file("sys/fs/cgroup/memory.max", 7 * GB + "\n");
        file("sys/fs/cgroup/memory.current", 6 * GB + "\n");
        file("sys/fs/cgroup/memory.stat", "anon 5\nfile 9\ninactive_file " + GB + "\nactive_file " + GB + "\n");
        check(7 * GB, 7 * GB, 3 * GB);
    }

    @Test
    public void containerWithCgroup1AndOldJava() throws IOException {
        file("proc/meminfo", "MemAvailable:   31457280 kB\n");
        file("proc/self/cgroup", "11:cpu,cpuacct:/docker/abc\n9:memory:/docker/abc\n0::/system.slice\n");
        file("sys/fs/cgroup/memory/memory.limit_in_bytes", 7 * GB + "\n");
        file("sys/fs/cgroup/memory/memory.usage_in_bytes", 6 * GB + "\n");
        file("sys/fs/cgroup/memory/memory.stat", "inactive_file 1\ntotal_inactive_file " + GB + "\n");
        check(64 * GB, 7 * GB, 2 * GB);
        file("sys/fs/cgroup/memory/memory.limit_in_bytes", "9223372036854771712\n");
        check(64 * GB, 64 * GB, 30 * GB);
    }
}
