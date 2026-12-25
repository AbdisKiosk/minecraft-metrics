package dev.minecraftmetrics.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.minecraftmetrics.Agent;
import dev.minecraftmetrics.Config;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** For Velocity. Named in velocity-plugin.json, which is written by hand so no annotation is needed here. */
public final class VelocityPlugin {

    // Not "minecraftmetrics": the proxy would take that away from the servers behind it.
    private static final String COMMAND = "minecraftmetricsproxy";

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataFolder;
    private Agent agent;

    @Inject
    public VelocityPlugin(ProxyServer proxy, Logger logger, @DataDirectory Path dataFolder) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataFolder = dataFolder;
    }

    @Subscribe
    public void onStart(ProxyInitializeEvent event) {
        Config config;
        try {
            config = Config.load(dataFolder.toFile());
        } catch (IOException e) {
            logger.error("Doing nothing, config.yml could not be read: {}", e.getMessage());
            return;
        }
        agent = new Agent(new VelocityPlatform(this, proxy, logger, dataFolder.toFile()));
        agent.start(config);
        CommandManager commands = proxy.getCommandManager();
        commands.register(commands.metaBuilder(COMMAND).build(), new SimpleCommand() {
            @Override
            public void execute(Invocation invocation) {
                if (!agent.command(invocation.arguments(), line -> invocation.source().sendMessage(Component.text(line)))) {
                    invocation.source().sendMessage(Component.text("Usage: /" + COMMAND + " <heap|dump>"));
                }
            }

            @Override
            public List<String> suggest(Invocation invocation) {
                String typed = invocation.arguments().length == 0 ? "" : invocation.arguments()[0];
                return invocation.arguments().length > 1 ? List.of()
                        : Stream.of("dump", "heap").filter(s -> s.startsWith(typed)).collect(Collectors.toList());
            }

            @Override
            public boolean hasPermission(Invocation invocation) {
                return invocation.source().hasPermission(Agent.PERMISSION);
            }
        });
    }

    @Subscribe
    public void onStop(ProxyShutdownEvent event) {
        if (agent != null) {
            agent.stop();
        }
    }
}
