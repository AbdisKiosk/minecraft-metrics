package dev.minecraftmetrics.bungee;

import dev.minecraftmetrics.Config;
import dev.minecraftmetrics.MetricBatch;
import dev.minecraftmetrics.ProxyMetrics;
import net.md_5.bungee.api.ProxyServer;
import net.md_5.bungee.api.config.ListenerInfo;
import net.md_5.bungee.api.config.ServerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.ChatEvent;
import net.md_5.bungee.api.event.LoginEvent;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.PostLoginEvent;
import net.md_5.bungee.api.event.ProxyPingEvent;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.event.ServerConnectedEvent;
import net.md_5.bungee.api.event.ServerKickEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * BungeeCord has no event for a connection to a backend that fails. So this remembers each attempt, and counts it as
 * failed if the player leaves or is sent elsewhere first, or if nothing happened for too long.
 */
public final class BungeeMetrics extends ProxyMetrics implements Listener {

    private static final byte LAST = Byte.MAX_VALUE;
    private static final long SECOND = 1_000_000_000L;
    private static final long GIVE_UP = 35 * SECOND; // BungeeCord does so after 5 s to connect and 30 s to log in

    private final ProxyServer proxy;
    // Player -> backend -> when. Guarded by itself.
    private final Map<UUID, Map<String, Long>> attempts = new HashMap<UUID, Map<String, Long>>();

    BungeeMetrics(Config config, ProxyServer proxy) {
        super(config);
        this.proxy = proxy;
    }

    @Override
    protected int maxPlayers() {
        int limit = proxy.getConfig().getPlayerLimit();
        if (limit > 0) {
            return limit;
        }
        for (ListenerInfo listener : proxy.getConfig().getListeners()) {
            return listener.getMaxPlayers(); // what the server list shows
        }
        return 0;
    }

    @Override
    protected int plugins() {
        return proxy.getPluginManager().getPlugins().size();
    }

    @Override
    protected Collection<Integer> playerPings() {
        Collection<Integer> pings = new ArrayList<Integer>();
        for (ProxiedPlayer player : proxy.getPlayers()) {
            pings.add(player.getPing());
        }
        return pings;
    }

    @Override
    protected Map<String, Integer> backends() {
        Map<String, Integer> players = new HashMap<String, Integer>();
        // A copy, as plugins may add servers at any moment.
        for (ServerInfo server : new ArrayList<ServerInfo>(proxy.getServers().values())) {
            players.put(server.getName(), server.getPlayers().size());
        }
        return players;
    }

    @Override
    protected void ping(String backend, Consumer<Boolean> callback) {
        ServerInfo server = proxy.getServerInfo(backend);
        if (server == null) {
            callback.accept(false);
        } else {
            server.ping((ping, error) -> callback.accept(error == null));
        }
    }

    @Override
    public void collect(MetricBatch out) {
        long now = System.nanoTime();
        synchronized (attempts) {
            Iterator<Map<String, Long>> players = attempts.values().iterator();
            while (players.hasNext()) {
                Map<String, Long> attempt = players.next();
                for (Iterator<Map.Entry<String, Long>> i = attempt.entrySet().iterator(); i.hasNext(); ) {
                    Map.Entry<String, Long> e = i.next();
                    if (now - e.getValue() > GIVE_UP) {
                        i.remove();
                        connectFailed(e.getKey());
                    }
                }
                if (attempt.isEmpty()) {
                    players.remove();
                }
            }
        }
        super.collect(out);
    }

    @EventHandler(priority = LAST)
    public void onConnect(ServerConnectEvent event) {
        ProxiedPlayer player = event.getPlayer();
        String target = event.getTarget().getName();
        if (event.isCancelled() || player.getServer() != null && player.getServer().getInfo().equals(event.getTarget())) {
            return;
        }
        long now = System.nanoTime();
        synchronized (attempts) {
            Map<String, Long> attempt = attempts.computeIfAbsent(player.getUniqueId(), id -> new HashMap<String, Long>());
            if (event.getReason() == ServerConnectEvent.Reason.LOBBY_FALLBACK) {
                failAll(attempt);
            }
            Long before = attempt.get(target);
            if (before != null && now - before < SECOND) {
                return; // clicked twice, BungeeCord ignores the second
            }
            if (before != null) {
                connectFailed(target);
            }
            attempt.put(target, now);
        }
    }

    @EventHandler(priority = LAST)
    public void onConnected(ServerConnectedEvent event) {
        String backend = event.getServer().getInfo().getName();
        finish(event.getPlayer(), backend);
        connected(backend);
    }

    @EventHandler(priority = LAST)
    public void onKick(ServerKickEvent event) {
        String backend = event.getKickedFrom().getName();
        if (event.getState() == ServerKickEvent.State.CONNECTING) { // full, whitelisted, banned...
            finish(event.getPlayer(), backend);
            connectFailed(backend);
        } else {
            kicked(backend);
        }
    }

    private void finish(ProxiedPlayer player, String backend) {
        synchronized (attempts) {
            Map<String, Long> attempt = attempts.get(player.getUniqueId());
            if (attempt != null && attempt.remove(backend) != null && attempt.isEmpty()) {
                attempts.remove(player.getUniqueId());
            }
        }
    }

    private void failAll(Map<String, Long> attempt) {
        for (String backend : attempt.keySet()) {
            connectFailed(backend);
        }
        attempt.clear();
    }

    @EventHandler(priority = LAST)
    public void onLogin(LoginEvent event) {
        events.logins.incrementAndGet();
    }

    @EventHandler(priority = LAST)
    public void onJoin(PostLoginEvent event) {
        events.joins.incrementAndGet();
    }

    @EventHandler(priority = LAST)
    public void onQuit(PlayerDisconnectEvent event) {
        events.quits.incrementAndGet();
        synchronized (attempts) {
            Map<String, Long> attempt = attempts.remove(event.getPlayer().getUniqueId());
            if (attempt != null) {
                failAll(attempt);
            }
        }
    }

    @EventHandler(priority = LAST)
    public void onChat(ChatEvent event) {
        if (!event.isCancelled() && !event.isCommand() && event.getSender() instanceof ProxiedPlayer) {
            events.chats.incrementAndGet();
        }
    }

    @EventHandler(priority = LAST)
    public void onPing(ProxyPingEvent event) {
        events.pings.incrementAndGet();
    }
}
