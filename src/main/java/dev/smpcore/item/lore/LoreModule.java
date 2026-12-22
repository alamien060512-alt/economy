package dev.smpcore.item.lore;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.item.ShardTags;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerGameModeChangeEvent;

import java.util.Arrays;

/** Enables packet lore when PacketEvents is installed and keeps timers on screen current. */
public final class LoreModule implements Module, Listener {

    private static final long REFRESH_TICKS = 20L * 20;

    private final SMPCorePlugin plugin;
    private PacketLoreInjector injector;

    public LoreModule(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable() {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("packetevents")) {
            plugin.getLogger().warning("PacketEvents is not installed; item price and timer lore is disabled.");
            return;
        }
        injector = new PacketLoreInjector(new LoreDecorator(plugin.prices()), plugin.settings());
        injector.register();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::refreshTimers, REFRESH_TICKS, REFRESH_TICKS);
        // Settings load after join, so resend once they are known.
        plugin.players().onReady(player -> plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                player.updateInventory();
            }
        }, 10L));
    }

    @Override
    public void disable() {
        if (injector != null) {
            injector.unregister();
            injector = null;
            plugin.getServer().getOnlinePlayers().forEach(Player::updateInventory);
        }
    }

    private void refreshTimers() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            boolean timed = Arrays.stream(player.getInventory().getContents())
                    .anyMatch(item -> ShardTags.expiresAt(item).isPresent());
            if (timed) {
                player.updateInventory();
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent event) {
        Player player = event.getPlayer();
        plugin.getServer().getScheduler().runTask(plugin, player::updateInventory);
    }
}
