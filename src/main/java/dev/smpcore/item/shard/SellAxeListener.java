package dev.smpcore.item.shard;

import dev.smpcore.SMPCorePlugin;
import dev.smpcore.market.SaleService;
import dev.smpcore.util.BlockKey;
import dev.smpcore.util.Items;
import dev.smpcore.util.Messages;
import org.bukkit.Material;
import org.bukkit.block.Barrel;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Breaking a chest or barrel with the Sell Axe sells what is inside. The break is cancelled, so the
 * container never leaves its place.
 */
final class SellAxeListener implements Listener {

    private record Taken(int slot, ItemStack item) {
    }

    private final SMPCorePlugin plugin;
    /** Containers whose sale is still being written. */
    private final Set<BlockKey> locked = new HashSet<>();

    SellAxeListener(SMPCorePlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (locked.contains(BlockKey.of(block))) {
            event.setCancelled(true);
            return;
        }
        Player player = event.getPlayer();
        BlockState state = block.getState(false);
        if (!(state instanceof Chest || state instanceof Barrel)
                || ShardItems.typeOf(player.getInventory().getItemInMainHand()) != ShardItemType.SELLAXE) {
            return;
        }
        event.setCancelled(true);
        Container container = (Container) state;
        if (container.isLocked()) {
            Messages.send(player, "<red>That container is locked.");
            return;
        }
        sell(player, block, container.getInventory());
    }

    private void sell(Player player, Block block, Inventory inventory) {
        List<Block> blocks = new ArrayList<>(List.of(block));
        if (inventory instanceof DoubleChestInventory chest) {
            for (Inventory side : List.of(chest.getLeftSide(), chest.getRightSide())) {
                if (side.getLocation() != null) {
                    blocks.add(side.getLocation().getBlock());
                }
            }
        }
        List<BlockKey> keys = blocks.stream().map(BlockKey::of).distinct().toList();
        if (keys.stream().anyMatch(locked::contains)) {
            return;
        }

        List<Taken> taken = new ArrayList<>();
        Map<Material, Long> manifest = new EnumMap<>(Material.class);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            ItemStack item = inventory.getItem(slot);
            if (Items.isPlain(item)) {
                taken.add(new Taken(slot, item.clone()));
                manifest.merge(item.getType(), (long) item.getAmount(), Long::sum);
                inventory.setItem(slot, null);
            }
        }
        if (manifest.isEmpty()) {
            Messages.send(player, "<red>Nothing in there can be sold.");
            return;
        }
        locked.addAll(keys);
        List.copyOf(inventory.getViewers()).forEach(viewer -> viewer.closeInventory());

        UUID seller = player.getUniqueId();
        plugin.tasks().then(plugin.sales().sell(seller, manifest), result -> {
            keys.forEach(locked::remove);
            restore(block, seller, taken, result.unsold());
            if (player.isOnline()) {
                plugin.sales().announce(player, result);
            }
        }, failure -> {
            keys.forEach(locked::remove);
            restore(block, seller, taken, manifest);
            Messages.error(player, failure);
        });
    }

    /** Puts unsold amounts back where they came from, or hands them to the player. */
    private void restore(Block block, UUID seller, List<Taken> taken, Map<Material, Long> unsold) {
        Map<Material, Long> left = new EnumMap<>(Material.class);
        left.putAll(unsold);
        Inventory inventory = block.getState(false) instanceof Container container ? container.getInventory() : null;
        List<ItemStack> homeless = new ArrayList<>();
        for (Taken entry : taken) {
            Material material = entry.item().getType();
            long remaining = left.getOrDefault(material, 0L);
            if (remaining <= 0) {
                continue;
            }
            ItemStack back = entry.item().asQuantity((int) Math.min(remaining, entry.item().getAmount()));
            left.put(material, remaining - back.getAmount());
            if (inventory != null && entry.slot() < inventory.getSize() && Items.isEmpty(inventory.getItem(entry.slot()))) {
                inventory.setItem(entry.slot(), back);
            } else {
                homeless.add(back);
            }
        }
        plugin.delivery().give(seller, homeless);
    }

    private boolean isLocked(Block block) {
        return locked.contains(BlockKey.of(block));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        InventoryHolder holder = event.getInventory().getHolder(false);
        boolean busy = holder instanceof Container container && isLocked(container.getBlock())
                || holder instanceof DoubleChest chest && chest.getLocation() != null
                && isLocked(chest.getLocation().getBlock());
        if (busy) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isLocked);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isLocked);
    }
}
