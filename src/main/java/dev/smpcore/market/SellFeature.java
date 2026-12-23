package dev.smpcore.market;

import dev.smpcore.Module;
import dev.smpcore.SMPCorePlugin;
import dev.smpcore.command.BaseCommand;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Formats;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import dev.smpcore.util.Text;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** /sell: a chest to drop items into. Plain items sell when it closes; special items need the Sell button. */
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
            plugin.menus().open(player, new SellMenu(player));
        }
        return true;
    }

    private final class SellMenu extends Menu {

        /** Rows one to five take items; the bottom row holds the buttons. */
        private static final int SLOTS = 45;

        private final Player player;
        private boolean cancelled;
        private boolean confirmed;

        SellMenu(Player player) {
            super(6, Text.mm("<dark_gray>Drop Items to Sell"));
            this.player = player;
            for (int slot = SLOTS; slot < 54; slot++) {
                button(slot, Items.icon(Material.GRAY_STAINED_GLASS_PANE, " "), null);
            }
            button(45, Items.icon(Material.RED_STAINED_GLASS_PANE, "<red><bold>Cancel",
                    "<gray>Take everything back"), click -> {
                cancelled = true;
                closeLater();
            });
            button(47, Items.icon(Material.HOPPER, "<yellow>Add from Inventory",
                    "<gray>Moves everything sellable here,", "<gray>except your hotbar"), click -> addAll());
            button(53, Items.icon(Material.LIME_STAINED_GLASS_PANE, "<green><bold>Sell",
                    "<gray>Escape also sells plain items"), click -> {
                confirmed = true;
                closeLater();
            });
            showValue();
        }

        private void closeLater() {
            plugin.getServer().getScheduler().runTask(plugin, () -> player.closeInventory());
        }

        private void addAll() {
            var own = player.getInventory();
            for (int slot = 9; slot < 36; slot++) {
                ItemStack item = own.getItem(slot);
                if (Items.isEmpty(item) || !Items.isPlain(item) || plugin.prices().sellCents(item.getType()) <= 0) {
                    continue;
                }
                for (int target = 0; target < SLOTS; target++) {
                    if (Items.isEmpty(inventory.getItem(target))) {
                        inventory.setItem(target, item.clone());
                        own.setItem(slot, null);
                        break;
                    }
                }
            }
            showValue();
        }

        private void showValue() {
            long total = 0;
            int unsellable = 0;
            for (int slot = 0; slot < SLOTS; slot++) {
                ItemStack item = inventory.getItem(slot);
                if (Items.isEmpty(item)) {
                    continue;
                }
                long value = plugin.prices().appraise(item);
                if (value > 0) {
                    total += value;
                } else {
                    unsellable++;
                }
            }
            inventory.setItem(49, Items.icon(Material.EMERALD, "<green>Value: " + Formats.money(total),
                    "<gray>At server prices; buy orders may pay more",
                    unsellable == 0 ? "<gray>Everything here has a price"
                            : "<red>" + unsellable + " stacks cannot be sold"));
        }

        @Override
        public void click(InventoryClickEvent event) {
            int raw = event.getRawSlot();
            if (raw >= SLOTS && raw < inventory.getSize()) {
                super.click(event);
                return;
            }
            // Double-click collecting could otherwise pull from the button row.
            if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR) {
                event.setCancelled(true);
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, this::showValue);
        }

        @Override
        public void drag(InventoryDragEvent event) {
            if (event.getRawSlots().stream().anyMatch(raw -> raw >= SLOTS && raw < inventory.getSize())) {
                event.setCancelled(true);
                return;
            }
            plugin.getServer().getScheduler().runTask(plugin, this::showValue);
        }

        @Override
        public void close(Player player, boolean shuttingDown) {
            UUID id = player.getUniqueId();
            List<ItemStack> returned = new ArrayList<>();
            List<ItemStack> offered = new ArrayList<>();
            List<SaleService.Line> appraised = new ArrayList<>();
            Map<Material, Long> manifest = new EnumMap<>(Material.class);
            int heldBack = 0;
            for (int slot = 0; slot < SLOTS; slot++) {
                ItemStack item = inventory.getItem(slot);
                if (Items.isEmpty(item)) {
                    continue;
                }
                long value = shuttingDown || cancelled ? 0 : plugin.prices().appraise(item);
                if (value <= 0) {
                    returned.add(item.clone());
                } else if (Items.isPlain(item)) {
                    offered.add(item.clone());
                    manifest.merge(item.getType(), (long) item.getAmount(), Long::sum);
                } else if (confirmed) {
                    // Gear, shard items, spawners and filled boxes need the Sell button, not just Escape.
                    offered.add(item.clone());
                    appraised.add(new SaleService.Line(item.getType(), item.getAmount(), value));
                } else {
                    returned.add(item.clone());
                    heldBack++;
                }
            }
            inventory.clear();
            plugin.delivery().give(id, returned);
            if (heldBack > 0) {
                Messages.send(player, "<yellow>Special items were returned. Press the green Sell button to sell them.");
            }
            if (offered.isEmpty()) {
                return;
            }
            plugin.tasks().then(plugin.sales().sell(id, manifest, appraised), result -> {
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
