package dev.minecraftmetrics.bukkit;

import dev.minecraftmetrics.Agent;
import dev.minecraftmetrics.Config;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Map;

/** For Spigot and Paper. */
public final class BukkitPlugin extends JavaPlugin {

    private Agent agent;
    private SlowTicks slowTicks;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        Config config = new Config(toMap(getConfig()));
        BukkitPlatform platform = new BukkitPlatform(this);
        Config incidents = config.section("incidents");
        if (incidents != null && incidents.getBoolean("enabled", true)) {
            int slowMillis = incidents.getInt("slow-tick-millis", 250);
            if (slowMillis > 0) {
                slowTicks = new SlowTicks(platform, slowMillis);
                platform.slowTicks = slowTicks;
            }
        }
        agent = new Agent(platform);
        agent.start(config);
        if (slowTicks != null) {
            getServer().getScheduler().scheduleSyncRepeatingTask(this, slowTicks::tick, 1L, 1L);
            slowTicks.start();
        }
        getServer().getScheduler().scheduleSyncRepeatingTask(this, agent::tick, 1L, 1L);
    }

    private static Map<String, Object> toMap(ConfigurationSection section) {
        Map<String, Object> map = new HashMap<String, Object>();
        for (Map.Entry<String, Object> e : section.getValues(false).entrySet()) {
            Object value = e.getValue();
            map.put(e.getKey(), value instanceof ConfigurationSection ? toMap((ConfigurationSection) value) : value);
        }
        return map;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // If false, Bukkit shows the usage from plugin.yml.
        return agent.command(args, line -> {
            if (getServer().isPrimaryThread()) {
                sender.sendMessage(line);
            } else {
                getServer().getScheduler().runTask(this, () -> sender.sendMessage(line));
            }
        });
    }

    @Override
    public void onDisable() {
        if (slowTicks != null) {
            slowTicks.stop();
        }
        if (agent != null) {
            agent.stop();
        }
    }
}
