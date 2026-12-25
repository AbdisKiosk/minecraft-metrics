package dev.minecraftmetrics.velocity;

import com.velocitypowered.api.event.PostOrder;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.LoginEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.minecraftmetrics.Config;
import dev.minecraftmetrics.ProxyMetrics;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

public final class VelocityMetrics extends ProxyMetrics {

    private final ProxyServer proxy;
    // Velocity also reports a disconnect for players who never got in.
    private final Set<Player> joined = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    VelocityMetrics(Config config, ProxyServer proxy) {
        super(config);
        this.proxy = proxy;
    }

    @Override
    protected int maxPlayers() {
        return proxy.getConfiguration().getShowMaxPlayers();
    }

    @Override
    protected int plugins() {
        // Newer versions list Velocity itself as a plugin too.
        return (int) proxy.getPluginManager().getPlugins().stream()
                .filter(plugin -> !plugin.getDescription().getId().equals("velocity")).count();
    }

    @Override
    protected Collection<Integer> playerPings() {
        Collection<Integer> pings = new ArrayList<>();
        for (Player player : proxy.getAllPlayers()) {
            pings.add((int) player.getPing());
        }
        return pings;
    }

    @Override
    protected Map<String, Integer> backends() {
        Map<String, Integer> players = new HashMap<>();
        for (RegisteredServer server : proxy.getAllServers()) {
            players.put(server.getServerInfo().getName(), server.getPlayersConnected().size());
        }
        return players;
    }

    @Override
    protected void ping(String backend, Consumer<Boolean> callback) {
        Optional<RegisteredServer> server = proxy.getServer(backend);
        if (server.isPresent()) {
            server.get().ping().whenComplete((ping, error) -> callback.accept(error == null));
        } else {
            callback.accept(false);
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void onConnected(ServerConnectedEvent event) {
        connected(event.getServer().getServerInfo().getName());
    }

    /** Also fires when a backend cannot be reached at all. */
    @Subscribe(order = PostOrder.LAST)
    public void onKick(KickedFromServerEvent event) {
        String backend = event.getServer().getServerInfo().getName();
        // Not kickedDuringServerConnect(): that is false for a player's first server.
        boolean wasOnIt = event.getPlayer().getCurrentServer()
                .filter(current -> current.getServerInfo().getName().equals(backend)).isPresent();
        if (!wasOnIt) {
            connectFailed(backend);
        } else if (event.getServerKickReason().isPresent()) { // otherwise the connection was lost
            kicked(backend);
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void onLogin(LoginEvent event) {
        events.logins.incrementAndGet();
    }

    @Subscribe(order = PostOrder.LAST)
    public void onJoin(PostLoginEvent event) {
        joined.add(event.getPlayer());
        events.joins.incrementAndGet();
    }

    @Subscribe(order = PostOrder.LAST)
    public void onQuit(DisconnectEvent event) {
        if (joined.remove(event.getPlayer())) {
            events.quits.incrementAndGet();
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void onChat(PlayerChatEvent event) {
        if (event.getResult().isAllowed()) {
            events.chats.incrementAndGet();
        }
    }

    @Subscribe(order = PostOrder.LAST)
    public void onPing(ProxyPingEvent event) {
        events.pings.incrementAndGet();
    }
}
