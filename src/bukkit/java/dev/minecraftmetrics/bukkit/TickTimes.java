package dev.minecraftmetrics.bukkit;

import org.bukkit.Server;

import java.lang.reflect.Field;

/**
 * Reads the server's ring buffer with the duration of its last 100 ticks, in nanoseconds.
 *
 * It is a long[100] field in MinecraftServer whose name differs per version ("h", "tickTimesNanos", ...), so it is
 * found by its shape. Paper's Server#getTickTimes is no replacement: since 1.21 it covers the last 5 seconds instead
 * of the last 100 ticks, which would miss ticks exactly when the server lags.
 */
final class TickTimes {

    static final int WINDOW = 100;

    private final Object minecraftServer;
    private final Field field;

    private TickTimes(Object minecraftServer, Field field) {
        this.minecraftServer = minecraftServer;
        this.field = field;
    }

    /** @return null if this server does not offer tick times */
    static TickTimes find(Server server) {
        try {
            Object minecraftServer = server.getClass().getMethod("getServer").invoke(server);
            for (Class<?> c = minecraftServer.getClass(); c != null; c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (field.getType() == long[].class) {
                        field.setAccessible(true);
                        long[] value = (long[]) field.get(minecraftServer);
                        if (value != null && value.length == WINDOW) {
                            return new TickTimes(minecraftServer, field);
                        }
                    }
                }
            }
        } catch (ReflectiveOperationException ignored) {
            // reported as unavailable by the caller
        } catch (RuntimeException ignored) {
            // e.g. InaccessibleObjectException
        }
        return null;
    }

    long[] read() throws ReflectiveOperationException {
        return (long[]) field.get(minecraftServer);
    }
}
