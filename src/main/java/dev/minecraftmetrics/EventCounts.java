package dev.minecraftmetrics;

import java.util.concurrent.atomic.AtomicLong;

/** Player events, with the same names on every platform. */
public final class EventCounts implements MetricSource {

    public final AtomicLong logins = new AtomicLong();
    public final AtomicLong joins = new AtomicLong();
    public final AtomicLong quits = new AtomicLong();
    public final AtomicLong chats = new AtomicLong();
    public final AtomicLong pings = new AtomicLong();

    @Override
    public void collect(MetricBatch out) {
        out.counter("minecraft.events.login", "", logins.get());
        out.counter("minecraft.events.join", "", joins.get());
        out.counter("minecraft.events.quit", "", quits.get());
        out.counter("minecraft.events.chat", "", chats.get());
        out.counter("minecraft.events.ping", "", pings.get());
    }
}
