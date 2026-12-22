package dev.smpcore.placeholder;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * The only entry point to PlaceholderAPI outside {@link CoreExpansion}. Every reference to its
 * classes sits behind a presence check, so the plugin runs without it.
 */
public final class PlaceholderBridge {

    private final Plugin plugin;
    private final PlaceholderService service;
    private boolean available;
    private Runnable unregisterAction;

    public PlaceholderBridge(Plugin plugin, PlaceholderService service) {
        this.plugin = plugin;
        this.service = service;
    }

    public void register() {
        available = plugin.getServer().getPluginManager().isPluginEnabled("PlaceholderAPI");
        if (!available) {
            plugin.getLogger().info("PlaceholderAPI not found; external placeholders are disabled.");
            return;
        }
        CoreExpansion expansion = new CoreExpansion(plugin, service);
        if (expansion.register()) {
            unregisterAction = expansion::unregister;
        } else {
            plugin.getLogger().warning("Could not register the %core_% placeholder expansion.");
        }
    }

    public void unregister() {
        if (unregisterAction != null) {
            unregisterAction.run();
            unregisterAction = null;
        }
        available = false;
    }

    public String apply(Player player, String input) {
        return available ? PlaceholderAPI.setPlaceholders(player, input) : input;
    }
}
