package dev.smpcore.menu;

import dev.smpcore.util.Items;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A chest GUI. By default every click and drag is cancelled, including those in the player's own
 * inventory, and only registered buttons react.
 */
public abstract class Menu implements InventoryHolder {

    protected final Inventory inventory;
    private final Map<Integer, Consumer<ClickType>> actions = new HashMap<>();

    protected Menu(int rows, Component title) {
        this.inventory = Bukkit.createInventory(this, Math.clamp(rows, 1, 6) * 9, title);
    }

    @Override
    public final @NotNull Inventory getInventory() {
        return inventory;
    }

    protected final void button(int slot, ItemStack icon, Consumer<ClickType> action) {
        if (slot < 0 || slot >= inventory.getSize()) {
            return;
        }
        inventory.setItem(slot, icon);
        if (action == null) {
            actions.remove(slot);
        } else {
            actions.put(slot, action);
        }
    }

    protected final void clear() {
        inventory.clear();
        actions.clear();
    }

    /** Adds previous and next arrows to the bottom row. Pages are numbered from zero. */
    protected final void pageButtons(int page, boolean hasNext, Consumer<Integer> open) {
        int bottom = inventory.getSize() - 9;
        if (page > 0) {
            button(bottom, Items.icon(Material.ARROW, "<yellow>Previous page"), click -> open.accept(page - 1));
        }
        if (hasNext) {
            button(bottom + 8, Items.icon(Material.ARROW, "<yellow>Next page"), click -> open.accept(page + 1));
        }
    }

    public void click(InventoryClickEvent event) {
        event.setCancelled(true);
        // Raw slots below the menu's size belong to the menu; the rest are the player's inventory.
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= inventory.getSize()) {
            return;
        }
        Consumer<ClickType> action = actions.get(slot);
        if (action != null) {
            action.accept(event.getClick());
        }
    }

    public void drag(InventoryDragEvent event) {
        event.setCancelled(true);
    }

    /**
     * Called once when the viewer stops seeing the menu.
     *
     * @param shuttingDown true if the plugin is disabling, when no new work may be scheduled
     */
    public void close(Player player, boolean shuttingDown) {
    }

    /** Called every second while open, for live countdowns. */
    public void tick() {
    }
}
