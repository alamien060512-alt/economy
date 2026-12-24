package dev.smpcore.hud;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Shows LuckPerms rank prefixes in the tab list and in chat. */
public final class RankFeature implements Module, Listener {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
            .character('&').hexColors().build();

    private final SMPCorePlugin plugin;
    /** What each tab entry was last set to, for the players this feature has renamed. */
    private final Map<UUID, Component> listed = new HashMap<>();
    private volatile LuckPermsRanks ranks;

    public RankFeature(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void enable() {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("LuckPerms")) {
            return;
        }
        ranks = new LuckPermsRanks();
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        // Polling picks up rank changes without depending on LuckPerms' own events.
        plugin.getServer().getScheduler().runTaskTimer(plugin,
                () -> plugin.getServer().getOnlinePlayers().forEach(this::refresh), 20L, 40L);
    }

    @Override
    public void disable() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (listed.containsKey(player.getUniqueId())) {
                player.playerListName(null);
                player.setPlayerListOrder(0);
            }
        }
        listed.clear();
        ranks = null;
    }

    /** The player's rank prefix, empty without one. Safe to call from the chat thread. */
    public Component prefix(Player player) {
        LuckPermsRanks current = ranks;
        String prefix = current == null ? null : current.prefix(player);
        if (prefix == null || prefix.isEmpty()) {
            return Component.empty();
        }
        // LuckPerms prefixes are usually written with & colors; MiniMessage works too.
        return prefix.indexOf('&') >= 0 ? LEGACY.deserialize(prefix) : Text.mm(prefix);
    }

    public boolean shownInChat() {
        return plugin.configs().main().getBoolean("ranks.chat", true);
    }

    private void refresh(Player player) {
        if (!plugin.configs().main().getBoolean("ranks.tab-list", true)) {
            return;
        }
        UUID id = player.getUniqueId();
        Component prefix = prefix(player);
        Component name = prefix.equals(Component.empty()) ? null
                : Component.text().append(prefix).append(Component.text(player.getName())).build();
        if (name == null) {
            if (listed.remove(id) != null) {
                player.playerListName(null);
            }
        } else if (!name.equals(listed.put(id, name))) {
            player.playerListName(name);
        }
        // Heavier ranks sit higher in the tab list.
        int order = Math.max(0, ranks.weight(player));
        if (player.getPlayerListOrder() != order) {
            player.setPlayerListOrder(order);
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        refresh(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        listed.remove(event.getPlayer().getUniqueId());
    }
}
