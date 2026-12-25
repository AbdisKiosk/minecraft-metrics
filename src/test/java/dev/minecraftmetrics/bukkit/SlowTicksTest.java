package dev.minecraftmetrics.bukkit;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;

public class SlowTicksTest {

    @Test
    public void slowTickTreeMergesStacks() {
        StackTraceElement run = new StackTraceElement("Main", "run", null, 1);
        StackTraceElement a = new StackTraceElement("P", "a", null, 1);
        StackTraceElement b = new StackTraceElement("P", "b", null, 1);
        assertEquals(" 100% Main.run\n  75%   P.a\n  25%   P.b\n", SlowTicks.tree(Arrays.asList(
                new StackTraceElement[]{a, run}, new StackTraceElement[]{b, run},
                new StackTraceElement[]{a, run}, new StackTraceElement[]{a, run})));
    }
}
