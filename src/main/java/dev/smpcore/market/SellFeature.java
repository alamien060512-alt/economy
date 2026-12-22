package dev.smpcore.market;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** /sell: a chest to drop items into, sold when it closes. */
public final class SellFeature extends BaseCommand implements Module {

    public SellFeature(SMPCorePlugin plugin) {
        super(plugin);
    }

    @Override
    public void enable() {
        register("sell");
    }

    @Override
    protected boolean run(CommandSender sender, String command, String[] args) {
        Player player = requirePlayer(sender);
        if (player != null) {
            plugin.menus().open(player, new SellMenu());
        }
        return true;
    }

    private final class SellMenu extends Menu {

        SellMenu() {
            super(6, Text.mm("<dark_gray>Drop Items to Sell"));
        }

        @Override
        public void click(InventoryClickEvent event) {
            // Items move freely in and out of this menu.
        }

        @Override
        public void drag(InventoryDragEvent event) {
            // Dragging is how stacks get spread into the chest.
        }

        @Override
        public void close(Player player, boolean shuttingDown) {
            UUID id = player.getUniqueId();
            List<ItemStack> returned = new ArrayList<>();
            List<ItemStack> offered = new ArrayList<>();
            Map<Material, Long> manifest = new EnumMap<>(Material.class);
            for (ItemStack item : inventory.getContents()) {
                if (Items.isEmpty(item)) {
                    continue;
                }
                // Enchanted, damaged, renamed, filled and custom items are never sold by material.
                if (!shuttingDown && Items.isPlain(item)) {
                    offered.add(item.clone());
                    manifest.merge(item.getType(), (long) item.getAmount(), Long::sum);
                } else {
                    returned.add(item.clone());
                }
            }
            inventory.clear();
            plugin.delivery().give(id, returned);
            if (manifest.isEmpty()) {
                return;
            }
            plugin.tasks().then(plugin.sales().sell(id, manifest), result -> {
                List<ItemStack> leftovers = new ArrayList<>();
                result.unsold().forEach((material, amount) -> leftovers.addAll(Items.stacks(material, amount)));
                plugin.delivery().give(id, leftovers);
                Player seller = plugin.getServer().getPlayer(id);
                if (seller != null) {
                    plugin.sales().announce(seller, result);
                }
            }, failure -> {
                plugin.delivery().give(id, offered);
                Player seller = plugin.getServer().getPlayer(id);
                if (seller != null) {
                    Messages.error(seller, failure);
                }
            });
        }
    }
}
