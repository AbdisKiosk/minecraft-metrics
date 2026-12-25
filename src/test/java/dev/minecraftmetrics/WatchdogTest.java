package dev.minecraftmetrics;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class WatchdogTest {

    @Test
    public void threadsOfOnePoolShareAName() {
        assertEquals("Netty Epoll Server IO #*", Watchdog.groupName("Netty Epoll Server IO #12"));
        assertEquals("User Authenticator #*", Watchdog.groupName("User Authenticator #3"));
        assertEquals("x-*", Watchdog.groupName("x-f3d28cb0-7225-3cb1-baeb-2dadd2be89ae"));
    }
}
