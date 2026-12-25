package dev.minecraftmetrics;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Predicate;

/**
 * The server's Netty threads, which handle all player connections. Netty is only used through reflection, because
 * there is no API for these threads and some servers have moved Netty to another package.
 */
public final class NettyLoops {

    private final List<Iterable<?>> groups;
    private final Method inEventLoop;

    private NettyLoops(List<Iterable<?>> groups, Method inEventLoop) {
        this.groups = groups;
        this.inEventLoop = inEventLoop;
    }

    /** @param groups Netty's EventLoopGroups. @return null if there are none */
    public static NettyLoops of(List<?> groups) throws ReflectiveOperationException {
        if (groups.isEmpty()) {
            return null;
        }
        List<Iterable<?>> iterables = new ArrayList<Iterable<?>>();
        for (Object group : groups) {
            iterables.add((Iterable<?>) group);
        }
        Class<?> executor = Class.forName("io.netty.util.concurrent.EventExecutor", false,
                groups.get(0).getClass().getClassLoader());
        return new NettyLoops(iterables, executor.getMethod("inEventLoop", Thread.class));
    }

    /** Uses all fields of this object that hold an EventLoopGroup. */
    public static NettyLoops inFieldsOf(Object owner) throws ReflectiveOperationException {
        Class<?> group = Class.forName("io.netty.channel.EventLoopGroup", false, owner.getClass().getClassLoader());
        return of(fieldValues(owner, group::isAssignableFrom));
    }

    /** The values, other than null, of all fields with a matching type. */
    public static List<Object> fieldValues(Object target, Predicate<Class<?>> type) throws IllegalAccessException {
        List<Object> values = new ArrayList<Object>();
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (type.test(field.getType())) {
                    try {
                        field.setAccessible(true);
                    } catch (RuntimeException e) { // InaccessibleObjectException, for a superclass in Java itself
                        continue;
                    }
                    Object value = field.get(target);
                    if (value != null) {
                        values.add(value);
                    }
                }
            }
        }
        return values;
    }

    /** Netty starts its threads when first used. @return the executor of this thread, null if it is not Netty's */
    Executor executorOf(Thread thread) throws ReflectiveOperationException {
        for (Iterable<?> group : groups) {
            for (Object loop : group) {
                if ((Boolean) inEventLoop.invoke(loop, thread)) {
                    return (Executor) loop;
                }
            }
        }
        return null;
    }
}
