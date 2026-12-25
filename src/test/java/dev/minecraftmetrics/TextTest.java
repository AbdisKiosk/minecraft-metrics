package dev.minecraftmetrics;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;

public class TextTest {

    @Test
    public void stackTracesStayWithTheirLine() {
        assertEquals(Arrays.asList("[12:00 INFO]: a", "[12:01 ERROR]: b\njava.lang.Error\n\tat x", "[12:02 INFO]: c"),
                LogShipper.logEntries("[12:00 INFO]: a\n[12:01 ERROR]: b\njava.lang.Error\n\tat x\r\n[12:02 INFO]: c\n"));
    }

    @Test
    public void understandsTheLogOfBungeeCord() {
        assertEquals(Arrays.asList("12:00:00 [INFO] a", "12:00:01 [SEVERE] b\njava.lang.Error\n\tat x"),
                LogShipper.logEntries("12:00:00 [INFO] a\n12:00:01 [SEVERE] b\njava.lang.Error\n\tat x\n"));
    }
}
