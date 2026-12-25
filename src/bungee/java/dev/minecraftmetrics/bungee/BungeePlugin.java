package dev.minecraftmetrics.bungee;

import dev.minecraftmetrics.Agent;
import dev.minecraftmetrics.Config;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.Plugin;

import java.io.IOException;

/** For BungeeCord and its forks, such as Waterfall and FlameCord. */
public final class BungeePlugin extends Plugin {

    // Not "minecraftmetrics": the proxy would take that away from the servers behind it.
    private static final String COMMAND = "minecraftmetricsproxy";

    private Agent agent;

    @Override
    public void onEnable() {
        Config config;
        try {
            config = Config.load(getDataFolder());
        } catch (IOException e) {
            getLogger().severe("Doing nothing, config.yml could not be read: " + e.getMessage());
            return;
        }
        agent = new Agent(new BungeePlatform(this));
        agent.start(config);
        getProxy().getPluginManager().registerCommand(this, new Command(COMMAND, Agent.PERMISSION) {
            @Override
            public void execute(CommandSender sender, String[] args) {
                if (!agent.command(args, line -> sender.sendMessage(new TextComponent(line)))) {
                    sender.sendMessage(new TextComponent("Usage: /" + COMMAND + " <heap|dump>"));
                }
            }
        });
    }

    @Override
    public void onDisable() {
        if (agent != null) {
            agent.stop();
        }
    }
}
