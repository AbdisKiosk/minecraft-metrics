package dev.minecraftmetrics;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;

public class HeapClassesTest {

    @Test
    public void readsBothFormatsAndMergesGeneratedClasses() {
        List<HeapClasses.Entry> top = HeapClasses.parse(" num     #instances         #bytes  class name (module)\n"
                + "-------------------------------------------------------\n"
                + "   1:            10           1000  [B (java.base@21.0.13.1)\n"
                + "   2:             9            900  [[Ljava.lang.String;\n"
                + "   3:             2            300  a.B$$Lambda$12/0x00007f1234\n"
                + "   4:             1            200  a.B$$Lambda/0x00007f9999 (app@1)\n"
                + "   5:             1            100  a.C$Inner\n"
                + "   6:             3             50  a.D\n"
                + "Total            26           2550\n", 4);
        StringBuilder out = new StringBuilder();
        for (HeapClasses.Entry e : top) {
            out.append(e.name).append(' ').append(e.instances).append(' ').append(e.bytes).append('\n');
        }
        assertEquals("byte[] 10 1000\njava.lang.String[][] 9 900\na.B$$Lambda 3 500\na.C$Inner 1 100\n(other) 3 50\n",
                out.toString());
    }

    @Test
    public void scansThisJvm() throws Exception {
        HeapClasses classes = new HeapClasses(5, 0);
        classes.scan();
        assertEquals(6, classes.top().size());
    }
}
