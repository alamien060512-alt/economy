package dev.smpcore.info;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.config.ConfigManager.ConfigFile;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Messages;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The starter kit from kit.yml. The last claim is stored on the player. */
public final class KitFeature extends BaseCommand implements Module, Listener {

    private static final NamespacedKey CLAIMED = new NamespacedKey("smpcore", "kit_claimed");

    public KitFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("kit");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (!player.hasPlayedBefore() && plugin.configs().get(ConfigFile.KIT).getBoolean("give-on-first-join", true)) {
            give(player);
        }
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return true;
        }
        Long last = player.getPersistentDataContainer().get(CLAIMED, PersistentDataType.LONG);
        if (last != null) {
            long hours = plugin.configs().get(ConfigFile.KIT).getLong("cooldown-hours", 24);
            long wait = last + hours * 3_600_000L - System.currentTimeMillis();
            if (hours <= 0) {
                Messages.send(player, "<red>You have already had your starter kit.");
                return true;
            }
            if (wait > 0) {
                Messages.send(player, "<red>You can claim the kit again in " + Formats.duration((wait + 999) / 1000)
                        + ".");
                return true;
            }
        }
        give(player);
        return true;
    }

    private void give(Player player) {
        List<ItemStack> items = new ArrayList<>();
        for (Map<?, ?> entry : plugin.configs().get(ConfigFile.KIT).getMapList("items")) {
            Material material = Material.matchMaterial(String.valueOf(entry.get("material")));
            if (material == null || !material.isItem()) {
                plugin.getLogger().warning("kit.yml: " + entry.get("material") + " is not an item.");
                continue;
            }
            int amount = entry.get("amount") instanceof Number number ? number.intValue() : 1;
            items.add(ItemStack.of(material, Math.clamp(amount, 1, material.getMaxStackSize())));
        }
        player.getPersistentDataContainer().set(CLAIMED, PersistentDataType.LONG, System.currentTimeMillis());
        plugin.delivery().give(player.getUniqueId(), items);
        Messages.send(player, "<green>You received the starter kit.");
    }
}
