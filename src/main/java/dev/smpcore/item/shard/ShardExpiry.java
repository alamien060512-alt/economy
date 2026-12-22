package dev.smpcore.item.shard;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.item.ShardTags;
import dev.smpcore.menu.Menu;
import dev.smpcore.util.Messages;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;

/**
 * Deletes expired shard items: once a second from players and loaded entities, and from containers as
 * they are loaded, opened or moved by hoppers. Items nested in shulker boxes and bundles count too.
 */
final class ShardExpiry implements Listener {

    private static final int MAX_NESTING = 4;

    private final SMPCorePlugin plugin;

    ShardExpiry(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::sweepPlayers, 20L, 20L);
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::sweepEntities, 40L, 100L);
    }

    /** Returns the item with expired contents removed: the same instance if unchanged, null if gone. */
    static ItemStack purge(ItemStack item, int depth) {
        if (item == null || item.isEmpty()) {
            return item;
        }
        if (ShardTags.isExpired(item)) {
            return null;
        }
        if (depth >= MAX_NESTING) {
            return item;
        }
        ItemContainerContents container = item.getData(DataComponentTypes.CONTAINER);
        if (container != null) {
            List<ItemStack> contents = new ArrayList<>(container.contents());
            if (purgeList(contents, depth, ItemStack.empty())) {
                ItemStack copy = item.clone();
                copy.setData(DataComponentTypes.CONTAINER, ItemContainerContents.containerContents(contents));
                return copy;
            }
        }
        BundleContents bundle = item.getData(DataComponentTypes.BUNDLE_CONTENTS);
        if (bundle != null) {
            List<ItemStack> contents = new ArrayList<>(bundle.contents());
            if (purgeList(contents, depth, null)) {
                contents.removeIf(entry -> entry == null || entry.isEmpty());
                ItemStack copy = item.clone();
                copy.setData(DataComponentTypes.BUNDLE_CONTENTS, BundleContents.bundleContents(contents));
                return copy;
            }
        }
        return item;
    }

    private static boolean purgeList(List<ItemStack> contents, int depth, ItemStack removed) {
        boolean changed = false;
        for (int i = 0; i < contents.size(); i++) {
            ItemStack before = contents.get(i);
            ItemStack after = purge(before, depth + 1);
            if (after != before) {
                contents.set(i, after == null ? removed : after);
                changed = true;
            }
        }
        return changed;
    }

    /** Returns how many whole stacks vanished. */
    static int purge(Inventory inventory) {
        int vanished = 0;
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack before = inventory.getItem(slot);
            if (before == null) {
                continue;
            }
            ItemStack after = purge(before, 0);
            if (after != before) {
                inventory.setItem(slot, after);
                if (after == null) {
                    vanished++;
                }
            }
        }
        return vanished;
    }

    private void sweepPlayers() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            int vanished = purge(player.getInventory()) + purge(player.getEnderChest());
            Inventory top = player.getOpenInventory().getTopInventory();
            if (!(top.getHolder(false) instanceof Menu)) {
                vanished += purge(top);
            }
            ItemStack cursor = player.getItemOnCursor();
            ItemStack kept = purge(cursor, 0);
            if (kept != cursor) {
                player.setItemOnCursor(kept);
                if (kept == null) {
                    vanished++;
                }
            }
            if (vanished > 0) {
                Messages.send(player, "<red>A timed item of yours has expired.");
            }
        }
    }

    private void sweepEntities() {
        for (World world : plugin.getServer().getWorlds()) {
            world.getEntities().forEach(this::purgeEntity);
        }
    }

    private void purgeEntity(Entity entity) {
        if (entity instanceof Player) {
            return;
        }
        if (entity instanceof Item dropped) {
            ItemStack before = dropped.getItemStack();
            ItemStack after = purge(before, 0);
            if (after == null) {
                dropped.remove();
            } else if (after != before) {
                dropped.setItemStack(after);
            }
            return;
        }
        if (entity instanceof ItemFrame frame) {
            ItemStack before = frame.getItem();
            ItemStack after = purge(before, 0);
            if (after != before) {
                frame.setItem(after, false);
            }
            return;
        }
        if (entity instanceof InventoryHolder holder) {
            purge(holder.getInventory());
        }
        if (entity instanceof LivingEntity living) {
            EntityEquipment equipment = living.getEquipment();
            if (equipment == null) {
                return;
            }
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                if (living.canUseEquipmentSlot(slot)) {
                    ItemStack before = equipment.getItem(slot);
                    ItemStack after = purge(before, 0);
                    if (after != before) {
                        equipment.setItem(slot, after);
                    }
                }
            }
        }
    }

    @EventHandler
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getInventory().getHolder(false) instanceof Menu)) {
            purge(event.getInventory());
        }
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        for (BlockState state : event.getChunk().getTileEntities(false)) {
            if (state instanceof InventoryHolder holder) {
                purge(holder.getInventory());
            }
        }
    }

    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        event.getEntities().forEach(this::purgeEntity);
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onMove(InventoryMoveItemEvent event) {
        if (ShardTags.isExpired(event.getItem())) {
            event.setCancelled(true);
            Inventory source = event.getSource();
            plugin.getServer().getScheduler().runTask(plugin, () -> purge(source));
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onItemSpawn(ItemSpawnEvent event) {
        if (ShardTags.isExpired(event.getEntity().getItemStack())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (ShardTags.isExpired(event.getItem().getItemStack())) {
            event.setCancelled(true);
            event.getItem().remove();
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) {
        if (ShardTags.isExpired(event.getItem())) {
            event.setCancelled(true);
        }
    }

    // An item can expire between two sweeps, so using one is checked as well.

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (ShardTags.isExpired(event.getItem())) {
            event.setCancelled(true);
            purge(event.getPlayer().getInventory());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (ShardTags.isExpired(event.getPlayer().getInventory().getItemInMainHand())) {
            event.setCancelled(true);
            purge(event.getPlayer().getInventory());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player
                && ShardTags.isExpired(player.getInventory().getItemInMainHand())) {
            event.setCancelled(true);
            purge(player.getInventory());
        }
    }
}
