package dev.minecraftmetrics.bukkit;

import dev.minecraftmetrics.EventCounts;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerListPingEvent;

/** Counts player events. Some of them fire outside the main thread. */
final class EventMetrics implements Listener {

    final EventCounts counts = new EventCounts();

    // Not PlayerLoginEvent: listening to it makes newer Paper versions turn off part of their login handling.
    @EventHandler(priority = EventPriority.MONITOR)
    public void onLogin(AsyncPlayerPreLoginEvent event) {
        counts.logins.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        counts.joins.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        counts.quits.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        counts.chats.incrementAndGet();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPing(ServerListPingEvent event) {
        counts.pings.incrementAndGet();
    }
}
